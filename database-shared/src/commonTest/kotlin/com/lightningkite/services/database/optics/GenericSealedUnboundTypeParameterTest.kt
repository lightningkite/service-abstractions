package com.lightningkite.services.database.optics

import com.lightningkite.services.database.*
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import kotlin.test.*

@Serializable
data class UnboundTag(val label: String)

/**
 * Covers variants with a type parameter their sealed supertype doesn't use, like `GenericWeird<T, U> : GenericResult<T>`.
 * kotlinx.serialization serializes `U` polymorphically as `Any`, so its types must be registered in the module.
 */
class GenericSealedUnboundTypeParameterTest {
    private val intResult = GenericResult.serializer(Int.serializer())
    private val json = Json { serializersModule = SerializersModule { polymorphic(Any::class) { subclass(UnboundTag::class) } } }
    private val asWeird = Lens(intResult).asType(GenericWeird.serializer(Int.serializer(), PolymorphicSerializer(Any::class)))
    private val value: GenericResult<Int> = GenericWeird(1, UnboundTag("x"))

    @Test
    fun unregisteredTypeDoesNotSerialize() {
        assertFailsWith<SerializationException> { Json.encodeToString(intResult, value) }
    }

    @Test
    fun registeredTypeRoundTrips() {
        assertEquals(value, json.decodeFromString(intResult, json.encodeToString(intResult, value)))
    }

    @Test
    fun conditionRoundTrips() {
        val condition = asWeird.b eq UnboundTag("x")
        assertTrue(condition(value))
        assertFalse(condition(GenericWeird(1, UnboundTag("y"))))
        assertFalse(condition(GenericOk(1)))

        val conditionSerializer = Condition.serializer(intResult)
        val decoded = json.decodeFromString(conditionSerializer, json.encodeToString(conditionSerializer, condition))
        assertEquals(condition, decoded)
        assertTrue(decoded(value))
    }

    @Test
    fun modificationRoundTrips() {
        val modification = asWeird.b assign UnboundTag("y")
        assertEquals(GenericWeird(1, UnboundTag("y")), modification(value))
        assertEquals(GenericOk(1), modification(GenericOk(1)))

        val modificationSerializer = Modification.serializer(intResult)
        val decoded = json.decodeFromString(modificationSerializer, json.encodeToString(modificationSerializer, modification))
        assertEquals(modification, decoded)
        assertEquals(GenericWeird(1, UnboundTag("y")), decoded(value))
    }

    @Test
    fun jsonRejectsPrimitivesRegisteredPolymorphically() {
        assertFailsWith<IllegalArgumentException> {
            Json { serializersModule = SerializersModule { polymorphic(Any::class) { subclass(String::class, String.serializer()) } } }
        }
    }
}
