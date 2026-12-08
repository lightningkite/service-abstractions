package com.lightningkite.services.database.test

import com.lightningkite.services.database.optics.*

import com.lightningkite.services.database.*
import kotlin.test.*

class PathsKtTest {

    @Test
    fun testModificationField() {
        (Lens<LargeTestModel>().int).let { modification ->
            assertTrue((LargeTestModel.int assign 3).affects(modification))
            assertTrue((LargeTestModel.int incrementBy 3).affects(modification))
            assertFalse((LargeTestModel.short assign 3).affects(modification))
        }
        (Lens<LargeTestModel>().intNullable).let { modification ->
            assertTrue((LargeTestModel.intNullable assign 3).affects(modification))
            assertTrue((LargeTestModel.intNullable.notNull incrementBy 3).affects(modification))
            assertFalse((LargeTestModel.short assign 3).affects(modification))
        }
    }

    @Test
    fun testConditionModification() {
        (LargeTestModel.int assign 2).let { modification ->
            assertTrue(Condition<LargeTestModel> { it.int eq 3 }.readsResultOf(modification))
            assertTrue(Condition<LargeTestModel> { it.int gt 3 }.readsResultOf(modification))
            assertFalse(Condition<LargeTestModel> { it.short eq 3 }.readsResultOf(modification))
            assertFalse(Lens<LargeTestModel>().always().readsResultOf(modification))
        }
        (LargeTestModel.intNullable assign 2).let { modification ->
            assertTrue(Condition<LargeTestModel> { it.intNullable eq 3 }.readsResultOf(modification))
            assertTrue(Condition<LargeTestModel> { it.intNullable.notNull gt 3 }.readsResultOf(modification))
            assertFalse(Condition<LargeTestModel> { it.short eq 3 }.readsResultOf(modification))
            assertFalse(Lens<LargeTestModel>().always().readsResultOf(modification))
        }
        Condition<LargeTestModel> { it.listEmbedded.elements.value2 gt 2 }.let { condition ->
            assertFalse(condition.readsResultOf(LargeTestModel.intNullable assign 2))
            assertTrue(condition.readsResultOf(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 assign 2)))
            assertTrue(condition.readsResultOf(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 assign 3)))
            assertTrue(condition.readsResultOf(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 incrementBy 1)))
        }
    }

    @Test
    fun readsResultOfStructuredMasks() {
        val embedded = LargeTestModel.embedded assign ClassUsedForEmbedding()
        assertTrue(Condition<LargeTestModel> { it.embedded.value2 gt 3 }.readsResultOf(embedded))
        assertTrue(Condition<LargeTestModel> { it.embedded eq ClassUsedForEmbedding() }.readsResultOf(embedded))
        assertFalse(Condition<LargeTestModel> { it.int gt 3 }.readsResultOf(embedded))

        val nullable = LargeTestModel.embeddedNullable assign null
        assertTrue(Condition<LargeTestModel> { it.embeddedNullable.notNull.value1 eq "x" }.readsResultOf(nullable))
        assertTrue(Condition<LargeTestModel> { it.embeddedNullable.notNull.mapCondition(Condition.Always) }.readsResultOf(nullable))

        val list = LargeTestModel.list assign listOf()
        assertTrue(Condition<LargeTestModel> { it.list.any { it eq 7 } }.readsResultOf(list))
        assertTrue(Condition<LargeTestModel> { it.list.any { it.always() } }.readsResultOf(list))
        assertTrue(Condition<LargeTestModel> { it.set.any { it eq 7 } }.readsResultOf(LargeTestModel.set assign setOf()))

        val perElement = LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value1 assign "")
        assertTrue(Condition<LargeTestModel> { it.listEmbedded.any { it.value1 eq "x" } }.readsResultOf(perElement))
        assertFalse(Condition<LargeTestModel> { it.listEmbedded.any { it.value2 eq 3 } }.readsResultOf(perElement))
    }

    @Test
    fun partialOrWithNoPassingBranchIsFalse() {
        val partial = buildPartial<LargeTestModel> { it.byte assign 0.toByte(); it.short assign 0.toShort() }
        assertEquals(false, Condition<LargeTestModel> { (it.byte eq 1) or (it.short eq 1) }(partial))
    }

    @Test
    fun testConditionField() {
        (Lens<LargeTestModel>().int).let { modification ->
            assertTrue(Condition<LargeTestModel> { it.int eq 3 }.reads(modification))
            assertTrue(Condition<LargeTestModel> { it.int gt 3 }.reads(modification))
            assertFalse(Condition<LargeTestModel> { it.short eq 3 }.reads(modification))
        }
        (Lens<LargeTestModel>().intNullable).let { modification ->
            assertTrue(Condition<LargeTestModel> { it.intNullable eq 3 }.reads(modification))
            assertTrue(Condition<LargeTestModel> { it.intNullable.notNull gt 3 }.reads(modification))
            assertFalse(Condition<LargeTestModel> { it.short eq 3 }.reads(modification))
        }
    }

    @Test
    fun testGuaranteedAfter() {
        Condition<LargeTestModel> { it.int gt 2 }.let { condition ->
            assertFalse(condition.guaranteedAfter(LargeTestModel.int assign 2))
            assertTrue(condition.guaranteedAfter(LargeTestModel.int assign 3))
            assertFalse(condition.guaranteedAfter(LargeTestModel.int incrementBy 1))
            assertTrue(condition.guaranteedAfter(LargeTestModel.short incrementBy 1))
        }
        Condition<LargeTestModel> { it.intNullable.notNull gt 2 }.let { condition ->
            assertFalse(condition.guaranteedAfter(LargeTestModel.intNullable assign 2))
            assertFalse(condition.guaranteedAfter(LargeTestModel.intNullable assign null))
            assertTrue(condition.guaranteedAfter(LargeTestModel.intNullable assign 3))
            assertFalse(condition.guaranteedAfter(LargeTestModel.intNullable.notNull assign 2))
            assertTrue(condition.guaranteedAfter(LargeTestModel.intNullable.notNull assign 3))
            assertFalse(condition.guaranteedAfter(LargeTestModel.intNullable.notNull incrementBy 1))
        }
        Condition<LargeTestModel> { it.listEmbedded.elements.value2 gt 2 }.let { condition ->
            assertFalse(condition.guaranteedAfter(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 assign 2)))
            assertTrue(condition.guaranteedAfter(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 assign 3)))
            assertFalse(condition.guaranteedAfter(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 incrementBy 1)))
        }
    }
}