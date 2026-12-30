package com.lightningkite.services.database.mongodb

import com.lightningkite.services.database.mongodb.bson.KBson
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bson.BsonArray
import org.bson.BsonDateTime
import org.bson.BsonDocument
import org.bson.BsonInt32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BsonDecodingTest {
    @Serializable
    data class RequiredNullables(val a: Int?, val b: Int, val c: String?, val defaulted: String? = "default")

    @Serializable
    data class Parent(val children: List<RequiredNullables>)

    @Serializable
    data class HasJson(val payload: JsonElement)

    private val bson = KBson()

    @Test
    fun missingNullableFieldsDecodeAsNull() {
        assertEquals(
            RequiredNullables(null, 1, null),
            bson.parse(RequiredNullables.serializer(), BsonDocument("b", BsonInt32(1)))
        )
    }

    @Test
    fun missingNullableFieldsAreTrackedPerNestedObject() {
        val children = BsonArray(
            listOf(
                BsonDocument("a", BsonInt32(1)).append("b", BsonInt32(2)),
                BsonDocument("b", BsonInt32(3)).append("unknown", BsonInt32(4)),
            )
        )
        assertEquals(
            Parent(listOf(RequiredNullables(1, 2, null), RequiredNullables(null, 3, null))),
            bson.parse(Parent.serializer(), BsonDocument("children", children))
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun missingRequiredFieldFails() {
        assertFailsWith<MissingFieldException> { bson.parse(RequiredNullables.serializer(), BsonDocument("a", BsonInt32(1))) }
    }

    @Test
    fun jsonElementsRoundTripAndReadDates() {
        val value = HasJson(buildJsonObject { put("x", 1); put("inner", buildJsonObject { put("y", "z") }) })
        assertEquals(value, bson.parse(HasJson.serializer(), bson.stringify(HasJson.serializer(), value)))

        val dated = BsonDocument("payload", BsonDocument("at", BsonDateTime(0)))
        assertEquals(
            HasJson(JsonObject(mapOf("at" to JsonPrimitive("1970-01-01T00:00:00Z")))),
            bson.parse(HasJson.serializer(), dated)
        )
    }
}
