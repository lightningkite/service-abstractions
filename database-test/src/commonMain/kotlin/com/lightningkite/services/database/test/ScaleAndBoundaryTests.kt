package com.lightningkite.services.database.test

import com.lightningkite.services.database.optics.Lens
import com.lightningkite.services.database.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The edges: empty inputs, empty tables, row counts past a driver's internal batching threshold,
 * nested structures, and values at the limits of their type.
 *
 * The row count [BULK] is deliberately above 1000, because at least one
 * driver batches its bulk work in chunks of that size and a boundary that no test crosses is a
 * boundary nobody has checked.
 */
abstract class ScaleAndBoundaryTests {

    abstract val database: Database

    private suspend fun table(name: String) =
        database.prepare(DatabaseTableDefinition<LargeTestModel>(name))

    private suspend fun Table<LargeTestModel>.all() = find(Condition.Always).toList()

    // region empty inputs and empty tables

    @Test
    fun insertOfNothingReturnsNothing() = runTest {
        val collection = table("sbt_insertEmpty")
        assertEquals(emptyList(), collection.insert(emptyList()))
        assertEquals(0, collection.count())
    }

    @Test
    fun readsOnAnEmptyTableAreEmptyNotNull() = runTest {
        val collection = table("sbt_emptyReads")
        assertEquals(emptyList(), collection.all())
        assertEquals(0, collection.count())
        assertEquals(0, collection.count(Condition { it.int gt 0 }))
        assertNull(collection.findOne(Condition.Always))
        assertEquals(emptyMap(), collection.groupCount(Condition.Always, Lens<LargeTestModel>().int))
    }

    @Test
    fun writesOnAnEmptyTableReportDoingNothing() = runTest {
        val collection = table("sbt_emptyWrites")
        assertNull(collection.updateOne(Condition.Always, LargeTestModel.boolean assign true).old)
        assertEquals(false, collection.updateOneIgnoringResult(Condition.Always, LargeTestModel.boolean assign true))
        assertEquals(0, collection.updateManyIgnoringResult(Condition.Always, LargeTestModel.boolean assign true))
        assertNull(collection.deleteOne(Condition.Always))
        assertEquals(false, collection.deleteOneIgnoringOld(Condition.Always))
        assertEquals(emptyList(), collection.deleteMany(Condition.Always))
        assertEquals(0, collection.deleteManyIgnoringOld(Condition.Always))
    }

    @Test
    fun deleteManyAlwaysEmptiesTheTable() = runTest {
        val collection = table("sbt_deleteAll")
        collection.insert((1..20).map { LargeTestModel(int = it) })
        assertEquals(20, collection.deleteMany(Condition.Always).size)
        assertEquals(0, collection.count())
        assertEquals(emptyList(), collection.all())
    }

    // endregion

    // region scale

    @Test
    fun insertAndReadBackAcrossChunkBoundary() = runTest {
        val collection = table("sbt_bulkInsert")
        val models = (1..BULK).map { LargeTestModel(int = it) }
        assertEquals(BULK, collection.insert(models).size)
        assertEquals(BULK, collection.count())
        assertEquals(models.map { it.int }.toSet(), collection.all().map { it.int }.toSet())
    }

    @Test
    fun deleteMany_acrossChunkBoundary() = runTest {
        val collection = table("sbt_bulkDelete")
        collection.insert((1..BULK).map { LargeTestModel(int = it) })

        val deleted = collection.deleteMany(Condition.Always)

        assertEquals(BULK, deleted.size, "every row must be reported, including past any internal chunk size")
        assertEquals(BULK, deleted.map { it._id }.toSet().size, "no row may be reported twice")
        assertEquals(0, collection.count())
    }

    @Test
    fun updateMany_acrossChunkBoundary() = runTest {
        val collection = table("sbt_bulkUpdate")
        collection.insert((1..BULK).map { LargeTestModel(int = it) })

        assertEquals(BULK, collection.updateManyIgnoringResult(Condition.Always, LargeTestModel.boolean assign true))
        assertEquals(BULK, collection.count(Condition { it.boolean eq true }))
    }

