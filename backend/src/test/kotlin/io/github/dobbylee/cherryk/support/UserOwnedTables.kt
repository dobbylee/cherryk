package io.github.dobbylee.cherryk.support

import org.springframework.jdbc.core.simple.JdbcClient

/**
 * The tables an account deletion reaches from `users` through foreign keys, and
 * the references or tables that would block it or leave user data behind.
 */
data class UserOwnedTables(
    val tables: Set<String>,
    val problems: List<String>,
) {
    companion object {
        /**
         * [allowedSetNull] maps "table.constraint" to the reason why the row may
         * outlive the row it refers to.
         */
        fun read(
            jdbcClient: JdbcClient,
            allowedSetNull: Map<String, String>,
        ): UserOwnedTables {
            val tables =
                jdbcClient
                    .sql("$OWNED_TABLES SELECT oid::regclass::text FROM owned")
                    .query { resultSet, _ -> resultSet.getString(1) }
                    .list()
                    .toSet()
            val references =
                jdbcClient
                    .sql(
                        """
                        $OWNED_TABLES
                        SELECT conrelid::regclass::text || '.' || conname AS name, confdeltype::text AS action
                        FROM pg_constraint
                        WHERE contype = 'f' AND confrelid IN (SELECT oid FROM owned)
                        """.trimIndent(),
                    ).query { resultSet, _ -> resultSet.getString("name") to resultSet.getString("action") }
                    .list()
            // The user column itself must be part of a cascading reference: a table that is
            // reachable only through another, nullable column can keep its rows.
            val unreachable =
                jdbcClient
                    .sql(
                        """
                        $OWNED_TABLES
                        SELECT table_class.oid::regclass::text
                        FROM pg_class table_class
                        JOIN pg_attribute attribute ON attribute.attrelid = table_class.oid
                        WHERE table_class.relnamespace = 'public'::regnamespace
                          AND table_class.relkind IN ('r', 'p')
                          AND attribute.attname = 'user_id'
                          AND NOT attribute.attisdropped
                          AND NOT EXISTS (
                              SELECT 1
                              FROM pg_constraint reference
                              WHERE reference.conrelid = table_class.oid
                                AND reference.contype = 'f'
                                AND reference.confdeltype = '$CASCADE'
                                AND reference.confrelid IN (SELECT oid FROM owned)
                                AND attribute.attnum = ANY (reference.conkey)
                                -- A NULL in another key column would disable the reference.
                                AND NOT EXISTS (
                                    SELECT 1
                                    FROM pg_attribute other
                                    WHERE other.attrelid = reference.conrelid
                                      AND other.attnum = ANY (reference.conkey)
                                      AND other.attnum <> attribute.attnum
                                      AND NOT other.attnotnull
                                )
                          )
                        """.trimIndent(),
                    ).query { resultSet, _ -> resultSet.getString(1) }
                    .list()
            val setNull = references.filter { (_, action) -> action == SET_NULL }.map { (name) -> name }.toSet()
            return UserOwnedTables(
                tables = tables,
                problems =
                    references
                        .filter { (_, action) -> action != CASCADE && action != SET_NULL }
                        .map { (name) -> "$name blocks deletion" } +
                        (setNull - allowedSetNull.keys).map { "$it keeps rows without a stated reason" } +
                        (allowedSetNull.keys - setNull).map { "$it is an outdated exception" } +
                        unreachable.map { "$it has user_id but is not deleted with the user" },
            )
        }

        private const val CASCADE = "c"
        private const val SET_NULL = "n"

        // Rows behind SET NULL survive, so only CASCADE extends the graph.
        private val OWNED_TABLES =
            """
            WITH RECURSIVE owned (oid) AS (
                SELECT 'public.users'::regclass::oid
                UNION
                SELECT reference.conrelid
                FROM pg_constraint reference
                JOIN owned ON owned.oid = reference.confrelid
                WHERE reference.contype = 'f' AND reference.confdeltype = '$CASCADE'
            )
            """.trimIndent()
    }
}
