package com.lightningkite.services.data

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

// These live in database-shared rather than data-shared because @Queryable needs the database processor, which
// data-shared can't run: the generated optics depend on this module.

/** The days from [start] through [endInclusive]; a null [endInclusive] means the range is still running. */
@Queryable
public data class OngoingLocalDateRange(val start: LocalDate, val endInclusive: LocalDate? = null) {
    init {
        require(endInclusive == null || endInclusive >= start) { "The range ends on $endInclusive, before it starts on $start." }
    }

    public operator fun contains(value: LocalDate): Boolean =
        value >= start && (endInclusive == null || value <= endInclusive)

    /** Whether the two ranges share at least one day. An open end always reaches [other]. */
    public infix fun overlaps(other: OngoingLocalDateRange): Boolean =
        (endInclusive == null || other.start <= endInclusive) && (other.endInclusive == null || start <= other.endInclusive)
}

/** The days from [start] through [endInclusive], both known. */
@Queryable
public data class ClosedLocalDateRange(override val start: LocalDate, override val endInclusive: LocalDate) :
    ClosedRange<LocalDate>, Iterable<LocalDate> {
    init {
        require(endInclusive >= start) { "The range ends on $endInclusive, before it starts on $start." }
    }

    public infix fun overlaps(other: ClosedLocalDateRange): Boolean =
        start <= other.endInclusive && other.start <= endInclusive

    override fun iterator(): Iterator<LocalDate> =
        generateSequence(start) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it <= endInclusive }.iterator()
}
