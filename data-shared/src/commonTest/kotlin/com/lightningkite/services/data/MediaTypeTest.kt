package com.lightningkite.services.data

import kotlin.test.Test
import kotlin.test.assertEquals

class MediaTypeTest {
    @Test
    fun extensionReversesFromExtension() {
        for (extension in listOf("json", "png", "txt", "csv", "html", "css", "js", "mp4"))
            assertEquals(extension, MediaType.fromExtension(extension).extension)
        assertEquals("txt", MediaType("text/plain").extension)
        assertEquals("unknown", MediaType("application/x-nothing").extension)
    }
}
