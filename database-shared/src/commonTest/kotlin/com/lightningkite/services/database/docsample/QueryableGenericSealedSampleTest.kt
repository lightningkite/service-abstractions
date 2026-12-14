package com.lightningkite.services.database.docsample

import com.lightningkite.services.data.Queryable
import com.lightningkite.services.database.*
import com.lightningkite.services.database.optics.*
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.*

// Claude: the generic sealed sample from the @Queryable KDoc, verbatim; keep the two in sync.
@Queryable
sealed interface Result<out T>

@Queryable
data class Ok<T>(val value: T) : Result<T>

@Queryable
data object Failure : Result<Nothing>

class QueryableGenericSealedSampleTest {
    private val serializer = Result.serializer(Int.serializer())

    @Test
    fun documentedDeclarationsHaveTheirDocumentedTypes() {
        val companionOk: Optic<Result<Int>, Ok<Int>> = Result.asOk<Int>()
        val opticOk: Optic<Result<Int>, Ok<Int>> = Lens(serializer).asOk
        val companionFailure: Optic<Result<Int>, Failure> = Result.asFailure<Int>()
        val opticFailure: Optic<Result<Int>, Failure> = Lens(serializer).asFailure

        assertEquals(Ok(1), companionOk.get(Ok(1)))
        assertNull(companionOk.get(Failure))
        assertEquals(Ok(1), opticOk.get(Ok(1)))
        assertEquals(Failure, companionFailure.get(Failure))
        assertNull(companionFailure.get(Ok(1)))
        assertEquals(Failure, opticFailure.get(Failure))
    }

    @Test
    fun documentedQueriesWork() {
        val conditionSerializer = Condition.serializer(serializer)

        val okCondition = Result.asOk<Int>().value eq 1
        assertTrue(okCondition(Ok(1)))
        assertFalse(okCondition(Failure))
        assertEquals(okCondition, Json.decodeFromString(conditionSerializer, Json.encodeToString(conditionSerializer, okCondition)))

        val isFailure = Result.asFailure<Int>().mapCondition(Condition.Always)
        assertTrue(isFailure(Failure))
        assertFalse(isFailure(Ok(1)))
        assertEquals(isFailure, Json.decodeFromString(conditionSerializer, Json.encodeToString(conditionSerializer, isFailure)))
    }
}
