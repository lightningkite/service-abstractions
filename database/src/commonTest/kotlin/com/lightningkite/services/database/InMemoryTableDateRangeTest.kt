package com.lightningkite.services.database

import com.lightningkite.services.data.ClosedLocalDateRange
import com.lightningkite.services.data.OngoingLocalDateRange
import com.lightningkite.services.data.Queryable
import com.lightningkite.services.data.endInclusive
import com.lightningkite.services.data.start
import com.lightningkite.services.database.optics.notNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

@Queryable
data class DatedRow(
    override val _id: String,
    val range: OngoingLocalDateRange,
    val period: ClosedLocalDateRange,
) : HasId<String>

class InMemoryTableDateRangeTest {
    private val jan1 = LocalDate(2026, 1, 1)
    private val jan10 = LocalDate(2026, 1, 10)
    private val jan20 = LocalDate(2026, 1, 20)

    private suspend fun table() = InMemoryTable(serializer = DatedRow.serializer()).also {
        it.insert(
            listOf(
                DatedRow("ended", OngoingLocalDateRange(jan1, jan10), ClosedLocalDateRange(jan1, jan10)),
                DatedRow("open", OngoingLocalDateRange(jan10), ClosedLocalDateRange(jan10, jan20)),
            )
        )
    }

    private suspend fun InMemoryTable<DatedRow>.ids(condition: Condition<DatedRow>) =
        find(condition).toList().map { it._id }.toSet()

    @Test
    fun queriesOnRangeBounds() = runTest {
        val table = table()
        assertEquals(setOf("open"), table.ids(Condition { it.range.start gt jan1 }))
        assertEquals(setOf("ended"), table.ids(Condition { it.range.endInclusive.notNull lte jan10 }))
        assertEquals(setOf("open"), table.ids(Condition { it.range.endInclusive eq null }))
        assertEquals(setOf("ended"), table.ids(Condition { it.period.start eq jan1 }))
        assertEquals(setOf("open"), table.ids(Condition { it.period.endInclusive gte jan20 }))
    }
}
