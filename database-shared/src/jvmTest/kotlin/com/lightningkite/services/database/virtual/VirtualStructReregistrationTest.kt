@file:Suppress("PackageDirectoryMismatch")

package com.lightningkite.services.database

import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** What happens when a runtime-defined struct changes but keeps its serial name. */
class VirtualStructReregistrationTest {
    private fun version1(serialName: String) = VirtualStruct(
        serialName = serialName,
        annotations = listOf(),
        fields = listOf(
            VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = true, annotations = listOf(), defaultCode = "Uuid.random()"),
            VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
        ),
        parameters = listOf(),
    )

    private fun version2(serialName: String) = VirtualStruct(
        serialName = serialName,
        annotations = listOf(),
        fields = listOf(
            VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = true, annotations = listOf(), defaultCode = "Uuid.random()"),
            VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
            VirtualField(2, "score", VirtualTypeReference("kotlin.Int", listOf(), false), optional = true, annotations = listOf(), defaultJson = "7"),
        ),
        parameters = listOf(),
    )

    @Test
    fun registeringAChangedStructUnderTheSameNameIsIgnored() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.register(version1("reregtest.Ignored"))

        val returned = registry.register(version2("reregtest.Ignored"))

        // register returns its argument even though the registry kept the old version.
        assertEquals(version2("reregtest.Ignored"), returned)
        assertEquals(version1("reregtest.Ignored"), registry.virtualTypes["reregtest.Ignored"])
        val concrete = registry["reregtest.Ignored", arrayOf()] as VirtualStruct.Concrete
        assertEquals(2, concrete.descriptor.elementsCount)
    }

    @Test
    fun aFreshRegistrySeesTheNewVersion() {
        val old = SerializationRegistry(EmptySerializersModule())
        old.register(version1("reregtest.Fresh"))
        val new = SerializationRegistry(EmptySerializersModule())
        new.register(version2("reregtest.Fresh"))

        val concrete = new["reregtest.Fresh", arrayOf()] as VirtualStruct.Concrete
        assertEquals(3, concrete.descriptor.elementsCount)
        assertSame<Any?>(concrete, new["reregtest.Fresh", arrayOf()])
    }

    // Fails: ConditionSerializer and ModificationSerializer cache their options globally by KSerializerKey, which
    // compares only serial name, serializer class and type arguments. The new struct gets the old struct's fields
    // until the JVM restarts, whatever registry it came from.
    @Ignore
    @Test
    fun conditionsForTheNewVersionDecodeAfterTheOldVersionWasUsed() {
        val old = SerializationRegistry(EmptySerializersModule())
        old.register(version1("reregtest.Conditions"))
        val oldConcrete = old["reregtest.Conditions", arrayOf()] as VirtualStruct.Concrete
        Json.decodeFromString(Condition.serializer(oldConcrete), """{"name":{"Equal":"Alice"}}""")

        val new = SerializationRegistry(EmptySerializersModule())
        new.register(version2("reregtest.Conditions"))
        val newConcrete = new["reregtest.Conditions", arrayOf()] as VirtualStruct.Concrete
        val condition = Json.decodeFromString(Condition.serializer(newConcrete), """{"score":{"Equal":7}}""")

        assertEquals(true, condition(newConcrete(mapOf(newConcrete.struct.fields[1] to "Bob"))))
    }

    // Fails for the same reason as conditionsForTheNewVersionDecodeAfterTheOldVersionWasUsed.
    @Ignore
    @Test
    fun modificationsForTheNewVersionDecodeAfterTheOldVersionWasUsed() {
        val old = SerializationRegistry(EmptySerializersModule())
        old.register(version1("reregtest.Modifications"))
        val oldConcrete = old["reregtest.Modifications", arrayOf()] as VirtualStruct.Concrete
        Json.decodeFromString(Modification.serializer(oldConcrete), """{"name":{"Assign":"Alice"}}""")

        val new = SerializationRegistry(EmptySerializersModule())
        new.register(version2("reregtest.Modifications"))
        val newConcrete = new["reregtest.Modifications", arrayOf()] as VirtualStruct.Concrete
        val modification = Json.decodeFromString(Modification.serializer(newConcrete), """{"score":{"Assign":9}}""")

        assertEquals(9, modification(newConcrete(mapOf(newConcrete.struct.fields[1] to "Bob"))).values[2])
    }
}
