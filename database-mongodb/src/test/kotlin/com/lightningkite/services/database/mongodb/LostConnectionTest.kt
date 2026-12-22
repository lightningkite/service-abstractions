package com.lightningkite.services.database.mongodb

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test
    fun updateManyRepeatsAnUpdateTheServerNeverGot() = runTest {
        updateManyLosing(Lose.Request, "lostRequest")
    }

    @Test
    fun updateManyReportsRowsItChangedBeforeLosingTheReply() = runTest {
        updateManyLosing(Lose.Reply, "lostReply")
    }
}
