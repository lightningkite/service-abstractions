package com.lightningkite.services.database.jsonfile

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.kfile.KFile
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.lightningkite.services.embedding.EmbeddingModelId
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

// Each database gets its own directory. Tables now persist asynchronously, so a shared directory
// wiped by the next test's setup would race with a prior test's in-flight background save
// (manifesting as "Deletion failed"). Unique dirs keep every test's file I/O fully isolated.
// The root is wiped once at class-load - before any database (and thus any background save)
// exists - so leftover files from a previous run can't leak into this run's databases.
private val testRoot = KFile("build/testrun").also { it.deleteRecursively() }
private val dbCounter = java.util.concurrent.atomic.AtomicInteger(0)
private fun db() = JsonFileDatabase(
    "test",
    testRoot.then("${dbCounter.incrementAndGet()}"),
    TestSettingContext()
)

class JsonFileAggregationsTest : AggregationsTest() {
    override val database: Database = db()
}

class JsonFileConditionTests : ConditionTests() {
    override val database: Database = db()
}

class JsonFileModificationTests : ModificationTests() {
    override val database: Database = db()
}

class JsonFileSealedLensTests : SealedLensTests() {
    override val database: Database = db()
}

class JsonFileSealedPathTests : SealedPathTests() {
    override val database: Database = db()
}

class JsonFileOperationsTests : OperationsTests() {
    override val database: Database = db()
}

class JsonFileSortTest : SortTest() {
    override val database: Database = db()
}

class JsonFileMetaTest : MetaTest() {
    override val database: Database = db()
}

class JsonFileInlinesTest : InlinePropertiesTests() {
    override val database: Database = db()

    @Test
    fun start() {
    }
}

class JsonFileIndexTests : IndexTests() {
    override val database: Database = db()
}

class JsonFileSingleRowOperationTests : SingleRowOperationTests() {
    override val database: Database = db()
}

class JsonFileReturnContractTests : ReturnContractTests() {
    override val database: Database = db()
}

class JsonFilePaginationTests : PaginationTests() {
    override val database: Database = db()
}

class JsonFileScaleAndBoundaryTests : ScaleAndBoundaryTests() {
    override val database: Database = db()
}

class JsonFileConcurrencyTests : ConcurrencyTests() {
    override val database: Database = db()
}
class JsonFileTextSearchTests : TextSearchTests() {
    override val database: Database = db()
}

class JsonFileVirtualModelTests : VirtualModelTests() {
    override val database: JsonFileDatabase = db()

    // JsonFileDatabase keys tables by name and descriptor, so a changed struct opens a second JsonFileTable on the same
    // file.  It loads whatever the first has flushed so far (usually nothing yet), and both later write the whole file.
    @Ignore @Test override fun addingAnOptionalFieldWithADefault() = super.addingAnOptionalFieldWithADefault()
    @Ignore @Test override fun addingANullableField() = super.addingANullableField()
    @Ignore @Test override fun oldRowsMatchAQueryOnAnAddedFieldsDefault() = super.oldRowsMatchAQueryOnAnAddedFieldsDefault()
    @Ignore @Test override fun removingAFieldThatRowsStillHold() = super.removingAFieldThatRowsStillHold()
    @Ignore @Test override fun reorderingFields() = super.reorderingFields()

    @Test
    fun restartingWithAChangedStruct() = runTest {
        val idField = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(
            VirtualStruct(
                "virtualtest.JsonRestart", listOf(),
                listOf(
                    idField,
                    VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(2, "legacy", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(3, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf()),
                ),
                listOf(),
            )
        )
        val v1 = v1Registry["virtualtest.JsonRestart", arrayOf()] as VirtualStruct.Concrete
        val aliceId = Uuid.random()
        database.prepare(DatabaseTableDefinition(v1, "JsonRestart")).insert(listOf(VirtualInstance(v1, listOf(aliceId, "Alice", "old data", 30))))
        database.disconnect()

        // Drops legacy, swaps name and age, adds score.
        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(
            VirtualStruct(
                "virtualtest.JsonRestart", listOf(),
                listOf(
                    idField,
                    VirtualField(1, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(2, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(3, "score", VirtualTypeReference("kotlin.Int", listOf(), false), optional = true, annotations = listOf(), defaultJson = "7"),
                ),
                listOf(),
            )
        )
        val v2 = v2Registry["virtualtest.JsonRestart", arrayOf()] as VirtualStruct.Concrete
        val restarted = JsonFileDatabase("test", database.folder, TestSettingContext())
        val v2Table = restarted.prepare(DatabaseTableDefinition(v2, "JsonRestart"))

        assertEquals(listOf(listOf<Any?>(aliceId, 30, "Alice", 7)), v2Table.find(Condition.Always).toList().map { it.values })
        assertEquals(1, v2Table.count(v2.fields[3].mapCondition(Condition.Equal(7))))
        restarted.disconnect()
    }
}

class JsonFileVectorIndexTests : VectorIndexTests() {
    override val database: VectorDatabase = db()
}

class JsonFileVectorIndexPersistenceTest {
    @Test
    fun indexSurvivesReopeningFromUrl() = runTest {
        val folder = testRoot.then("${dbCounter.incrementAndGet()}")
        val definition = VectorIndexDefinition("persisted", String.serializer(), VectorSpace(EmbeddingModelId("test-model"), 3))
        val written = JsonFileDatabase("test", folder, TestSettingContext())
        written.prepare(definition).upsert(listOf(VectorIndexEntry("a", Embedding.of(1f, 0f, 0f))))
        written.disconnect()

        val reopened = VectorDatabase.Settings("json-files://${folder.resolved}")("test", TestSettingContext())
        assertEquals(listOf("a"), reopened.index(definition).search(Embedding.of(1f, 0f, 0f), limit = 5).map { it.model })
    }
}