    // Moving a row ahead in the index being scanned can make a driver that writes while it reads find the row again.
    // Every row still matches after its first change; the upper bound only keeps a broken driver from looping forever.
    private val stillMatchingAfterIncrement = Condition<LargeTestModel> { (it.int gte 0) and (it.int lt 5 * BULK) }
    private val movePastEveryOtherRow = Modification<LargeTestModel> { it.int += BULK }

    private suspend fun Table<LargeTestModel>.assertMovedOnce(rows: Int, changes: List<EntryChange<LargeTestModel>>) {
        assertEquals((0 until rows).toList(), changes.map { it.old!!.int }.sorted())
        for (change in changes) assertEquals(change.old!!.int + BULK, change.new!!.int)
        assertEquals((BULK until BULK + rows).toList(), all().map { it.int }.sorted())
    }

    @Test
    fun updateMany_changesRowsItMovesInAnIndexOnce() = runTest {
        val collection = table("sbt_bulkMove")
        collection.insert((0 until BULK).map { LargeTestModel(int = it) })
        collection.assertMovedOnce(BULK, collection.updateMany(stillMatchingAfterIncrement, movePastEveryOtherRow).changes)
    }

    @Test
    fun updateManyIgnoringResult_changesRowsItMovesInAnIndexOnce() = runTest {
        val collection = table("sbt_bulkMoveIgnoringResult")
        collection.insert((0 until BULK).map { LargeTestModel(int = it) })
        assertEquals(BULK, collection.updateManyIgnoringResult(stillMatchingAfterIncrement, movePastEveryOtherRow))
        assertEquals((BULK until 2 * BULK).toList(), collection.all().map { it.int }.sorted())
    }

    @Test
    fun interceptChangePerInstance_changesRowsItMovesInAnIndexOnce() = runTest {
        val collection = table("sbt_interceptMove")
        collection.insert((0 until STREAMED).map { LargeTestModel(int = it) })
        val intercepted = collection.interceptChangePerInstance { _, modification -> modification }
        collection.assertMovedOnce(STREAMED, intercepted.updateMany(stillMatchingAfterIncrement, movePastEveryOtherRow).changes)
    }

    @Test
    fun interceptChangePerInstance_ignoringResultChangesRowsItMovesInAnIndexOnce() = runTest {
        val collection = table("sbt_interceptMoveIgnoringResult")
        collection.insert((0 until STREAMED).map { LargeTestModel(int = it) })
        val intercepted = collection.interceptChangePerInstance { _, modification -> modification }
        assertEquals(STREAMED, intercepted.updateManyIgnoringResult(stillMatchingAfterIncrement, movePastEveryOtherRow))
        assertEquals((BULK until BULK + STREAMED).toList(), collection.all().map { it.int }.sorted())
    }

    @Test
    fun interceptChangePerInstance_leavesRowsThatStopMatchingAlone() = runTest {
        val collection = table("sbt_interceptStopMatching")
        val rows = (0 until 3).map { LargeTestModel(int = it) }
        collection.insert(rows)
        val seen = ArrayList<LargeTestModel>()
        val intercepted = collection.interceptChangePerInstance { row, modification ->
            // While the first row is being changed, another caller deletes one of the others and changes the other.
            if (seen.isEmpty()) {
                val (deleted, changed) = rows - row
                collection.deleteOne(Condition { it._id eq deleted._id })
                collection.updateOne(Condition { it._id eq changed._id }, Modification { it.boolean assign true })
            }
            seen += row
            modification
        }
        val changes = intercepted.updateMany(Condition { it.boolean eq false }, Modification { it.string assign "changed" }).changes
        assertEquals(listOf(seen.first()), changes.map { it.old })
        assertEquals(setOf("changed", ""), collection.all().map { it.string }.toSet())
    }

