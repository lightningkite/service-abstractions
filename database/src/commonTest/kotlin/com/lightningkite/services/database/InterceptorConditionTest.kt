package com.lightningkite.services.database

import com.lightningkite.services.TestSettingContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
}
