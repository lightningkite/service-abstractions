@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.*

class SealedTypeDiscriminatorTest {
    private val ok = SealedTypeDiscriminator(GenericOk.serializer(Int.serializer()))
    private val intOnly = SealedTypeDiscriminator(GenericIntOnly.serializer())
    private val weird = SealedTypeDiscriminator(GenericWeird.serializer(Int.serializer(), String.serializer()))

    @Test
    fun countsTypeArguments() {
        assertEquals(1, ok.typeArgumentCount)
        assertEquals(0, intOnly.typeArgumentCount)
        assertEquals(2, weird.typeArgumentCount)
    }

    @Test
    fun typeArgumentsAreNotPartOfTheIdentity() {
        assertEquals<Any>(ok, SealedTypeDiscriminator(GenericOk.serializer(String.serializer())))
        assertTrue(SealedTypeDiscriminator(GenericOk.serializer(String.serializer())).matches(GenericOk(1)))
    }

    @Test
    fun matchesGenericVariant() {
        assertTrue(ok.matches(GenericOk(1)))
        assertTrue(ok.matches(GenericOk<String?>(null)))
        assertFalse(ok.matches(GenericErr("no")))
    }

    @Test
    fun rejectsVariantsWithAnotherTypeArgumentCount() {
        // Claude: the value's class takes fewer, more, or the same number of type arguments than the discriminator's.
        assertFalse(ok.matches(GenericIntOnly(1)))
        assertFalse(ok.matches(GenericWeird(1, "a")))
        assertFalse(intOnly.matches(GenericOk(1)))
        assertFalse(intOnly.matches(GenericWeird(1, "a")))
        assertFalse(weird.matches(GenericOk(1)))
        assertFalse(weird.matches(GenericIntOnly(1)))
        assertTrue(intOnly.matches(GenericIntOnly(1)))
        assertTrue(weird.matches(GenericWeird(1, "a")))
    }

    @Test
    fun rejectsNull() {
        assertFalse(ok.matches(null))
    }

    @Test
    fun nonGenericSealedStillMatches() {
        val foo = SealedTypeDiscriminator(Polymorphic.Foo.serializer())
        assertEquals(0, foo.typeArgumentCount)
        assertTrue(foo.matches(Polymorphic.Foo("a")))
        assertFalse(foo.matches(Polymorphic.Bar(1)))
    }

    @Test
    fun serializesWithoutTypeArgumentsAsTheBareSerialName() {
        val serializer = SealedTypeDiscriminator.serializer(Polymorphic.Foo.serializer())
        val foo = SealedTypeDiscriminator(Polymorphic.Foo.serializer())
        val encoded = "\"${Polymorphic.Foo.serializer().descriptor.serialName}\""
        assertEquals(encoded, Json.encodeToString(serializer, foo))
        assertEquals(foo, Json.decodeFromString(serializer, encoded))
    }

    @Test
    fun serializesTypeArgumentCount() {
        val serializer = SealedTypeDiscriminator.serializer(GenericOk.serializer(Int.serializer()))
        assertEquals("\"${ok.serialName}#1\"", Json.encodeToString(serializer, ok))
        assertEquals(ok, Json.decodeFromString(serializer, Json.encodeToString(serializer, ok)))

        val weirdSerializer = SealedTypeDiscriminator.serializer(GenericWeird.serializer(Int.serializer(), String.serializer()))
        assertEquals(weird, Json.decodeFromString(weirdSerializer, Json.encodeToString(weirdSerializer, weird)))
    }

    @Test
    fun keepsAHashThatIsNotACount() {
        val serializer = SealedTypeDiscriminator.serializer(Polymorphic.Foo.serializer())
        val decoded = Json.decodeFromString(serializer, "\"com.example.Odd#Name\"")
        assertEquals("com.example.Odd#Name", decoded.serialName)
        assertEquals(0, decoded.typeArgumentCount)
    }
}
