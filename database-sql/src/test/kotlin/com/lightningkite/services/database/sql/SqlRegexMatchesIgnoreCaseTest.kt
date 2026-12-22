package com.lightningkite.services.database.sql

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.core.QueryBuilder
import kotlin.test.assertFalse
import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.*
import com.lightningkite.services.database.test.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.modules.EmptySerializersModule
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regression coverage for LIBRARY-BUGS.md #1: `RegexMatches(ignoreCase = true)` hardcoded
 * `caseSensitive = true` into Exposed's `RegexpOp`, so `ignoreCase` was silently dropped on SQL
 * backends while still honored in-memory and on Mongo — the same query returning different rows
 * depending on backend.
 */
class SqlRegexMatchesIgnoreCaseTest {
    private val database: com.lightningkite.services.database.Database by lazy {
        SqlDatabase("test", TestSettingContext(EmptySerializersModule())) {
            PooledDatabase(Database.connect("jdbc:h2:mem:regexIgnoreCaseTest;DB_CLOSE_DELAY=-1", "org.h2.Driver"), null)
        }
    }

    @Test
    fun ignoreCaseTrueMatchesRegardlessOfCase() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("ignoreCaseTrueMatchesRegardlessOfCase"))
        val upper = LargeTestModel(string = "HELLO world")
        val lower = LargeTestModel(string = "hello world")
        val nonMatching = LargeTestModel(string = "goodbye world")
        collection.insertMany(listOf(upper, lower, nonMatching))

        val condition = Condition<LargeTestModel> { it.string.mapCondition(Condition.RegexMatches("^hello", ignoreCase = true)) }
        val results = collection.find(condition).toList()
        assertEquals(setOf(upper._id, lower._id), results.map { it._id }.toSet())
    }

    @Test
    fun ignoreCaseFalseIsCaseSensitive() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("ignoreCaseFalseIsCaseSensitive"))
        val upper = LargeTestModel(string = "HELLO world")
        val lower = LargeTestModel(string = "hello world")
        collection.insertMany(listOf(upper, lower))

        val condition = Condition<LargeTestModel> { it.string.mapCondition(Condition.RegexMatches("^hello", ignoreCase = false)) }
        val results = collection.find(condition).toList()
        assertEquals(listOf(lower._id), results.map { it._id })
    }

    @Test
    fun patternIsAParameter() = runTest {
        val collection = database.prepare(DatabaseTableDefinition<LargeTestModel>("patternIsAParameter")) as SqlCollection<LargeTestModel>
        val condition = Condition<LargeTestModel> { it.string.mapCondition(Condition.RegexMatches("""back\slash'quote""")) }
        val format = SqlMapFormat(EmptySerializersModule())
        val sql = transaction(Database.connect("jdbc:h2:mem:patternIsAParameter", "org.h2.Driver")) {
            QueryBuilder(prepared = true).append(
                condition(condition, LargeTestModel.serializer(), collection.schema, format, SqlConditionContext(collection.schema, format))
            ).toString()
        }
        assertFalse(sql.contains("back"), sql)
    }
}
