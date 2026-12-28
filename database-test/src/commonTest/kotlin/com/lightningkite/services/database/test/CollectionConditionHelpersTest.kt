package com.lightningkite.services.database.test

import com.lightningkite.services.database.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CollectionConditionHelpersTest {
    @Test
    fun contains() {
        val condition = LargeTestModel.list contains 2
        assertEquals(LargeTestModel.list.any(Condition.Equal(2)), condition)
        assertTrue(condition(LargeTestModel(list = listOf(1, 2))))
        assertFalse(condition(LargeTestModel(list = listOf(1, 3))))
        assertTrue((LargeTestModel.set contains 2)(LargeTestModel(set = setOf(2))))
    }

    @Test
    fun containsAny() {
        val condition = LargeTestModel.list containsAny listOf(2, 3)
        assertEquals(LargeTestModel.list.any(Condition.Inside(setOf(2, 3))), condition)
        assertTrue(condition(LargeTestModel(list = listOf(1, 3))))
        assertFalse(condition(LargeTestModel(list = listOf(1, 4))))
        assertFalse((LargeTestModel.list containsAny emptyList())(LargeTestModel(list = listOf(1))))
    }

    @Test
    fun stringContainsStillMeansSubstring() {
        assertEquals(LargeTestModel.string.mapCondition(Condition.StringContains("ab", ignoreCase = true)), LargeTestModel.string contains "ab")
    }
}
