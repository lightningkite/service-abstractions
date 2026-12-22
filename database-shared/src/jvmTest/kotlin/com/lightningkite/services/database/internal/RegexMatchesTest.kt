@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RegexMatchesTest {
    @Test
    fun ordinaryPatternsMatchLongText() {
        val text = "lorem ipsum ".repeat(100_000)
        assertFalse(Condition.RegexMatches("dolor")(text))
        assertFalse(Condition.RegexMatches(".*foo.*")(text.take(10_000)))
        assertTrue(Condition.RegexMatches("dolor$")(text + "dolor"))
        assertTrue(Condition.RegexMatches("DOLOR", ignoreCase = true)(text + "dolor"))
    }

    @Test
    fun expensivePatternsStop() {
        for (pattern in listOf("(.*a){20}$", """([a-z]+)*\1x""", "a*a*a*a*a*a*a*b")) {
            var result: Result<Boolean>? = null
            // A daemon, so a match that never ends fails the test instead of hanging it.
            val matching = thread(isDaemon = true) {
                result = runCatching { Condition.RegexMatches(pattern)("a".repeat(100) + "!") }
            }
            matching.join(30_000)
            assertIs<IllegalStateException>(result?.exceptionOrNull(), pattern)
        }
    }
}
