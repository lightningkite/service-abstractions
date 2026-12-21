@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*

import kotlinx.serialization.*
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.*

/**
 * Tests for VirtualSealed registration and round-trip serialization compatibility.
 *
 * "round-trip" means: data written by the real kotlinx.serialization sealed-class
 * serializer can be read by VirtualSealed.Concrete, and vice versa.  This is
 * required for the admin system to read and write DB records containing sealed fields.
 *
 * Run with: ./gradlew :database-shared:jvmTest --tests "*.VirtualSealedBugTest"
 */
@OptIn(ExperimentalUnsignedTypes::class)
class VirtualSealedBugTest {

    // ── Test models ────────────────────────────────────────────────────────────

    @Serializable
    sealed class Shape {
        @Serializable
        @SerialName("BugTest.Circle")
        data class Circle(val radius: Double) : Shape()
        @Serializable
        @SerialName("BugTest.Square")
        data class Square(val side: Double) : Shape()
    }

    // Generic sealed class to exercise type-parameter propagation
    @Serializable
    sealed class Box<T> {
        @Serializable
        @SerialName("BugTest.Box.Full")
        data class Full<T>(val value: T) : Box<T>()
        @Serializable
        @SerialName("BugTest.Box.Empty")
        class Empty<T> : Box<T>()
    }

    private val json = Json

    // ── Registration ───────────────────────────────────────────────────────────

    @Test fun defaulting() {
        println(Shape.serializer().default())
    }

