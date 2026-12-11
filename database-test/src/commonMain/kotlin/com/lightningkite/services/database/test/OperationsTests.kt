package com.lightningkite.services.database.test

import com.lightningkite.services.database.optics.AnyOptic
import com.lightningkite.services.database.optics.Lens
import com.lightningkite.services.database.optics.elements
import com.lightningkite.services.database.optics.notNull
import com.lightningkite.services.database.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.*

abstract class OperationsTests() {

    abstract val database: Database

    @Test
    fun test_enumkey() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<HasWeirdMap>("test_enumkey"))
        val m = HasWeirdMap(map = mapOf(TestEnum.One to "1", TestEnum.Two to "2"))
        collection.insertOne(m)
        val result = collection.get(m._id)
        assertEquals(m, result)
    }

    @Test
    fun test_partials() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_partials"))
        var m = LargeTestModel(int = 42)
        collection.insertOne(m)
        val result = collection.findPartial(
            fields = setOf(Lens<LargeTestModel>().int),
            condition = Condition.Always
        ).toList()
        assertEquals(buildPartial { it.int assign m.int }, result.first())
    }

    /** Every backend must return exactly what trimming the full models with [partialOf] would. */
    @Test
    fun test_partialsMatchTrimmedModels() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_partialsMatchTrimmedModels"))
        val items = (0..4).map { i ->
            LargeTestModel(
                int = i,
                string = "s$i",
                embedded = ClassUsedForEmbedding("v$i", i),
                intNullable = i.takeIf { i % 2 == 0 },
                embeddedNullable = ClassUsedForEmbedding("n$i", i).takeIf { i % 2 == 1 },
                listEmbedded = listOf(ClassUsedForEmbedding("l$i", i)),
            )
        }
        collection.insert(items)
        val model = Lens<LargeTestModel>()
        val fieldSets: List<Set<AnyOptic<LargeTestModel>>> = listOf(
            setOf(model.int, model.string),
            setOf(model._id, model.intNullable),
            setOf(model.embedded.value1),
            setOf(model.embeddedNullable),
            setOf(model.listEmbedded),
            setOf(model.embeddedNullable.notNull.value2),
            setOf(model.listEmbedded.elements.value1, model.embedded),
            // Paths sharing a root field, in both orders.
            setOf(model.embedded, model.embedded.value1),
            setOf(model.embedded.value1, model.embedded),
            setOf(model.embedded.value1, model.embedded.value2),
            setOf(model.embeddedNullable, model.embeddedNullable.notNull.value1),
            setOf(model.embeddedNullable.notNull.value1, model.embeddedNullable),
        )
        val expectedItems = items.filter { it.int >= 1 }.sortedByDescending { it.int }.drop(1).take(2)
        for (fields in fieldSets) {
            val result = collection.findPartial(
                fields = fields,
                condition = model.int gte 1,
                orderBy = listOf(SortPart(model.int, ascending = false)),
                skip = 1,
                limit = 2,
            ).toList()
            assertEquals(expectedItems.map { partialOf(it, fields) }, result, "Fields: $fields")
        }
    }

    @Test
    fun test_massUpdate() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_massUpdate"))
        val basis = (0..100).map { LargeTestModel(int = it) }
        collection.insert(basis)
        val cond = Condition<LargeTestModel> { it.int gt 50 }
        val mod = Modification<LargeTestModel> { it.boolean assign true }
        val out = collection.updateMany(cond, mod)
        assertEquals(basis.map { if (cond(it)) mod(it) else it }, collection.all().toList().sortedBy { it.int })
        assertEquals(
            basis.filter { cond(it) }.map { EntryChange(it, mod(it)) }.sortedBy { it.old?.int },
            out.changes.sortedBy { it.old?.int })
    }

    @Test
    fun test_replace() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_replace"))
        var m = LargeTestModel()
        collection.insertOne(m)
        try {
            m = m.copy(int = 1)
            collection.replaceOneIgnoringResult(Condition { it._id eq m._id }, m)
            assertEquals(m, collection.get(m._id))
        } catch (u: UnsupportedOperationException) {
            println("fine...")
        }
    }

    @Test
    fun test_wackyUpsert() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_wackyUpsert"))
        var m = LargeTestModel(int = 2, byte = 1)
        var updated = collection.upsertOne(Condition { it._id eq m._id }, Modification { it.boolean assign true }, m)
        assertEquals(null, updated.old)
        assertEquals(m, updated.new)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
        updated = collection.upsertOne(
            Condition { it._id eq m._id },
            Modification { it.byte assign 1 },
            LargeTestModel(byte = 1)
        )
        assertEquals(m, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
    }

    @Test
    fun test_normalUpsert() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_normalUpsert"))
        var m = LargeTestModel(int = 2, boolean = true)
        var updated = collection.upsertOne(Condition { it._id eq m._id }, Modification { it.boolean assign true }, m)
        assertEquals(null, updated.old)
        assertEquals(m, updated.new)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
        updated = collection.upsertOne(
            Condition { it._id eq m._id },
            Modification { it.byte assign 1 },
            LargeTestModel(byte = 1)
        )
        assertEquals(m, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
    }

    @Test
    fun test_modUpsert() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_modUpsert"))
        var m = LargeTestModel(int = 2, boolean = true, byte = 1)
        var updated = collection.upsertOne(Condition { it._id eq m._id }, Modification { it.byte plusAssign 1 }, m)
        assertEquals(null, updated.old)
        assertEquals(m, updated.new)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
        updated = collection.upsertOne(
            Condition { it._id eq m._id },
            Modification { it.byte plusAssign 1 },
            LargeTestModel(byte = 1)
        )
        assertEquals(m, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
        updated = collection.upsertOne(
            Condition { it._id eq m._id },
            Modification { it.byte plusAssign 1 },
            LargeTestModel(byte = 1)
        )
        assertEquals(m, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
    }

    @Test
    fun test_wackyUpsertIgnoring() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_wackyUpsertIgnoring"))
        var m = LargeTestModel(int = 2)
        var updated = collection.upsertOneIgnoringResult(
            Condition { it._id eq m._id },
            Modification { it.boolean assign true },
            m
        )
        m = collection.get(m._id)!!
        assertEquals(false, updated)
        updated =
            collection.upsertOneIgnoringResult(Condition { it._id eq m._id }, Modification { it.byte assign 1 }, m)
        m = collection.get(m._id)!!
        assertEquals(true, updated)
    }

    @Test
    fun test_normalUpsertIgnoring() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_normalUpsertIgnoring"))
        var m = LargeTestModel(int = 2, boolean = true)
        var updated = collection.upsertOneIgnoringResult(
            Condition { it._id eq m._id },
            Modification { it.boolean assign true },
            m
        )
        m = collection.get(m._id)!!
        assertEquals(false, updated)
        updated =
            collection.upsertOneIgnoringResult(Condition { it._id eq m._id }, Modification { it.byte assign 1 }, m)
        m = collection.get(m._id)!!
        assertEquals(true, updated)
    }

    @Test
    fun test_modUpsertIgnoring() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_modUpsert"))
        var m = LargeTestModel(int = 2, boolean = true, byte = 1)
        var updated =
            collection.upsertOneIgnoringResult(Condition { it._id eq m._id }, Modification { it.byte plusAssign 1 }, m)
        m = collection.get(m._id)!!
        assertEquals(false, updated)
        updated =
            collection.upsertOneIgnoringResult(Condition { it._id eq m._id }, Modification { it.byte plusAssign 1 }, m)
        m = collection.get(m._id)!!
        assertEquals(true, updated)
    }

    @Test
    fun test_upsertOneById() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_upsertOneById"))
        var m = LargeTestModel(int = 2, boolean = true)
        var updated = collection.upsertOneById(m._id, m)
        assertEquals(null, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
        updated = collection.upsertOneById(m._id, m)
        assertEquals(m, updated.old)
        m = collection.get(m._id)!!
        assertEquals(m, updated.new)
    }

