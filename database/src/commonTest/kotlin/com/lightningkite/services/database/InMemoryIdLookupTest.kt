package com.lightningkite.services.database

import com.lightningkite.services.TestSettingContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryIdLookupTest {
    private val table = InMemoryDatabase("test", context = TestSettingContext())
        .table(DatabaseTableDefinition<ForwardingTestModel>("id-lookup"))
    private val a = ForwardingTestModel(order = 0)
    private val b = ForwardingTestModel(order = 1)

    @Test
    fun repeatedIdsReturnTheRowOnce() = runTest {
        table.insert(listOf(a, b))
        val repeated = listOf(a._id, a._id, b._id)
        assertEquals(setOf(a, b), table.find(condition { it._id inside repeated }).toList().also { assertEquals(2, it.size) }.toSet())
        assertEquals(listOf(a), table.find(condition { (it.order eq 0) and (it._id inside repeated) }).toList())
    }

    @Test
    fun everyPartOfACombinedConditionApplies() = runTest {
        table.insert(listOf(a, b))
        assertEquals(emptyList(), table.find(condition { (it._id eq a._id) and (it.order eq 1) }).toList())
        assertEquals(emptyList(), table.find(condition { (it._id eq a._id) and (it._id eq b._id) }).toList())
        assertEquals(listOf(b), table.find(condition { (it._id inside listOf(a._id, b._id)) and (it.order eq 1) }).toList())
    }
}
