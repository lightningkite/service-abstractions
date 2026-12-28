package com.lightningkite.services.database.test

import com.lightningkite.services.database.optics.*

import com.lightningkite.services.database.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Masked values must not be learnable through anything a [ModelPermissionsTable] returns: filtered counts,
 * aggregates, partial reads, the counts of writes and deletes, or the results of writes whose effect depends on them.
 */
abstract class MaskedPermissionsTests {

    abstract val database: Database

    private suspend fun table(name: String, permissions: ModelPermissions<LargeTestModel>): Pair<Table<LargeTestModel>, Table<LargeTestModel>> {
        val raw = database.prepare(DatabaseTableDefinition<LargeTestModel>(name))
        raw.deleteManyIgnoringOld(Condition.Always)
        return raw to raw.withPermissions(permissions)
    }

    @Test
    fun filteringInsideMaskedStructuresRevealsNothing() = runTest {
        val (raw, table) = table(
            "maskedStructures", ModelPermissions(
                all = Condition.Always,
                readMask = mask<LargeTestModel> {
                    LargeTestModel.embedded.mask(ClassUsedForEmbedding("masked", 0))
                    LargeTestModel.embeddedNullable.mask(null)
                    LargeTestModel.list.mask(listOf())
                    LargeTestModel.set.mask(setOf())
                    LargeTestModel.listEmbedded.mask(listOf())
                }
            )
        )
        raw.insertOne(
            LargeTestModel(
                int = 5,
                embedded = ClassUsedForEmbedding("secret", 99),
                embeddedNullable = ClassUsedForEmbedding("secret", 99),
                list = listOf(7),
                set = setOf(7),
                listEmbedded = listOf(ClassUsedForEmbedding("secret", 99)),
            )
        )

        assertEquals(1, table.count(Condition { it.int eq 5 }), "unmasked fields stay filterable")
        assertEquals(0, table.count(Condition { it.embedded.value2 eq 99 }))
        assertEquals(0, table.count(Condition { it.embedded eq ClassUsedForEmbedding("secret", 99) }))
        assertEquals(0, table.count(Condition { it.embeddedNullable.notNull.value1 eq "secret" }))
        assertEquals(0, table.count(LargeTestModel.list.any(Lens<Int>() eq 7)))
        assertEquals(0, table.count(LargeTestModel.set.any(Lens<Int>() eq 7)))
        assertEquals(0, table.count(LargeTestModel.listEmbedded.any(ClassUsedForEmbedding.value2 eq 99)))
        assertEquals(0, table.find(Condition { it.embedded.value2 eq 99 }).toList().size)
        assertEquals(mapOf(), table.groupCount(LargeTestModel.list.any(Lens<Int>() eq 7), Lens<LargeTestModel>().byte))
    }

    @Test
    fun aggregatesDoNotRevealMaskedValues() = runTest {
        val (raw, table) = table(
            "maskedAggregates", ModelPermissions(
                all = Condition.Always,
                readMask = mask<LargeTestModel> { LargeTestModel.int.mask(0) }
            )
        )
        val secret = raw.insertOne(LargeTestModel(int = 1234))

        assertNull(table.aggregate(Aggregate.Sum, Condition { it._id eq secret._id }, Lens<LargeTestModel>().int))
        assertNull(
            table.groupAggregate(Aggregate.Sum, Condition { it._id eq secret._id }, Lens<LargeTestModel>().byte, Lens<LargeTestModel>().int)[0]
        )
    }

    @Test
    fun partialReadsAreMasked() = runTest {
        val (raw, table) = table(
            "maskedPartials", ModelPermissions(
                all = Condition.Always,
                readMask = mask<LargeTestModel> {
                    LargeTestModel.int.mask(0, unless = (LargeTestModel.byte eq 1) or (LargeTestModel.short eq 1))
                    LargeTestModel.embedded.mask(ClassUsedForEmbedding("masked", 0))
                }
            )
        )
        raw.insertOne(LargeTestModel(byte = 0, short = 0, int = 1234, embedded = ClassUsedForEmbedding("secret", 99)))

        val int = table.findPartial(setOf(Lens<LargeTestModel>().int), Condition.Always).toList().single()
        assertEquals(0, int.parts[LargeTestModel.int])

        val nested = table.findPartial(setOf(Lens<LargeTestModel>().embedded.value1), Condition.Always).toList().single()
        assertEquals("masked", (nested.parts[LargeTestModel.embedded] as Partial<*>).parts[ClassUsedForEmbedding.value1])

        val whole = table.findPartial(setOf(Lens<LargeTestModel>().embedded), Condition.Always).toList().single()
        assertEquals(
            ClassUsedForEmbedding("masked", 0),
            (whole.parts[LargeTestModel.embedded] as Partial<ClassUsedForEmbedding>).total(ClassUsedForEmbedding.serializer())
        )
    }

