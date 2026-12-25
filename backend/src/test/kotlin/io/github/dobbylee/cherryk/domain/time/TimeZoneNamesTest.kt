package io.github.dobbylee.cherryk.domain.time

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.ZoneId
import java.time.zone.ZoneRules
import kotlin.test.assertEquals

@SpringBootTest
class TimeZoneNamesTest(
    @Autowired private val jdbc: JdbcClient,
) : PostgreSqlIntegrationTest() {
    private val javaNames = ZoneId.getAvailableZoneIds()
    private val postgresNames =
        jdbc.sql("SELECT name FROM pg_timezone_names").query { rs, _ -> rs.getString(1) }.list().toSet()

    @Test
    fun `every current name is supported and is not replaced again`() {
        val currentNames = CURRENT_NAMES_BY_OLD_NAME.values.toSet()

        assertEquals(emptySet(), currentNames - javaNames)
        assertEquals(emptySet(), currentNames - postgresNames)
        assertEquals(emptySet(), currentNames intersect CURRENT_NAMES_BY_OLD_NAME.keys)
    }

    @Test
    fun `old and current names have the same rules`() {
        // Java has no zone for ROC, and knows EST, HST, and MST only as short IDs.
        (CURRENT_NAMES_BY_OLD_NAME - "ROC").forEach { (old, current) ->
            assertEquals(
                ZoneId.of(current).rules.offsetsSince1970(),
                ZoneId.of(old, ZoneId.SHORT_IDS).rules.offsetsSince1970(),
                old,
            )
        }
    }

    /** Fails when a Java or PostgreSQL update leaves another browser name unsupported. */
    @Test
    fun `only names that IANA does not link stay unsupported`() {
        assertEquals(
            setOf("CST6CDT", "EST5EDT", "MST7MDT", "PST8PDT"),
            (javaNames - postgresNames - CURRENT_NAMES_BY_OLD_NAME.keys)
                .filterNot { it.startsWith("SystemV/") }
                .toSet(),
        )
    }

    @Test
    fun `current and unknown names are left as they are`() {
        listOf("Asia/Seoul", "UTC", "asia/calcutta", "+09:00", "Mars/Olympus", "").forEach {
            assertEquals(it, currentTimeZoneName(it))
        }
    }

    // IANA guarantees links only from 1970 on.
    private fun ZoneRules.offsetsSince1970() =
        generateSequence(Instant.EPOCH) { nextTransition(it)?.instant }
            .takeWhile { it < END }
            .map { it to getOffset(it) }
            .toList()

    private companion object {
        val END: Instant = Instant.parse("2100-01-01T00:00:00Z")
    }
}
