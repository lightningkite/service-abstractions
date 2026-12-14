@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import kotlin.test.Test
import kotlin.test.assertEquals

class SimplifyTest {
    @Test
    fun no_op_modifications_simplify_to_nothing() {
        val noOps = listOf<Modification<*>>(
            Modification.Increment(0),
            Modification.Increment(0.0),
            Modification.Multiply(1L),
            Modification.ListAppend(listOf<Int>()),
            Modification.ListRemoveInstances(listOf<Int>()),
            Modification.ListRemove(Condition.Never),
            Modification.ListPerElement(Condition.Always, Modification.Increment(0)),
            Modification.SetAppend(setOf<Int>()),
            Modification.SetRemoveInstances(setOf<Int>()),
            Modification.SetRemove(Condition.Never),
            Modification.SetPerElement(Condition.Never, Modification.Increment(1)),
            Modification.IfNotNull(Modification.Increment(0)),
            LargeTestModel.int incrementBy 0,
        )
        for (mod in noOps) assertEquals(Modification.Nothing, mod.simplify(), "$mod")
    }

    @Test
    fun no_op_parts_of_a_chain_are_dropped() {
        val mod = modificationOf(
            LargeTestModel.int incrementBy 0,
            LargeTestModel.long incrementBy 2L,
        )
        assertEquals(LargeTestModel.long incrementBy 2L, mod.simplify())
    }

    @Test
    fun chain_parts_that_only_become_no_ops_once_simplified_are_dropped() {
        val kept = Modification.ListAppend(listOf(1))
        val mod = Modification.Chain(
            Modification.ListRemove(Condition.And(listOf(Condition.Never))),
            kept,
        )
        assertEquals(kept, mod.simplify())
    }

    @Test
    fun real_modifications_are_kept() {
        val mod = Modification.ListAppend(listOf(1))
        assertEquals(mod, mod.simplify())
    }
}
