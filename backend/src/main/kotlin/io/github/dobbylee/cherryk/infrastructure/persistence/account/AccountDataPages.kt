package io.github.dobbylee.cherryk.infrastructure.persistence.account

import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Reads all rows of [ownedRows], a query with a unique `id` column that selects the rows
 * of `:userId`, in pages ordered by that column. Each page is a separate short query, so
 * neither a large account fills the memory nor a slow download holds a connection.
 */
internal fun <T> JdbcClient.pagesOf(
    ownedRows: String,
    userId: Long,
    mapRow: (ResultSet) -> T,
): Sequence<List<T>> =
    sequence {
        var lastId = Long.MIN_VALUE
        do {
            val page =
                sql("SELECT * FROM ($ownedRows) owned WHERE id > :lastId ORDER BY id LIMIT $PAGE_SIZE")
                    .param("userId", userId)
                    .param("lastId", lastId)
                    .query { resultSet, _ -> resultSet.getLong("id") to mapRow(resultSet) }
                    .list()
            if (page.isNotEmpty()) {
                lastId = page.last().first
                yield(page.map { (_, row) -> row })
            }
        } while (page.size == PAGE_SIZE)
    }

/** For rows whose number is limited by design, not by how much a learner used the service. */
internal fun <T> JdbcClient.fewRowsOf(
    ownedRows: String,
    userId: Long,
    mapRow: (ResultSet) -> T,
): Sequence<T> =
    sequence {
        yieldAll(sql(ownedRows).param("userId", userId).query { resultSet, _ -> mapRow(resultSet) }.list())
    }

internal fun ResultSet.instant(column: String): Instant = getObject(column, OffsetDateTime::class.java).toInstant()

internal fun ResultSet.instantOrNull(column: String): Instant? =
    getObject(column, OffsetDateTime::class.java)?.toInstant()

private const val PAGE_SIZE = 200