    @Test
    fun interceptChangePerInstance_singleRowOperationsLeaveARowThatStopsMatchingAlone() = runTest {
        val collection = table("sbt_interceptOneStopMatching")
        val row = collection.insertOne(LargeTestModel())!!
        val intercepted = collection.interceptChangePerInstance { current, modification ->
            // Another caller changes the row after it was read.
            collection.updateOne(Condition { it._id eq current._id }, Modification { it.boolean assign true })
            modification
        }
        val stillFalse = Condition<LargeTestModel> { it.boolean eq false }
        val change = Modification<LargeTestModel> { it.string assign "changed" }
        val replacement = row.copy(string = "changed")
        val operations = mapOf<String, suspend () -> Boolean>(
            "updateOne" to { intercepted.updateOne(stillFalse, change).new != null },
            "updateOneIgnoringResult" to { intercepted.updateOneIgnoringResult(stillFalse, change) },
            "replaceOne" to { intercepted.replaceOne(stillFalse, replacement).new != null },
            "replaceOneIgnoringResult" to { intercepted.replaceOneIgnoringResult(stillFalse, replacement) },
        )
        for ((name, operation) in operations) {
            collection.updateOne(Condition { it._id eq row._id }, Modification { it.boolean assign false })
            assertEquals(false, operation(), name)
            assertEquals(listOf(row.copy(boolean = true)), collection.all(), name)
        }
    }

    // endregion

    // region nested structures

    @Test
    fun listOfEmbeddedRoundTrips() = runTest {
        val collection = table("sbt_listEmbedded")
        val model = LargeTestModel(
            int = 1,
            listEmbedded = listOf(
                ClassUsedForEmbedding("a", 1),
                ClassUsedForEmbedding("b", 2),
                ClassUsedForEmbedding("c", 3),
            ),
        )
        collection.insert(listOf(model))
        // Order matters for a list, unlike the set below.
        assertEquals(model.listEmbedded, collection.findOne(Condition.Always)?.listEmbedded)
    }

    @Test
    fun setOfEmbeddedRoundTrips() = runTest {
        val collection = table("sbt_setEmbedded")
        val model = LargeTestModel(
            int = 1,
            setEmbedded = setOf(ClassUsedForEmbedding("a", 1), ClassUsedForEmbedding("b", 2)),
        )
        collection.insert(listOf(model))
        assertEquals(model.setEmbedded, collection.findOne(Condition.Always)?.setEmbedded)
    }

    @Test
    fun nullableEmbeddedRoundTripsBothWays() = runTest {
        val collection = table("sbt_nullableEmbedded")
        val absent = LargeTestModel(int = 1, embeddedNullable = null)
        val present = LargeTestModel(int = 2, embeddedNullable = ClassUsedForEmbedding("here", 9))
        collection.insert(listOf(absent, present))

        assertNull(assertNotNull(collection.findOne(Condition { it.int eq 1 })).embeddedNullable)
        assertEquals(present.embeddedNullable, assertNotNull(collection.findOne(Condition { it.int eq 2 })).embeddedNullable)
    }

    @Test
    fun emptyCollectionIsNotConfusedWithNull() = runTest {
        val collection = table("sbt_emptyVsNull")
        val empty = LargeTestModel(int = 1, list = listOf(), listNullable = listOf(), map = mapOf(), mapNullable = mapOf())
        val nulled = LargeTestModel(int = 2, list = listOf(), listNullable = null, map = mapOf(), mapNullable = null)
        collection.insert(listOf(empty, nulled))

        val readEmpty = assertNotNull(collection.findOne(Condition { it.int eq 1 }))
        assertEquals(emptyList(), readEmpty.listNullable, "an empty list must not come back as null")
        assertEquals(emptyMap(), readEmpty.mapNullable, "an empty map must not come back as null")

        val readNulled = assertNotNull(collection.findOne(Condition { it.int eq 2 }))
        assertNull(readNulled.listNullable, "a null list must not come back as empty")
        assertNull(readNulled.mapNullable, "a null map must not come back as empty")
    }

    @Test
    fun mapWithNonTrivialValuesRoundTrips() = runTest {
        val collection = table("sbt_map")
        val model = LargeTestModel(int = 1, map = mapOf("a" to 1, "b" to 2, "" to 3))
        collection.insert(listOf(model))
        assertEquals(model.map, collection.findOne(Condition.Always)?.map)
    }

    // endregion

    // region value boundaries

