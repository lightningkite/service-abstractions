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
        val isFirst = condition<ForwardingTestModel> { it.order eq 1 }
        val isEither = condition<ForwardingTestModel> { it._id inside listOf(first._id, second._id) }
        val scansBefore = rows.scans

        assertEquals(listOf(first), table.find(isFirst and condition { it._id eq first._id }).toList())
        assertEquals(emptyList(), table.find(isFirst and condition { it._id eq second._id }).toList())
        assertEquals(listOf(first), table.find(isFirst and isEither).toList())
        assertEquals(listOf(first), table.find(isEither and condition { it._id eq first._id }).toList())
        assertEquals(scansBefore, rows.scans)
    }
}
