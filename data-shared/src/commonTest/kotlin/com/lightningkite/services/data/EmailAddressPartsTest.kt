package com.lightningkite.services.data

import kotlin.test.Test
import kotlin.test.assertEquals

class EmailAddressPartsTest {
    @Test
    fun quotedLocalPartMayContainAnAt() {
        val address = "\"john@home\"@example.com".toEmailAddress()
        assertEquals("example.com", address.domain)
        assertEquals("\"john@home\"", address.localPart)
    }
}
