@file:Suppress("PackageDirectoryMismatch")
@file:OptIn(ExperimentalSerializationApi::class)

package com.lightningkite.services.database

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Rows written under an older version of a struct can hold a field the struct no longer has.
 * Whether that field can be skipped is up to the format; the struct must never silently drop the fields after it.
 */
class VirtualStructUnknownFieldTest {
    private val registry = SerializationRegistry(EmptySerializersModule())
    private val person = registry.register(
        VirtualStruct(
            serialName = "unknownfieldtest.Person",
            annotations = listOf(),
            fields = listOf(
                VirtualField(0, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                VirtualField(1, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = true, annotations = listOf(), defaultJson = "0"),
            ),
            parameters = listOf(),
        )
    ).let { registry["unknownfieldtest.Person", arrayOf()] as VirtualStruct.Concrete }

    private val rowWithRemovedField = """{"name":"Alice","removed":{"nested":[1,2,3]},"age":5}"""

    @Test
    fun jsonIgnoringUnknownKeysSkipsTheFieldAndKeepsDecoding() {
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(person, rowWithRemovedField)
        assertEquals(listOf<Any?>("Alice", 5), decoded.values)
    }

    @Test
    fun jsonTreeIgnoringUnknownKeysSkipsTheFieldAndKeepsDecoding() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromJsonElement(person, json.parseToJsonElement(rowWithRemovedField))
        assertEquals(listOf<Any?>("Alice", 5), decoded.values)
    }

    @Test
    fun strictJsonRejectsTheUnknownKeyItself() {
        val e = assertFailsWith<SerializationException> { Json.decodeFromString(person, rowWithRemovedField) }
        assertTrue("removed" in e.message!!, e.message)
    }

    // CompositeDecoder lets a format hand UNKNOWN_NAME back to the serializer instead of skipping the value itself.
    // The serializer has no way to skip a value, so it must fail, as compiled serializers do.
    @Test
    fun formatReportingUnknownNameFailsInsteadOfTruncating() {
        val decoder = ReportsUnknownKeysDecoder(listOf("name" to "Alice", "removed" to "x", "age" to 5))
        val e = assertFailsWith<SerializationException> { person.deserialize(decoder) }
        assertTrue("unknownfieldtest.Person" in e.message!!, e.message)
    }

    private class ReportsUnknownKeysDecoder(private val entries: List<Pair<String, Any>>) : AbstractDecoder() {
        override val serializersModule: SerializersModule = EmptySerializersModule()
        private var position = -1
        override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
            position++
            if (position >= entries.size) return CompositeDecoder.DECODE_DONE
            return descriptor.getElementIndex(entries[position].first)
        }

        override fun decodeValue(): Any = entries[position].second
    }
}
