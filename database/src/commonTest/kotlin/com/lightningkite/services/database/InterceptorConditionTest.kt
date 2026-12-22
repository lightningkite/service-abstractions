package com.lightningkite.services.database

import com.lightningkite.services.TestSettingContext
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Another caller sets row a's order to 1 while the interceptor runs, so it no longer matches the caller's condition. */
class InterceptorConditionTest {
    private val raw = InMemoryDatabase("test", context = TestSettingContext())
        .table(DatabaseTableDefinition<ForwardingTestModel>("interceptor-condition"))
    private val a = ForwardingTestModel(order = 0)
    private val b = ForwardingTestModel(order = 0)
    private val isZero = condition<ForwardingTestModel> { it.order eq 0 }
    private val aIfZero = condition<ForwardingTestModel> { (it._id eq a._id) and (it.order eq 0) }
    private val setTo5 = modification<ForwardingTestModel> { it.order assign 5 }

    private var taken = false
    private suspend fun take() {
        if (taken) return
        taken = true
        raw.updateOneById(a._id, modification { it.order assign 1 })
    }

    private val changing = raw.interceptChangePerInstance { _, modification -> take(); modification }
    private val deleting = raw.interceptDelete { take() }

    private fun keepingA(action: suspend () -> Unit) = runTest {
        raw.insert(listOf(a, b))
        action()
        assertEquals(1, raw.get(a._id)?.order)
    }

    @Test
    fun updateOne() = keepingA {
        assertEquals(EntryChange<ForwardingTestModel>(null, null), changing.updateOne(aIfZero, setTo5))
    }

    @Test
    fun updateOneIgnoringResult() = keepingA {
        assertEquals(false, changing.updateOneIgnoringResult(aIfZero, setTo5))
    }

    @Test
    fun replaceOne() = keepingA {
        assertEquals(EntryChange<ForwardingTestModel>(null, null), changing.replaceOne(aIfZero, a.copy(order = 5)))
    }

    @Test
    fun replaceOneIgnoringResult() = keepingA {
        assertEquals(false, changing.replaceOneIgnoringResult(aIfZero, a.copy(order = 5)))
    }

    // As without an interceptor, an upsert that matches nothing inserts, and here the ID is in use.
    @Test
    fun upsertOne() = keepingA {
        assertFailsWith<UniqueViolationException> { changing.upsertOne(aIfZero, setTo5, a.copy(order = 5)) }
    }

    @Test
    fun upsertOneIgnoringResult() = keepingA {
        assertFailsWith<UniqueViolationException> { changing.upsertOneIgnoringResult(aIfZero, setTo5, a.copy(order = 5)) }
    }

    @Test
    fun updateManyReportsOnlyChangedRows() = keepingA {
        assertEquals(listOf(EntryChange(b, b.copy(order = 5))), changing.updateMany(isZero, setTo5).changes)
    }

    @Test
    fun updateManyIgnoringResult() = keepingA {
        assertEquals(1, changing.updateManyIgnoringResult(isZero, setTo5))
    }

    @Test
    fun updatePermission() = keepingA {
        val table = changing.withPermissions(
            ModelPermissions(create = Condition.Always, read = Condition.Always, update = isZero, delete = Condition.Always)
        )
        assertEquals(EntryChange<ForwardingTestModel>(null, null), table.updateOneById(a._id, setTo5))
    }

    @Test
    fun updateByIdStillAppliesToAChangedRow() = runTest {
        raw.insert(listOf(a))
        assertEquals(EntryChange(a.copy(order = 1), a.copy(order = 5)), changing.updateOneById(a._id, setTo5))
    }

    @Test
    fun updateThatChangesNothingStillReportsTheRow() = runTest {
        raw.insert(listOf(b))
        taken = true
        assertEquals(EntryChange(b, b), changing.updateOne(isZero, modification { it.order assign 0 }))
        assertEquals(listOf(EntryChange(b, b)), changing.updateMany(isZero, modification { it.order assign 0 }).changes)
    }

    @Test
    fun deleteOne() = keepingA {
        assertNull(deleting.deleteOne(aIfZero))
        assertEquals(b, raw.get(b._id))
    }

    @Test
    fun deleteOneIgnoringOld() = keepingA {
        assertEquals(false, deleting.deleteOneIgnoringOld(aIfZero))
    }

    @Test
    fun deleteManyReportsOnlyDeletedRows() = keepingA {
        assertEquals(listOf(b), deleting.deleteMany(isZero))
        assertNull(raw.get(b._id))
    }

    @Test
    fun deleteManyIgnoringOld() = keepingA {
        assertEquals(1, deleting.deleteManyIgnoringOld(isZero))
    }

    @Test
    fun deletePermission() = keepingA {
        val table = deleting.withPermissions(
            ModelPermissions(create = Condition.Always, read = Condition.Always, update = Condition.Always, delete = isZero)
        )
        assertEquals(false, table.deleteOneById(a._id))
    }

    @Test
    fun deleteReturnsTheRowAsItWasRemoved() = runTest {
        raw.insert(listOf(a))
        assertEquals(a.copy(order = 1), deleting.deleteOne(condition { it._id eq a._id }))
    }

    @Test
    fun aDeletedRowIsAlwaysIntercepted() = runTest {
        val appearing = object : Table<ForwardingTestModel> by raw {
            // The row is inserted just after the interceptor looked for one.
            override suspend fun find(
                condition: Condition<ForwardingTestModel>,
                orderBy: List<SortPart<ForwardingTestModel>>,
                skip: Int,
                limit: Int,
                maxQueryMs: Long,
            ) = raw.find(condition, orderBy, skip, limit, maxQueryMs).onCompletion { if (raw.get(a._id) == null) raw.insertOne(a) }
        }
        val seen = mutableListOf<ForwardingTestModel>()
        assertNull(appearing.interceptDelete { seen += it }.deleteOne(isZero))
        assertEquals(emptyList(), seen)
        assertEquals(a, raw.get(a._id))
    }
}
