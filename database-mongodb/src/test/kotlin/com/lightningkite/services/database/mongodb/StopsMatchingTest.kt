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
    /** Runs [beforeFirst] when [command] is first about to be sent. */
    private fun tableInterruptedBefore(command: String, tableName: String, beforeFirst: suspend () -> Unit): Table<LargeTestModel> {
        var interrupted = false
        return MongoDatabase(
            name = "stops-matching",
            databaseName = "test",
            clientSettings = MongoClientSettings.builder(TestDatabase.settings)
                .addCommandListener(object : CommandListener {
                    override fun commandStarted(event: CommandStartedEvent) {
                        if (event.commandName != command || interrupted) return
                        interrupted = true
                        runBlocking { beforeFirst() }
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

    @Test
    fun updateManyLeavesARowThatStoppedMatching() = runTest {
        val otherCaller = TestDatabase.mongoClient.prepare(DatabaseTableDefinition(LargeTestModel.serializer(), "updateManyStopsMatching"))
        otherCaller.insert((0 until 40).map { LargeTestModel(int = it) })
        // The last row, so it isn't among those already being written.
        val table = tableInterruptedBefore("findAndModify", "updateManyStopsMatching") {
            otherCaller.updateOne(Condition { it.int eq 39 }, Modification { it.boolean assign true })
        }

        val changes = table.updateMany(Condition { it.boolean eq false }, Modification { it.string assign "changed" }).changes

        assertEquals((0 until 39).toList(), changes.map { it.old!!.int }.sorted())
        assertEquals(listOf(39), otherCaller.find(Condition { it.string eq "" }).toList().map { it.int })
    }
}