//    @Test fun test_concurrency() = runTest {
//        fun collection() = database.prepare(DatabaseTableDefinition<LargeTestModel>("test_concurrency"))
//        val operations = (1..1000).map { modification<LargeTestModel> { it.int assign Random.nextInt() } }
//        var m = LargeTestModel(int = 2, boolean = true)
//        val opCount = AtomicInteger(0)
//        val opMax = AtomicInteger(0)
//        collection().insertOne(m)
//        coroutineScope {
//            withContext(Dispatchers.IO) {
//                operations.map {
//                    async {
//                        val c = opCount.incrementAndGet()
//                        opMax.getAndUpdate { max(it, c) }
//                        collection().updateOneById(m._id, it)
//                        opCount.decrementAndGet()
//                    }
//                }.awaitAll()
//            }
//        }
//        // This assert won't usually work as ops are not necessarily run in order.
////        assertEquals(operations.fold(m) { acc, op -> op(acc) }, collection().get(m._id))
//        assertEquals(0, opCount.get())
//        println("Concurrent ops: ${opMax.get()}")
//    }

    @Test
    fun test_compounds() = runTest {
        suspend fun collection() = database.prepare(DatabaseTableDefinition<CompoundKeyTestModel>("test_compounds"))
        collection().insertOne(CompoundKeyTestModel(CompoundTestKey("A", "B")))
        collection().insertOne(CompoundKeyTestModel(CompoundTestKey("A", "C")))
        collection().insertOne(CompoundKeyTestModel(CompoundTestKey("C", "B")))
        try {
            collection().insertOne(CompoundKeyTestModel(CompoundTestKey("A", "C")))
            fail()
        } catch (e: UniqueViolationException) {
            // OK!
        }
        collection().find(Condition(true)).collect { println(it) }
    }

    @Test
    fun test_compoundUpdate() = runTest {
        suspend fun collection() = database.prepare(DatabaseTableDefinition<CompoundKeyTestModel>("test_compoundUpdate"))
        collection().insertOne(CompoundKeyTestModel(CompoundTestKey("A", "B")))
        collection().updateOne(Condition {
            it._id.eq(CompoundTestKey("A", "B")) and it._id.first.eq("A")
        }, Modification {
            it.value assign 1
        })
        collection().find(Condition(true)).collect { println(it) }
    }

    @Test
    fun test_compoundUpsert() = runTest {
        suspend fun collection() = database.prepare(DatabaseTableDefinition<CompoundKeyTestModel>("test_compoundUpsert"))
        val key = CompoundTestKey("A", "B")
        // The shape a permission on part of the key gives an upsert by id.
        val condition = Condition<CompoundKeyTestModel> { it._id.eq(key) and it._id.first.eq("A") }
        val inserted = CompoundKeyTestModel(key, value = 1)
        assertEquals(EntryChange(null, inserted), collection().upsertOne(condition, Modification.Assign(inserted), inserted))
        val updated = CompoundKeyTestModel(key, value = 2)
        assertEquals(EntryChange(inserted, updated), collection().upsertOne(condition, Modification.Assign(updated), updated))
        assertEquals(updated, collection().get(key))
    }
}