    @Test
    fun `sealed class registers as VirtualSealed`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())

        val vt = registry.virtualTypes[serializer<Shape>().descriptor.serialName]
        assertNotNull(vt, "VirtualSealed should be registered")
        assertTrue(vt is VirtualSealed)
    }

    @Test
    fun `subclasses register as separate VirtualStructs`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())

        assertNotNull(registry.virtualTypes["BugTest.Circle"], "Circle should be registered")
        assertNotNull(registry.virtualTypes["BugTest.Square"], "Square should be registered")
        assertTrue(registry.virtualTypes["BugTest.Circle"] is VirtualStruct)
        assertTrue(registry.virtualTypes["BugTest.Square"] is VirtualStruct)
    }

    @Test
    fun `VirtualSealed options reference subclass types by name`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())

        val vs = registry.virtualTypes[serializer<Shape>().descriptor.serialName] as VirtualSealed
        val names = vs.options.map { it.name }.toSet()
        assertEquals(setOf("BugTest.Circle", "BugTest.Square"), names)

        vs.options.forEach { opt ->
            assertEquals(
                opt.name, opt.type.serialName,
                "Option type should reference the subclass by its serialName"
            )
        }
    }

    // ── serializableOptions extraction ─────────────────────────────────────────

    @Test
    fun `serializableOptions extracts options from real sealed class serializer`() {
        val ser = serializer<Shape>()
        val opts = ser.serializableOptions
        assertNotNull(opts, "serializableOptions should not be null for sealed class")
        assertEquals(2, opts.size)
        val names = opts.map { it.name }.toSet()
        assertEquals(setOf("BugTest.Circle", "BugTest.Square"), names)
    }

    @Test
    fun `serializableOptions returns null for non-sealed serializer`() {
        assertNull(Int.serializer().serializableOptions)
        assertNull(String.serializer().serializableOptions)
    }

    // ── Round-trip: standard Kotlin sealed class ───────────────────────────────
    //
    // VirtualSealed.Concrete must interoperate with the kotlinx.serialization
    // sealed-class format in both directions.

    @Test
    fun `roundtrip - real sealed JSON can be decoded by VirtualSealed Concrete`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())
        val concrete = registry[serializer<Shape>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        val realJson = json.encodeToString(serializer<Shape>(), Shape.Circle(3.0))
        // kotlinx.serialization produces: {"type":"BugTest.Circle","radius":3.0}

        val vi = json.decodeFromString(concrete, realJson)
        assertEquals("BugTest.Circle", vi.option.name)
        val circleInstance = vi.value as VirtualInstance
        assertEquals(3.0, circleInstance.values[0])
    }

    @Test
    fun `roundtrip - VirtualSealed Concrete output can be decoded by real sealed serializer`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())
        val concrete = registry[serializer<Shape>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        // Build a VirtualSealedInstance for Circle(3.0)
        val circleVt = registry.virtualTypes["BugTest.Circle"] as VirtualStruct
        val circleConcrete = circleVt.Concrete(registry, arrayOf())
        val circleInstance = circleConcrete(mapOf(circleVt.fields.first() to 3.0))
        val circleOption = concrete.sealed.options.first { it.name == "BugTest.Circle" }
        val vi = VirtualSealedInstance(circleOption, circleInstance)

        val virtualJson = json.encodeToString(concrete, vi)

        val decoded = json.decodeFromString(serializer<Shape>(), virtualJson)
        assertEquals(Shape.Circle(3.0), decoded)
    }

    @Test
    fun `roundtrip - full round-trip through VirtualSealed Concrete preserves value`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())
        val concrete = registry[serializer<Shape>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        listOf(Shape.Circle(3.0), Shape.Square(5.0)).forEach { original ->
            val realJson = json.encodeToString(serializer<Shape>(), original)
            val vi = json.decodeFromString(concrete, realJson)
            val reEncoded = json.encodeToString(concrete, vi)
            val decoded = json.decodeFromString(serializer<Shape>(), reEncoded)
            assertEquals(original, decoded, "Full round-trip must preserve $original")
        }
    }

    // ── Object subtypes ─────────────────────────────────────────────────────────

    @Serializable
    sealed interface Status {
        @Serializable
        @SerialName("BugTest.Idle")
        data object Idle : Status
        @Serializable
        @SerialName("BugTest.Working")
        data class Working(val job: String) : Status
    }

    @Test
    fun `object subclass registers as a VirtualStruct with no fields`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Status>())

        val idle = registry.virtualTypes["BugTest.Idle"]
        assertTrue(idle is VirtualStruct, "Idle should be registered as a VirtualStruct, was $idle")
        assertTrue(idle.fields.isEmpty())
    }

    @Test
    fun `roundtrip - sealed type with an object subclass preserves value`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Status>())
        val concrete = registry[serializer<Status>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        listOf(Status.Idle, Status.Working("haul")).forEach { original ->
            val realJson = json.encodeToString(serializer<Status>(), original)
            val vi = json.decodeFromString(concrete, realJson)
            val reEncoded = json.encodeToString(concrete, vi)
            val decoded = json.decodeFromString(serializer<Status>(), reEncoded)
            assertEquals(original, decoded, "Full round-trip must preserve $original")
        }
    }

    // kotlinx orders sealed options by serial name, so "BugTest.Idle" is the first option and the default.
    @Test
    fun `object subclass as the first option is the default and encodes like the real one`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Status>())
        val concrete = registry[serializer<Status>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        val default = concrete.default
        assertEquals("BugTest.Idle", default.option.name)
        assertEquals(
            json.parseToJsonElement(json.encodeToString(serializer<Status>(), Status.Idle)),
            json.parseToJsonElement(json.encodeToString(concrete, default)),
        )
    }

    // ── KSerializerWithDefault conformance ──────────────────────────────────────

    /**
     * VirtualSealed.Concrete implements KSerializerWithDefault<VirtualSealedInstance>, matching
     * VirtualStruct.Concrete, so an `is KSerializerWithDefault` check is now statically true and
     * proves nothing at runtime. What is worth guarding is the value `default` produces: the first
     * declared option, carrying that option's own field defaults.
     */
    @Test
    fun `VirtualSealed Concrete default wraps the first option's own default`() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(serializer<Shape>())
        val concrete = registry[serializer<Shape>().descriptor.serialName, arrayOf()] as VirtualSealed.Concrete

        val circleVt = registry.virtualTypes["BugTest.Circle"] as VirtualStruct
        val circleDefault = circleVt.Concrete(registry, arrayOf()).default

        val sealedDefault = concrete.default
        assertEquals("BugTest.Circle", sealedDefault.option.name, "default should pick the first declared option")
        val wrapped = assertIs<VirtualInstance>(sealedDefault.value, "sealed default should wrap a struct instance")
        assertEquals("BugTest.Circle", wrapped.type.serialName, "wrapped value should be an instance of that option")
        // VirtualStruct.Concrete is a plain inner class with identity equality, so two separately
        // constructed instances of the same type are never equal — compare field values instead.
        assertEquals(circleDefault.values, wrapped.values, "wrapped value should carry the option's field defaults")
    }
}
