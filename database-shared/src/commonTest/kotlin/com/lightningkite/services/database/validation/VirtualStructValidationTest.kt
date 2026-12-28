package com.lightningkite.services.database.validation

import com.lightningkite.services.data.ValidationAnnotation
import com.lightningkite.services.database.SerializableAnnotation
import com.lightningkite.services.database.SerializableAnnotationValue
import com.lightningkite.services.database.SerializationRegistry
import com.lightningkite.services.database.VirtualStruct
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals

@SerialInfo
@ValidationAnnotation
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
annotation class StartsWith(val prefix: String)

@Serializable
data class Prefixed(@StartsWith("ok-") val name: String)

class VirtualStructValidationTest {
    @Test
    fun aVirtualStructIsValidatedAsItsClassIs() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(Sample.serializer())
        val struct = registry.virtualTypes.getValue(Sample.serializer().descriptor.serialName) as VirtualStruct
        val virtualSerializer = struct(registry)
        val bad = Sample(x = "too long", y = 101, z = listOf("fine", "far too long"))
        val virtualBad = Json.decodeFromString(virtualSerializer, Json.encodeToString(Sample.serializer(), bad))

        val expected = AnnotationValidators().validateSkipSuspending(Sample.serializer(), bad)
        assertEquals(setOf("x", "y", "z.1"), expected.keys)
        assertEquals(expected, AnnotationValidators().validateSkipSuspending(virtualSerializer, virtualBad))
    }

    @Test
    fun aCustomValidationAnnotationRegisteredBothWaysIsEnforcedOnAVirtualStruct() {
        SerializableAnnotation.parser<StartsWith>(
            "com.lightningkite.services.database.validation.StartsWith",
            { mapOf("prefix" to SerializableAnnotationValue(it.prefix)) },
            { StartsWith((it["prefix"] as? SerializableAnnotationValue.StringValue)?.value ?: return@parser null) },
        )
        val validators = AnnotationValidators {
            validate<StartsWith, String> { if (it.startsWith(prefix)) null else "Must start with $prefix" }
        }
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(Prefixed.serializer())
        val struct = registry.virtualTypes.getValue(Prefixed.serializer().descriptor.serialName) as VirtualStruct
        val virtualSerializer = struct(registry)
        val bad = Prefixed("nope")
        val virtualBad = Json.decodeFromString(virtualSerializer, Json.encodeToString(Prefixed.serializer(), bad))

        val expected = validators.validateSkipSuspending(Prefixed.serializer(), bad)
        assertEquals(setOf("name"), expected.keys)
        assertEquals(expected, validators.validateSkipSuspending(virtualSerializer, virtualBad))
    }
}
