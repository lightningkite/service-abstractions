package com.lightningkite.services.database.mongodb

import com.lightningkite.services.data.GeoCoordinate
import com.lightningkite.services.data.Length.Companion.kilometers
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import com.mongodb.MongoSocketException
import com.mongodb.ServerAddress
import com.mongodb.kotlin.client.coroutine.MongoCollection
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.bson.BsonDocument
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import com.mongodb.reactivestreams.client.MongoClients
import com.mongodb.reactivestreams.client.MongoCollection as DriverCollection

class UpdateManyTest {
    private val database = TestDatabase.mongoClient

    @Test
    fun carriesOnAfterALostConnectionWithoutRepeatingRows() = runTest {
        val table = database.table(DatabaseTableDefinition(LargeTestModel.serializer(), "updateManyLostConnection"))
        table.insert((0 until 100).map { LargeTestModel(int = it) })

        val updates = AtomicInteger()
        val driverCollection = MongoClients.create(TestDatabase.settings).getDatabase("test")
            .getCollection("updateManyLostConnection", BsonDocument::class.java)
        val losingTheFortiethUpdate = object : MongoCollectionAccess by table.access {
            override suspend fun <T> run(action: suspend MongoCollection<BsonDocument>.() -> T): T = table.access.run {
                val real = this
                try {
                    MongoCollection(losing(driverCollection, updates, 40)).action()
                } catch (e: MongoSocketException) {
                    real.action()
                }
            }
        }
        val changes = MongoTable("test", LargeTestModel.serializer(), false, losingTheFortiethUpdate, table.context)
            .updateMany(Condition.Always, Modification { it.int += 1000 }).changes

        assertEquals((0 until 100).toList(), changes.map { it.old!!.int }.sorted())
        assertEquals((1000 until 1100).toList(), table.find(Condition.Always).toList().map { it.int }.sorted())
    }

    @Suppress("UNCHECKED_CAST")
    private fun losing(real: DriverCollection<BsonDocument>, updates: AtomicInteger, lost: Int) = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(DriverCollection::class.java)
    ) { _, method, arguments ->
        if (method.name == "findOneAndUpdate" && updates.incrementAndGet() == lost)
            throw MongoSocketException("lost", ServerAddress())
        try {
            method.invoke(real, *arguments.orEmpty())
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    } as DriverCollection<BsonDocument>

    @Test
    fun updatesRowsNearAPoint() = runTest {
        val table = database.prepare(DatabaseTableDefinition(GeoTest.serializer(), "updateManyGeo"))
        val center = GeoCoordinate(41.727019, -111.8443002)
        val moved = center.copy(latitude = center.latitude + 0.01)
        val far = GeoTest(geo = center.copy(latitude = center.latitude - 1.0))
        table.insert(List(1200) { GeoTest(geo = center) } + far)

        val changes = table.updateMany(
            Condition { it.geo.distanceBetween(center, lessThan = 50.0.kilometers) },
            Modification { it.geo assign moved },
        ).changes

        assertEquals(1200, changes.map { it.old!!._id }.toSet().size)
        assertEquals(1200, changes.size)
        assertEquals(far, table.find(Condition.Always).toList().single { it.geo != moved })
    }
}
