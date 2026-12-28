package com.lightningkite.services.database.test

import com.lightningkite.services.database.optics.Lens
import com.lightningkite.services.database.*
import kotlin.test.*

class MaskTest {
    @Test
    fun mask() {
        val model = LargeTestModel(
            byte = 1,
            short = 1,
            int = 1,
            long = 1,
            float = 1f
        )
        val mask = mask<LargeTestModel> {
            LargeTestModel.byte.mask(0, Condition.Never)
            LargeTestModel.short.mask(0, Condition.Always)
            LargeTestModel.int.mask(0, LargeTestModel.byte eq 1)
            LargeTestModel.long.mask(0, LargeTestModel.byte neq 1)
            LargeTestModel.float.mask(0f, LargeTestModel.string eq "test")
        }
        mask(model).also(::println)
        mask(
            buildPartial<LargeTestModel> {
                it.byte.assign(1)
                it.byte assign 1.toByte()
                it.short assign 1.toShort()
                it.int assign 1
                it.long assign 1.toLong()
                it.float assign 1f
            }
        ).also(::println)
    }

    @Test
    fun modification() {
        val matchingMod = LargeTestModel.embedded.value1 assign ""
        val notMatchingModA = LargeTestModel.embedded.value2 assign 2
        val notMatchingModB = LargeTestModel.int assign 2

        val mask = updateRestrictions<LargeTestModel> { LargeTestModel.embedded.value1 requires Condition.Never }

        assertTrue(mask(matchingMod) is Condition.Never)
        assertTrue(mask(notMatchingModA) is Condition.Always)
        assertTrue(mask(notMatchingModB) is Condition.Always)
    }

    @Test
    fun complexModification() {
        val mask = updateRestrictions<LargeTestModel> {
            LargeTestModel.embedded.value2.requires(
                requires = Condition.Always,
                valueMust = Condition.GreaterThan(4)
            )
        }

        assertTrue(mask(LargeTestModel.embedded.value2 assign 5) is Condition.Always)
        assertTrue(mask(LargeTestModel.embedded.value2 assign 4) is Condition.Never)
        assertTrue(mask(LargeTestModel.embedded.value2 incrementBy 4) is Condition.Never)
    }

    @Test
    fun modificationList() {
//        val matchingMod = modification<LargeTestModel> { it.listEmbedded.map { it.value1 assign "" } }
//        val matchingBMod = modification<LargeTestModel> {
//            it.listEmbedded.mapIf(condition = { it.value2 eq 2 },
//                modification = { it.value1 assign "" })
//        }
//        val notMatchingModA = modification<LargeTestModel> { it.embedded.value2 assign 2 }
//        val notMatchingModB = modification<LargeTestModel> { it.int assign 2 }
//
//        val mask = updateRestrictions<LargeTestModel> {
//            it.listEmbedded.any.value1.cannotBeModified()
//        }
//
//        assertTrue(mask(matchingMod) is Condition.Never)
//        assertTrue(mask(matchingBMod) is Condition.Never)
//        assertTrue(mask(notMatchingModA) is Condition.Always)
//        assertTrue(mask(notMatchingModB) is Condition.Always)
    }

    @Test
    fun sort() {
        val matchingSort = SortPart(Lens<LargeTestModel>().int)
        val notMatchingSortA = SortPart(Lens<LargeTestModel>().byte)
        val notMatchingSortV = SortPart(Lens<LargeTestModel>().string)

        val mask = mask<LargeTestModel> { always(LargeTestModel.int assign 2) }

        assertTrue(mask.permitSort(listOf(matchingSort)) is Condition.Never)
        assertTrue(mask.permitSort(listOf(notMatchingSortA)) is Condition.Always)
        assertTrue(mask.permitSort(listOf(notMatchingSortV)) is Condition.Always)
        assertEquals(2, mask(LargeTestModel(int = 4)).int)
    }

    @Test
    fun condition() {
        val matchingSort = Condition<LargeTestModel> { it.int eq 2 }
        val notMatchingSortA = Condition<LargeTestModel> { it.byte eq 2 }
        val notMatchingSortV = Condition<LargeTestModel> { it.string eq "" }

        val mask = mask<LargeTestModel> { always(LargeTestModel.int assign 2) }

        assertTrue(mask(matchingSort) is Condition.Never)
        assertTrue(mask(notMatchingSortA) is Condition.Always)
        assertTrue(mask(notMatchingSortV) is Condition.Always)
    }
}