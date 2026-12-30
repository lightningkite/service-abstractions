package com.lightningkite.services.database.mongodb

import com.lightningkite.services.data.GeoCoordinate
import com.lightningkite.services.data.Length.Companion.kilometers
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.bson.BsonDocument
import org.bson.BsonString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class UpdateManyTest {
    private val database = TestDatabase.mongoClient

    @Test
    fun aRowThatCantBeDecodedStopsTheUpdateBeforeItsBatchIsChanged() = runTest {
        val definition = DatabaseTableDefinition(LargeTestModel.serializer(), "updateManyUndecodable")
        val table = database.table(definition)
        table.insert((0 until 10).map { LargeTestModel(int = it) })
        table.access.run { insertOne(BsonDocument("_id", BsonString("not a uuid"))) }

        assertFails { table.updateMany(Condition { it.long neq 1L }, Modification { it.long assign 1L }) }

        assertEquals(0, table.count(Condition { it.long eq 1L }))
    }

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

    @Test
    fun interceptChangePerInstanceChangesRowsNearAPoint() = runTest {
        val table = database.prepare(DatabaseTableDefinition(GeoTest.serializer(), "interceptGeo"))
        val center = GeoCoordinate(41.727019, -111.8443002)
        val moved = center.copy(latitude = center.latitude + 0.01)
        val near = table.insertOne(GeoTest(geo = center))!!
        val far = table.insertOne(GeoTest(geo = center.copy(latitude = center.latitude - 1.0)))!!
        val intercepted = table.interceptChangePerInstance { _, modification -> modification }
        val nearCenter = Condition<GeoTest> { it.geo.distanceBetween(center, lessThan = 50.0.kilometers) }

        assertEquals(near.copy(geo = moved), intercepted.updateOne(nearCenter, Modification { it.geo assign moved }).new)
        assertEquals(near, intercepted.replaceOne(nearCenter, near).new)
        assertEquals(listOf(near.copy(geo = moved)), intercepted.updateMany(nearCenter, Modification { it.geo assign moved }).changes.map { it.new })
        assertEquals(setOf(near.copy(geo = moved), far), table.find(Condition.Always).toList().toSet())
    }
}
