package com.lightningkite.services.database.mongodb

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.mongodb.MongoClientSettings
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every command is a network round trip, and a cursor's are sequential, so their number decides how slow a big read is. */
class RoundTripsTest {
    companion object {
        private val commands = ConcurrentLinkedQueue<String>()
        private val findAndModifyBytes = AtomicInteger()
        private val database = MongoDatabase(
            name = "round-trips",
            databaseName = "round-trips",
            clientSettings = MongoClientSettings.builder(TestDatabase.settings)
                .addCommandListener(object : CommandListener {
                    override fun commandStarted(event: CommandStartedEvent) {
                        commands += event.commandName
                        if (event.commandName == "findAndModify") findAndModifyBytes.addAndGet(event.command.toJson().length)
                    }
                })
                .build(),
            context = TestSettingContext(),
        )
    }

    private suspend fun filledTable(name: String): Table<LargeTestModel> {
        val table = database.prepare(DatabaseTableDefinition(LargeTestModel.serializer(), name))
        table.insert((0 until 1000).map { LargeTestModel(int = it) })
        commands.clear()
        return table
    }

    @Test
    fun findReadsAThousandRowsInFourTrips() = runTest {
        val table = filledTable("find")
        assertEquals((0 until 1000).toSet(), table.find(Condition.Always).toList().map { it.int }.toSet())
        assertEquals(listOf("aggregate", "getMore", "getMore", "getMore"), commands.toList())
    }

    @Test
    fun findDoesNotReturnToTheServerForAFullPage() = runTest {
        val table = filledTable("page")
        assertEquals(250, table.find(Condition.Always, limit = 250).toList().size)
        assertEquals(listOf("aggregate"), commands.toList())
    }

    @Test
    fun groupCountReadsAThousandGroupsInOneTrip() = runTest {
        val table = filledTable("groupCount")
        assertEquals(1000, table.groupCount(Condition.Always, LargeTestModel.int).size)
        assertEquals(listOf("aggregate"), commands.toList())
    }

    @Test
    fun updateManyReadsAThousandIdsInOneTripThenUpdatesEachRow() = runTest {
        val table = filledTable("updateMany")
        assertEquals(1000, table.updateMany(Condition.Always, Modification { it.int assign 7 }).changes.size)
        assertEquals(listOf("find") + List(1000) { "findAndModify" }, commands.toList())
        assertEquals(1000, table.count(Condition { it.int eq 7 }))
    }

    @Test
    fun updateManyIgnoringResultIsOneTrip() = runTest {
        val table = filledTable("updateManyIgnoringResult")
        assertEquals(1000, table.updateManyIgnoringResult(Condition.Always, Modification { it.int assign 7 }))
        assertEquals(listOf("update"), commands.toList())
    }

    @Test
    fun updateManyDoesNotSendAListOfIdsWithEveryRow() = runTest {
        val table = filledTable("updateManyByIds")
        val ids = table.find(Condition.Always).toList().map { it._id }.toSet()
        findAndModifyBytes.set(0)
        val changes = table.updateMany(Condition { (it._id inside ids) and (it.int gte 500) }, Modification { it.int += 1 }).changes
        assertEquals((500 until 1000).toList(), changes.map { it.old!!.int }.sorted())
        assertTrue(findAndModifyBytes.get() < 500 * 1000, "${findAndModifyBytes.get()} bytes")
    }

    @Test
    fun deleteManyReadsAndDeletesAThousandRowsInTwoTrips() = runTest {
        val table = filledTable("deleteMany")
        assertEquals(1000, table.deleteMany(Condition.Always).size)
        assertEquals(listOf("find", "delete"), commands.toList())
        assertEquals(0, table.count(Condition.Always))
    }
}
