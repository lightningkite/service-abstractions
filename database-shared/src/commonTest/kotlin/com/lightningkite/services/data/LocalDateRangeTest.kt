package com.lightningkite.services.data

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalDateRangeTest {
    private val jan1 = LocalDate(2026, 1, 1)
    private val jan10 = LocalDate(2026, 1, 10)
    private val jan11 = LocalDate(2026, 1, 11)
    private val jan20 = LocalDate(2026, 1, 20)

    @Test
    fun endBeforeStartIsRejected() {
        assertFailsWith<IllegalArgumentException> { LocalDateRange(jan10, jan1) }
        assertFailsWith<IllegalArgumentException> { ClosedLocalDateRange(jan10, jan1) }
        LocalDateRange(jan10, jan10)
        LocalDateRange(jan10, null)
        ClosedLocalDateRange(jan10, jan10)
    }

    @Test
    fun containsIncludesBothBounds() {
        val range = LocalDateRange(jan1, jan10)
        assertTrue(jan1 in range)
        assertTrue(jan10 in range)
        assertFalse(jan11 in range)
        assertFalse(LocalDate(2025, 12, 31) in range)

        val closed = ClosedLocalDateRange(jan1, jan10)
        assertTrue(jan1 in closed)
        assertTrue(jan10 in closed)
        assertFalse(jan11 in closed)
    }

    @Test
    fun openEndContainsEverythingAfterStart() {
        val open = LocalDateRange(jan10)
        assertTrue(jan10 in open)
        assertTrue(LocalDate(2099, 1, 1) in open)
        assertFalse(jan1 in open)
    }

    @Test
    fun rangesOverlapUnlessOneEndsBeforeTheOtherStarts() {
        val first = LocalDateRange(jan1, jan10)
        assertTrue(first overlaps LocalDateRange(jan10, jan20), "touching on one day")
        assertTrue(LocalDateRange(jan10, jan20) overlaps first, "touching on one day, reversed")
        assertFalse(first overlaps LocalDateRange(jan11, jan20), "disjoint")
        assertFalse(LocalDateRange(jan11, jan20) overlaps first, "disjoint, reversed")
        assertTrue(LocalDateRange(jan1) overlaps LocalDateRange(jan20, jan20), "open end reaches a later range")
        assertTrue(LocalDateRange(jan20, jan20) overlaps LocalDateRange(jan1), "open end reaches a later range, reversed")
        assertFalse(LocalDateRange(jan11) overlaps first, "open range starting after the other ends")
        assertTrue(LocalDateRange(jan1) overlaps LocalDateRange(jan20), "two open ranges")

        val closed = ClosedLocalDateRange(jan1, jan10)
        assertTrue(closed overlaps ClosedLocalDateRange(jan10, jan20))
        assertTrue(ClosedLocalDateRange(jan10, jan20) overlaps closed)
        assertFalse(closed overlaps ClosedLocalDateRange(jan11, jan20))
        assertFalse(ClosedLocalDateRange(jan11, jan20) overlaps closed)
    }

    @Test
    fun closedRangeIteratesEveryDayInclusive() {
        val days = ClosedLocalDateRange(LocalDate(2024, 2, 27), LocalDate(2024, 3, 1)).toList()
        assertEquals(
            listOf(LocalDate(2024, 2, 27), LocalDate(2024, 2, 28), LocalDate(2024, 2, 29), LocalDate(2024, 3, 1)),
            days,
        )
        assertEquals(listOf(jan1), ClosedLocalDateRange(jan1, jan1).toList())
    }

    @Test
    fun jsonRoundTrip() {
        val open = LocalDateRange(jan1)
        assertEquals("""{"start":"2026-01-01"}""", Json.encodeToString(LocalDateRange.serializer(), open))
        assertEquals(open, Json.decodeFromString(LocalDateRange.serializer(), """{"start":"2026-01-01"}"""))

        val range = LocalDateRange(jan1, jan10)
        assertEquals(range, Json.decodeFromString(LocalDateRange.serializer(), Json.encodeToString(LocalDateRange.serializer(), range)))

        val closed = ClosedLocalDateRange(jan1, jan10)
        assertEquals(
            """{"start":"2026-01-01","endInclusive":"2026-01-10"}""",
            Json.encodeToString(ClosedLocalDateRange.serializer(), closed),
        )
        assertEquals(closed, Json.decodeFromString(ClosedLocalDateRange.serializer(), Json.encodeToString(ClosedLocalDateRange.serializer(), closed)))
    }

    @Test
    fun decodingRejectsEndBeforeStart() {
        assertFailsWith<IllegalArgumentException> {
            Json.decodeFromString(ClosedLocalDateRange.serializer(), """{"start":"2026-01-10","endInclusive":"2026-01-01"}""")
        }
    }
}
