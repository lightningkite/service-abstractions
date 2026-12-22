package com.lightningkite.services.database.sql

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals

/** Conditions SQL can't express are finished in memory. */
class SqlInMemoryConditionTest {
    private val database = SqlDatabase("test", TestSettingContext()) {
        PooledDatabase(Database.connect("jdbc:h2:mem:inMemoryConditionTest;DB_CLOSE_DELAY=-1", "org.h2.Driver"), null)
    }

    private val matching = LargeTestModel(int = 1, list = listOf(1, 2), string = "a")
    private val other = LargeTestModel(int = 10, list = listOf(3), string = "b")
    private val listIs12 = Condition<LargeTestModel> { it.list eq listOf(1, 2) }

    private suspend fun table(name: String) =
        database.prepare(DatabaseTableDefinition<LargeTestModel>(name)).also { it.insertMany(listOf(matching, other)) }

    @Test
    fun deleteManyIgnoringOld() = runTest {
        val table = table("deleteManyIgnoringOld")
        assertEquals(1, table.deleteManyIgnoringOld(listIs12))
        assertEquals(listOf(other), table.find(Condition.Always).toList())
    }

    @Test
    fun groupCount() = runTest {
        assertEquals(mapOf("a" to 1), table("groupCount").groupCount(listIs12, LargeTestModel.string))
    }

    @Test
    fun aggregate() = runTest {
        assertEquals(1.0, table("aggregate").aggregate(Aggregate.Sum, listIs12, LargeTestModel.int))
    }

    @Test
    fun groupAggregate() = runTest {
        assertEquals(
            mapOf("a" to 1.0),
            table("groupAggregate").groupAggregate(Aggregate.Sum, listIs12, LargeTestModel.string, LargeTestModel.int),
        )
    }
}