    @Test
    fun numericExtremesRoundTrip() = runTest {
        val collection = table("sbt_numericExtremes")
        val min = LargeTestModel(
            int = Int.MIN_VALUE,
            long = Long.MIN_VALUE,
            short = Short.MIN_VALUE,
            byte = Byte.MIN_VALUE,
        )
        val max = LargeTestModel(
            int = Int.MAX_VALUE,
            long = Long.MAX_VALUE,
            short = Short.MAX_VALUE,
            byte = Byte.MAX_VALUE,
        )
        collection.insert(listOf(min, max))

        assertEquals(min, collection.findOne(Condition { it.byte eq Byte.MIN_VALUE }))
        assertEquals(max, collection.findOne(Condition { it.byte eq Byte.MAX_VALUE }))
        assertEquals(min, collection.findOne(Condition { it.short eq Short.MIN_VALUE }))
        assertEquals(max, collection.findOne(Condition { it.short eq Short.MAX_VALUE }))
        assertEquals(min, collection.findOne(Condition { it.int eq Int.MIN_VALUE }))
        assertEquals(max, collection.findOne(Condition { it.int eq Int.MAX_VALUE }))
        assertEquals(min, collection.findOne(Condition { it.long eq Long.MIN_VALUE }))
        assertEquals(max, collection.findOne(Condition { it.long eq Long.MAX_VALUE }))
    }

    @Test
    fun numericExtremesCompareCorrectly() = runTest {
        val collection = table("sbt_extremeCompare")
        collection.insert(
            listOf(
                LargeTestModel(int = Int.MIN_VALUE),
                LargeTestModel(int = 0),
                LargeTestModel(int = Int.MAX_VALUE),
            )
        )
        // A driver that round-trips extremes but compares them as unsigned would fail here.
        assertEquals(
            listOf(Int.MIN_VALUE, 0, Int.MAX_VALUE),
            collection.find(Condition.Always, LargeTestModel.int.ascending()).toList().map { it.int },
        )
        assertEquals(1, collection.count(Condition { it.int lt 0 }))
    }

    @Test
    fun awkwardStringsRoundTrip() = runTest {
        val collection = table("sbt_strings")
        val strings = listOf(
            "",
            " leading and trailing ",
            "emoji 🙂 and accents éüñ",
            "quotes ' \" and backslash \\",
            "newline\nand\ttab",
            "x".repeat(4000),
        )
        collection.insert(strings.mapIndexed { index, s -> LargeTestModel(int = index, string = s) })

        for ((index, expected) in strings.withIndex()) {
            assertEquals(expected, collection.findOne(Condition { it.int eq index })?.string, "string $index")
        }
    }

    @Test
    fun awkwardStringsAreMatchableByEquality() = runTest {
        val collection = table("sbt_stringMatch")
        val awkward = "quotes ' \" and percent %_"
        collection.insert(listOf(LargeTestModel(int = 1, string = awkward), LargeTestModel(int = 2, string = "other")))
        // Also a light check that special characters are parameterized rather than interpolated.
        assertEquals(listOf(1), collection.find(Condition { it.string eq awkward }).toList().map { it.int })
    }
    @Test
    fun awkwardStringsAreContainsCheckable() = runTest {
        val collection = table("sbt_contains")
        val awkward = "quotes ' \" and percent %_"
        collection.insert(listOf(LargeTestModel(int = 1, string = awkward), LargeTestModel(int = 2, string = "other")))
        // Also a light check that special characters are parameterized rather than interpolated.
        assertEquals(listOf(1), collection.find(Condition { it.string.contains("\" and percent %") }).toList().map { it.int })
    }

    @Test
    fun nullableFieldsRoundTripAsNull() = runTest {
        val collection = table("sbt_nulls")
        val model = LargeTestModel(int = 1)
        collection.insert(listOf(model))
        // Asserted non-null first: `assertNull(read?.field)` would pass vacuously on a missing row.
        val read = assertNotNull(collection.findOne(Condition.Always))
        assertNull(read.intNullable)
        assertNull(read.stringNullable)
        assertNull(read.instantNullable)
        assertNull(read.uuidNullable)
        assertEquals(model, read)
    }

    @Test
    fun floatingPointSpecialValuesRoundTrip() = runTest {
        val collection = table("sbt_floats")
        val model = LargeTestModel(int = 1, double = 0.1 + 0.2, float = 1.5f)
        collection.insert(listOf(model))
        val read = assertNotNull(collection.findOne(Condition.Always))
        assertEquals(model.double, read.double)
        assertEquals(model.float, read.float)
    }

    // endregion

    private companion object {
        /** Above the 1000-row chunk size at least one driver uses internally. */
        const val BULK = 2500

        /** More rows than any driver fetches at once for a streamed find, but few enough to update one at a time. */
        const val STREAMED = 800
    }
}
