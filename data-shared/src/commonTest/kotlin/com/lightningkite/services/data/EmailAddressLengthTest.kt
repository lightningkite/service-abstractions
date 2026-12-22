package com.lightningkite.services.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class EmailAddressLengthTest {
    @Test
    fun addressesUpToTheStandardLengthAreAccepted() {
        val longest = "a".repeat(64) + "@" + "b".repeat(251) + ".com"
        assertEquals(320, longest.length)
        assertEquals(longest, longest.toEmailAddress().raw)
    }

    @Test
    fun longerAddressesAreNotEmailAddresses() {
        for (long in listOf(
            "\"" + "a".repeat(100_000) + "\"@example.com",
            "a@" + "b.".repeat(100_000) + "com",
            "a.".repeat(100_000) + "a@example.com",
        )) {
            assertNull(long.toEmailAddressOrNull())
            @Suppress("DEPRECATION")
            assertFailsWith<IllegalArgumentException> { EmailAddress(long) }
        }
    }
}
