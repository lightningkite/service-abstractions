package com.lightningkite.services.database.optics

import com.lightningkite.services.data.Queryable
import com.lightningkite.services.database.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.test.*

@Queryable
sealed interface GenericResult<out T>

@Queryable
data class GenericOk<T>(val value: T) : GenericResult<T>

@Queryable
data class GenericErr(val message: String) : GenericResult<Nothing>

@Queryable
data class GenericIntOnly(val n: Int) : GenericResult<Int>

// Claude: U doesn't appear in the supertype, so no asGenericWeird is generated.
@Queryable
data class GenericWeird<T, U>(val a: T, val b: U) : GenericResult<T>

@Queryable
data class HoldsGenericResult(val result: GenericResult<String>)

class GenericSealedOpticTest {
    private val intResult = GenericResult.serializer(Int.serializer())

    private fun <T> assertConditionRoundTrips(serializer: KSerializer<T>, condition: Condition<T>) {
        val conditionSerializer = Condition.serializer(serializer)
        assertEquals(condition, Json.decodeFromString(conditionSerializer, Json.encodeToString(conditionSerializer, condition)))
    }

    private fun <T> assertModificationRoundTrips(serializer: KSerializer<T>, modification: Modification<T>) {
        val modificationSerializer = Modification.serializer(serializer)
        assertEquals(modification, Json.decodeFromString(modificationSerializer, Json.encodeToString(modificationSerializer, modification)))
    }

    @Test
    fun getNarrowsToTheVariant() {
        val asOk = GenericResult.asGenericOk<Int>()
        assertEquals(GenericOk(1), asOk.get(GenericOk(1)))
        assertNull(asOk.get(GenericErr("no")))
        assertNull(asOk.get(GenericIntOnly(1)))
        assertNull(asOk.get(GenericWeird(1, "a")))
    }

    @Test
    fun setOnlyReplacesTheVariant() {
        val asOk = GenericResult.asGenericOk<Int>()
        assertEquals(GenericOk(2), asOk.set(GenericOk(1), GenericOk(2)))
        assertEquals(GenericErr("no"), asOk.set(GenericErr("no"), GenericOk(2)))
    }

    @Test
    fun conditionThroughVariant() {
        val condition = GenericResult.asGenericOk<Int>().value eq 1
        assertTrue(condition(GenericOk(1)))
        assertFalse(condition(GenericOk(2)))
        assertFalse(condition(GenericErr("no")))
        assertFalse(condition(GenericIntOnly(1)))
        assertConditionRoundTrips(intResult, condition)
    }

    @Test
    fun modificationThroughVariant() {
        val modification = GenericResult.asGenericOk<Int>().value assign 5
        assertEquals(GenericOk(5), modification(GenericOk(1)))
        assertEquals(GenericErr("no"), modification(GenericErr("no")))
        assertEquals(GenericIntOnly(1), modification(GenericIntOnly(1)))
        assertModificationRoundTrips(intResult, modification)
    }

    @Test
    fun variantWithFixedTypeArgument() {
        assertEquals(GenericIntOnly(3), GenericResult.asGenericIntOnly.get(GenericIntOnly(3)))
        assertNull(GenericResult.asGenericIntOnly.get(GenericOk(3)))
        val condition = IdentityLens(intResult).asGenericIntOnly.n eq 3
        assertTrue(condition(GenericIntOnly(3)))
        assertFalse(condition(GenericOk(3)))
        assertConditionRoundTrips(intResult, condition)

        val lens: Lens<GenericResult<String>, GenericResult<String>> = Lens(GenericResult.serializer(String.serializer()))
        lens.asType(serializer<GenericWeird<String, Int>>())
    }

    @Test
    fun serializersAreCachedPerTypeArgument() {
        assertNotEquals(KSerializerKey(GenericResult.serializer(Int.serializer())), KSerializerKey(GenericResult.serializer(String.serializer())))
        assertConditionRoundTrips(GenericResult.serializer(String.serializer()), GenericResult.asGenericOk<String>().value eq "a")
        assertConditionRoundTrips(intResult, GenericResult.asGenericOk<Int>().value eq 1)
        assertModificationRoundTrips(GenericResult.serializer(String.serializer()), GenericResult.asGenericOk<String>().value assign "a")
        assertModificationRoundTrips(intResult, GenericResult.asGenericOk<Int>().value assign 1)
    }

    @Test
    fun identityLensMatchesTheCompanion() {
        assertEquals(GenericResult.asGenericOk<Int>(), IdentityLens(intResult).asGenericOk)
    }

    @Test
    fun variantInsideAField() {
        val holderSerializer = HoldsGenericResult.serializer()
        val condition = HoldsGenericResult.result.asGenericOk.value eq "a"
        assertTrue(condition(HoldsGenericResult(GenericOk("a"))))
        assertFalse(condition(HoldsGenericResult(GenericOk("b"))))
        assertFalse(condition(HoldsGenericResult(GenericErr("a"))))
        assertConditionRoundTrips(holderSerializer, condition)

        val modification = HoldsGenericResult.result.asGenericOk.value assign "z"
        assertEquals(HoldsGenericResult(GenericOk("z")), modification(HoldsGenericResult(GenericOk("a"))))
        assertEquals(HoldsGenericResult(GenericErr("a")), modification(HoldsGenericResult(GenericErr("a"))))
        assertModificationRoundTrips(holderSerializer, modification)
    }
}
