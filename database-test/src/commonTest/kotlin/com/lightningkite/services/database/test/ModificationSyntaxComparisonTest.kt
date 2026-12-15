@file:Suppress("DEPRECATION")

package com.lightningkite.services.database.test

import com.lightningkite.services.database.*
import com.lightningkite.services.database.optics.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** Builds the same modifications with the deprecated builder and the optic syntax, from simple to complex. */
class ModificationSyntaxComparisonTest {
    @Test
    fun assignField() {
        val old = Modification<LargeTestModel> { it.int assign 5 }
        val new = LargeTestModel.int assign 5
        assertEquals(old, new)
    }

    @Test
    fun assignNestedField() {
        val old = Modification<LargeTestModel> { it.embedded.value1 assign "x" }
        val new = LargeTestModel.embedded.value1 assign "x"
        assertEquals(old, new)
    }

    @Test
    fun incrementNullable() {
        val old = Modification<LargeTestModel> { it.intNullable.notNull += 1 }
        val new = LargeTestModel.intNullable.notNull incrementBy 1
        assertEquals(old, new)
    }

    @Test
    fun severalFields() {
        val old = Modification<LargeTestModel> {
            it.int += 1
            it.double *= 2.0
            it.string assign "changed"
            it.long coerceAtLeast 0L
        }
        val new = modificationOf(
            LargeTestModel.int incrementBy 1,
            LargeTestModel.double multiplyBy 2.0,
            LargeTestModel.string assign "changed",
            LargeTestModel.long coerceAtLeast 0L,
        )
        assertEquals(old, new)
    }

    @Test
    fun appendAndRemove() {
        val old = Modification<LargeTestModel> {
            it.list += 4
            it.set -= setOf(1, 2)
        }
        val new = modificationOf(
            LargeTestModel.list append 4,
            LargeTestModel.set remove setOf(1, 2),
        )
        assertEquals(old, new)
    }

    @Test
    fun removeWhere() {
        val old = Modification<LargeTestModel> { it.setEmbedded.removeAll { it.value2 gt 3 } }
        val new = LargeTestModel.setEmbedded.removeWhere(ClassUsedForEmbedding.value2 gt 3)
        assertEquals(old, new)
    }

    @Test
    fun updateEachPrimitive() {
        val old = Modification<LargeTestModel> { it.list.forEach { it += 1 } }
        val new = LargeTestModel.list.elements incrementBy 1
        assertEquals(old, new)
    }

    @Test
    fun updateWhereEmbedded() {
        val old = Modification<LargeTestModel> {
            it.listEmbedded.forEachIf(
                condition = { it.value1 eq "a" },
                modification = {
                    it.value1 assign "changed"
                    it.value2 += 1
                }
            )
        }
        val new = LargeTestModel.listEmbedded.updateWhere(
            ClassUsedForEmbedding.value1 eq "a",
            modificationOf(
                ClassUsedForEmbedding.value1 assign "changed",
                ClassUsedForEmbedding.value2 incrementBy 1,
            )
        )
        assertEquals(old, new)
    }

    @Test
    fun sortSingle() {
        val old = sort<LargeTestModel> { it.int.descending() }
        val new = LargeTestModel.int.descending()
        assertEquals(old, new)
    }

    @Test
    fun sortSeveral() {
        val old = sort<LargeTestModel> {
            it.embedded.value2.ascending()
            it.string.descending(ignoreCase = true)
            it.instant.ascending()
        }
        val new = sortOf(LargeTestModel.embedded.value2.ascending(), LargeTestModel.string.descending(ignoreCase = true), LargeTestModel.instant.ascending())
        assertEquals(old, new)
        assertEquals(new, LargeTestModel.embedded.value2.ascending() then LargeTestModel.string.descending(ignoreCase = true) then LargeTestModel.instant.ascending())
    }

    @Test
    fun everything() {
        val old = Modification<LargeTestModel> {
            it.boolean assign true
            it.embeddedNullable.notNull.value2 coerceAtMost 10
            it.list.forEach { it *= 2 }
            it.listEmbedded.removeAll { it.value1 eq "" }
            it.setEmbedded.forEach { it.value1 assign "seen" }
            it.listEmbedded.forEachIf(
                condition = { it.value2 gt 0 },
                modification = { it.value2 += 1 }
            )
        }
        val new = modificationOf(
            LargeTestModel.boolean assign true,
            LargeTestModel.embeddedNullable.notNull.value2 coerceAtMost 10,
            LargeTestModel.list.elements multiplyBy 2,
            LargeTestModel.listEmbedded.removeWhere(ClassUsedForEmbedding.value1 eq ""),
            LargeTestModel.setEmbedded.updateEach(ClassUsedForEmbedding.value1 assign "seen"),
            LargeTestModel.listEmbedded.updateWhere(
                ClassUsedForEmbedding.value2 gt 0,
                ClassUsedForEmbedding.value2 incrementBy 1,
            ),
        )
        assertEquals(old, new)
    }
}
