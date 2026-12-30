package com.lightningkite.services.database

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryTableIdLookupTest {
    private class ScanCountingMap(private val map: MutableMap<Any?, ForwardingTestModel> = HashMap()) : MutableMap<Any?, ForwardingTestModel> by map {
        var scans = 0
        override val values: MutableCollection<ForwardingTestModel>
            get() {
                scans++
                return map.values
            }
    }

    @Test
    fun anIdCombinedWithOtherConditionsIsLookedUpWithoutScanning() = runTest {
        val rows = ScanCountingMap()
        val table = InMemoryTable(rows, ForwardingTestModel.serializer())
        val first = ForwardingTestModel(order = 1)
        val second = ForwardingTestModel(order = 2)
        table.insert(listOf(first, second))
        val isFirst = Condition<ForwardingTestModel> { it.order eq 1 }
        val isEither = Condition<ForwardingTestModel> { it._id inside listOf(first._id, second._id) }
        val scansBefore = rows.scans

        assertEquals(listOf(first), table.find(isFirst and Condition { it._id eq first._id }).toList())
        assertEquals(emptyList(), table.find(isFirst and Condition { it._id eq second._id }).toList())
        assertEquals(listOf(first), table.find(isFirst and isEither).toList())
        assertEquals(listOf(first), table.find(isEither and Condition { it._id eq first._id }).toList())
        assertEquals(scansBefore, rows.scans)
    }

    @Test
    fun conflictingIdsMatchNothing() = runTest {
        val table = InMemoryTable(serializer = ForwardingTestModel.serializer())
        val first = ForwardingTestModel(order = 1)
        val second = ForwardingTestModel(order = 2)
        table.insert(listOf(first, second))
        val isFirst = Condition<ForwardingTestModel> { it._id eq first._id }
        val isSecond = Condition<ForwardingTestModel> { it._id eq second._id }
        val insideFirst = Condition<ForwardingTestModel> { it._id inside listOf(first._id) }

        for (conflicting in listOf(isFirst and isSecond, isSecond and isFirst, insideFirst and isSecond, isSecond and insideFirst)) {
            assertEquals(emptyList(), table.find(conflicting).toList(), "$conflicting")
            assertEquals(0, table.count(conflicting), "$conflicting")
            assertEquals(emptyList(), table.deleteMany(conflicting), "$conflicting")
        }
        assertEquals(2, table.count())
    }

    @Test
    fun orIsLookedUpOnlyWhenEveryBranchLimitsTheId() = runTest {
        val rows = ScanCountingMap()
        val table = InMemoryTable(rows, ForwardingTestModel.serializer())
        val (first, second, third) = table.insert((1..3).map { ForwardingTestModel(order = it) })
        val isFirst = Condition<ForwardingTestModel> { it._id eq first._id }
        val isSecond = Condition<ForwardingTestModel> { it._id eq second._id }
        val isOrder1 = Condition<ForwardingTestModel> { it.order eq 1 }
        val isOrder3 = Condition<ForwardingTestModel> { it.order eq 3 }
        val scansBefore = rows.scans

        assertEquals(setOf(first, second), table.find(isFirst or isSecond).toList().toSet())
        assertEquals(listOf(first), table.find(isFirst or isFirst).toList(), "a row matching both branches is found once")
        assertEquals(listOf(first), table.find((isFirst or isSecond) and isOrder1).toList())
        assertEquals(listOf(first), table.find((isFirst and isOrder1) or (isSecond and isOrder1)).toList())
        assertEquals(emptyList(), table.find(Condition.Or(emptyList())).toList())
        assertEquals(scansBefore, rows.scans)

        assertEquals(setOf(first, third), table.find(isFirst or isOrder3).toList().toSet())
        assertEquals(scansBefore + 1, rows.scans)
    }
}
