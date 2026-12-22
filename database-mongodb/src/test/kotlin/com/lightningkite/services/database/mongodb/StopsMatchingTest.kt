package com.lightningkite.services.database.mongodb

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.mongodb.MongoClientSettings
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Rows another caller changes after a bulk operation has found them, but before it writes. */
class StopsMatchingTest {
    /** Runs [interruption] when [command] is about to be sent for the [occurrence]th time. */
    private fun tableInterruptedBefore(command: String, tableName: String, occurrence: Int = 1, interruption: suspend () -> Unit): Table<LargeTestModel> {
        var sent = 0
        return MongoDatabase(
            name = "stops-matching",
            databaseName = "test",
            clientSettings = MongoClientSettings.builder(TestDatabase.settings)
                .addCommandListener(object : CommandListener {
                    override fun commandStarted(event: CommandStartedEvent) {
                        if (event.commandName == command && ++sent == occurrence) runBlocking { interruption() }
                    }
                })
                .build(),
            context = TestSettingContext(),
        ).table(DatabaseTableDefinition(LargeTestModel.serializer(), tableName))
    }

    @Test
    fun deleteManyLeavesARowThatStoppedMatching() = runTest {
        val otherCaller = TestDatabase.mongoClient.prepare(DatabaseTableDefinition(LargeTestModel.serializer(), "deleteManyStopsMatching"))
        otherCaller.insert((0 until 3).map { LargeTestModel(int = it) })
        val table = tableInterruptedBefore("delete", "deleteManyStopsMatching") {
            otherCaller.updateOne(Condition { it.int eq 1 }, Modification { it.boolean assign true })
        }

        val deleted = table.deleteMany(Condition { it.boolean eq false })

        assertEquals(listOf(1), otherCaller.find(Condition.Always).toList().map { it.int })
        assertEquals(listOf(0, 2), deleted.map { it.int }.sorted())
    }

    /** Runs an updateMany on three rows, and another caller's change to the second before the given command. */
    private suspend fun updateManyInterruptedBefore(command: String, occurrence: Int, tableName: String): List<EntryChange<LargeTestModel>> {
        val otherCaller = TestDatabase.mongoClient.prepare(DatabaseTableDefinition(LargeTestModel.serializer(), tableName))
        otherCaller.insert((0 until 3).map { LargeTestModel(int = it) })
        val table = tableInterruptedBefore(command, tableName, occurrence) {
            otherCaller.updateOne(Condition { it.int eq 1 }, Modification { it.boolean assign true })
        }
        val changes = table.updateMany(Condition { it.boolean eq false }, Modification { it.string assign "changed" }).changes
        assertEquals(listOf(1), otherCaller.find(Condition { it.string eq "" }).toList().map { it.int })
        return changes
    }

    @Test
    fun updateManySkipsARowThatStoppedMatchingAfterTheIdsWereRead() = runTest {
        val changes = updateManyInterruptedBefore("find", 2, "updateManyStopsMatchingEarly")
        assertEquals(listOf(0, 2), changes.map { it.old!!.int }.sorted())
    }

    @Test
    fun updateManyLeavesARowThatStoppedMatchingJustBeforeTheWrite() = runTest {
        val changes = updateManyInterruptedBefore("update", 1, "updateManyStopsMatchingLate")
        // The unchanged row is reported too, as the KDoc says: the server only counts the rows it changed.
        assertEquals(listOf(0, 1, 2), changes.map { it.old!!.int }.sorted())
    }
}
