package com.lightningkite.services.database.mongodb

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Loses connections between the driver and a real server, so the driver's and [MongoDatabase]'s own recovery run. */
class LostConnectionTest {
    private enum class Lose { Nothing, Request, Reply }

    private class LossyProxy(private val lose: (request: String) -> Lose) {
        private val listening = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val settings: MongoClientSettings = MongoClientSettings.builder()
            .applyConnectionString(ConnectionString("mongodb://127.0.0.1:${listening.localPort}"))
            .retryWrites(false)
            .build()

        init {
            thread(isDaemon = true) {
                try {
                    while (true) connect(listening.accept())
                } catch (_: IOException) { // closed
                }
            }
        }

        private fun connect(driver: Socket) {
            val address = TestDatabase.settings.clusterSettings.hosts.single()
            val server = Socket(address.host, address.port)
            var losingReply = false
            fun forward(from: Socket, to: Socket, shouldForward: (String) -> Boolean) = thread(isDaemon = true) {
                val buffer = ByteArray(1 shl 16)
                try {
                    while (true) {
                        val count = from.getInputStream().read(buffer)
                        if (count < 0 || !shouldForward(String(buffer, 0, count, Charsets.ISO_8859_1))) break
                        to.getOutputStream().write(buffer, 0, count)
                    }
                } catch (_: IOException) { // the other direction closed the sockets
                }
                driver.close()
                server.close()
            }
            forward(driver, server) { request ->
                val loss = lose(request)
                if (loss == Lose.Reply) losingReply = true
                loss != Lose.Request
            }
            forward(server, driver) { !losingReply }
        }

        fun close() = listening.close()
    }

    private val opened = ArrayList<suspend () -> Unit>()

    @AfterTest
    fun close() = runTest { opened.forEach { it() } }

    private fun lossyDatabase(lose: (request: String) -> Lose): MongoDatabase {
        val proxy = LossyProxy(lose)
        val database = MongoDatabase("lossy", databaseName = "test", clientSettings = proxy.settings, context = TestSettingContext())
        opened += { database.disconnect(); proxy.close() }
        return database
    }

    /** Changes 2500 rows so they stop matching, losing the second of the three updates' connection. */
    private suspend fun updateManyLosing(loss: Lose, tableName: String) {
        val definition = DatabaseTableDefinition(LargeTestModel.serializer(), tableName)
        val direct = TestDatabase.mongoClient.prepare(definition)
        direct.insert((0 until 2500).map { LargeTestModel(int = it) })
        val updates = AtomicInteger()
        val lossy = lossyDatabase { if ("update\u0000" in it && tableName in it && updates.incrementAndGet() == 2) loss else Lose.Nothing }

        val changes = lossy.table(definition)
            .updateMany(Condition { it.boolean eq false }, Modification { it.boolean assign true; it.long += 1L }).changes

        assertEquals(4, updates.get(), "one of the three updates was tried again")
        assertEquals((0 until 2500).toList(), changes.map { it.old!!.int }.sorted())
        assertEquals(2500, direct.count(Condition { (it.boolean eq true) and (it.long eq 1L) }))
    }

    /** Runs [during] with a table of 1000 rows and an action that loses the connection of a write to another table. */
    private suspend fun losingAnotherWritesConnection(tableName: String, during: suspend (MongoTable<LargeTestModel>, loseConnection: suspend () -> Unit) -> Unit) {
        val updates = AtomicInteger()
        val database = lossyDatabase { if ("update\u0000" in it && "losesItsConnection" in it && updates.incrementAndGet() == 1) Lose.Request else Lose.Nothing }
        val losesItsConnection = database.table(DatabaseTableDefinition(LargeTestModel.serializer(), "losesItsConnection"))
        val table = database.table(DatabaseTableDefinition(LargeTestModel.serializer(), tableName))
        table.insert(List(1000) { LargeTestModel() })
        during(table) { losesItsConnection.updateOneIgnoringResult(Condition.Always, Modification { it.int += 1 }) }
        assertEquals(2, updates.get(), "the lost update was tried again")
    }

    @Test
    fun anotherOperationsLostConnectionDoesNotStopAnActionWithSeveralCommands() = runTest {
        losingAnotherWritesConnection("severalCommands") { table, loseConnection ->
            val counted = table.access.run {
                loseConnection()
                countDocuments()
            }
            assertEquals(1000, counted)
        }
    }

    @Test
    fun anotherOperationsLostConnectionDoesNotStopAFind() = runTest {
        losingAnotherWritesConnection("streamedFind") { table, loseConnection ->
            var rows = 0
            table.find(Condition.Always).collect { if (rows++ == 0) loseConnection() }
            assertEquals(1000, rows)
        }
    }

    @Test
    fun operationsRunningTogetherAllRecoverFromLosingEveryConnection() = runTest {
        val losing = AtomicBoolean()
        val lost = AtomicInteger()
        val database = lossyDatabase {
            if (losing.get()) {
                if ("findAndModify" in it) lost.incrementAndGet()
                Lose.Request
            } else Lose.Nothing
        }
        val table = database.prepare(DatabaseTableDefinition(LargeTestModel.serializer(), "losesEveryConnection"))
        val rows = table.insert(List(50) { LargeTestModel(int = it) })
        val changed = withContext(Dispatchers.Default) {
            val updates = rows.map { row ->
                async {
                    delay(row.int.toLong())
                    table.updateOne(Condition { it._id eq row._id }, Modification { it.boolean assign true }).old
                }
            }
            delay(20)
            losing.set(true)
            delay(10)
            losing.set(false)
            updates.awaitAll()
        }
        assertEquals(rows.toSet(), changed.toSet())
        assertTrue(lost.get() > 0, "no update lost its connection")
    }

    @Test
    fun updateManyRepeatsAnUpdateTheServerNeverGot() = runTest {
        updateManyLosing(Lose.Request, "lostRequest")
    }

    @Test
    fun updateManyReportsRowsItChangedBeforeLosingTheReply() = runTest {
        updateManyLosing(Lose.Reply, "lostReply")
    }
}
