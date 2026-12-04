package com.lightningkite.services.database.validation

import com.lightningkite.services.database.SerializationRegistry
import com.lightningkite.services.database.VirtualStruct
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