    @Test
    fun partialReadsThroughAMaskedElementHideIt() = runTest {
        val (raw, table) = table(
            "maskedElementPartials", ModelPermissions(
                all = Condition.Always,
                readMask = mask<LargeTestModel> { LargeTestModel.listEmbedded.elements.value1.mask("masked") }
            )
        )
        raw.insertOne(LargeTestModel(listEmbedded = listOf(ClassUsedForEmbedding("secret", 0))))

        val read = table.findPartial(setOf(Lens<LargeTestModel>().listEmbedded.elements.value1), Condition.Always).toList().single()
        assertFalse("secret" in read.toString(), read.toString())
    }

    @Test
    fun writesThatReadMaskedElementsRevealNothing() = runTest {
        val (raw, table) = table(
            "maskedElementWrites", ModelPermissions(
                all = Condition.Always,
                readMask = mask<LargeTestModel> {
                    LargeTestModel.listEmbedded.elements.value1.mask("masked")
                    LargeTestModel.setEmbedded.elements.value1.mask("masked")
                },
            )
        )
        val row = raw.insertOne(
            LargeTestModel(
                listEmbedded = listOf(ClassUsedForEmbedding("secret", 0), ClassUsedForEmbedding("other", 0)),
                setEmbedded = setOf(ClassUsedForEmbedding("secret", 3)),
            )
        )
        suspend fun write(modification: Modification<LargeTestModel>) = table.updateOne(Condition { it._id eq row._id }, modification)

        assertNull(write(LargeTestModel.listEmbedded.updateWhere(ClassUsedForEmbedding.value1 eq "secret", ClassUsedForEmbedding.value2 assign 2)).new)
        assertNull(write(LargeTestModel.listEmbedded.removeWhere(ClassUsedForEmbedding.value1 eq "secret")).new)
        assertNull(write(LargeTestModel.listEmbedded remove ClassUsedForEmbedding("secret", 0)).new)
        assertNull(write(LargeTestModel.setEmbedded remove ClassUsedForEmbedding("secret", 3)).new)
        assertNull(write(LargeTestModel.setEmbedded append ClassUsedForEmbedding("secret", 3)).new)
        assertEquals(row, raw.get(row._id))

        val unfiltered = write(LargeTestModel.listEmbedded.updateEach(ClassUsedForEmbedding.value2 assign 1)).new
        assertEquals(listOf(ClassUsedForEmbedding("masked", 1), ClassUsedForEmbedding("masked", 1)), unfiltered?.listEmbedded)
        assertNotNull(write(LargeTestModel.listEmbedded.updateWhere(ClassUsedForEmbedding.value2 eq 1, ClassUsedForEmbedding.value2 assign 2)).new)
    }

    @Test
    fun writesAndDeletesRevealNothingUnreadable() = runTest {
        val (raw, table) = table(
            "maskedWrites", ModelPermissions(
                create = Condition.Always,
                read = Condition { it.byte eq 1 },
                readMask = mask<LargeTestModel> { LargeTestModel.int.mask(0) },
                update = Condition.Always,
                delete = Condition.Always,
            )
        )
        val hidden = raw.insertOne(LargeTestModel(byte = 0, int = 1234))
        val masked = raw.insertOne(LargeTestModel(byte = 1, int = 1234))
        val touch = LargeTestModel.boolean assign true

        assertEquals(1, table.updateManyIgnoringResult(Condition.Always, touch), "only the readable row is writable")
        assertEquals(0, table.updateManyIgnoringResult(Condition { it.int eq 1234 }, touch))
        assertEquals(0, table.updateMany(Condition { it.int eq 1234 }, touch).changes.size)
        assertFalse(table.updateOneIgnoringResult(Condition { it.int eq 1234 }, touch))
        assertNull(table.updateOne(Condition { it._id eq hidden._id }, touch).old)
        assertFalse(table.replaceOneIgnoringResult(Condition { it._id eq hidden._id }, hidden.copy(byte = 1)))
        assertEquals(0, table.deleteManyIgnoringOld(Condition { it.int eq 1234 }))
        assertFalse(table.deleteOneIgnoringOld(Condition { it._id eq hidden._id }))
        assertNull(table.deleteOne(Condition { it.int eq 1234 }))
        assertEquals(listOf(), table.deleteMany(Condition { it._id eq hidden._id }))

        assertEquals(2, raw.count())
        assertTrue(table.deleteOneIgnoringOld(Condition { it._id eq masked._id }))
    }

}
