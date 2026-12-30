package com.lightningkite.services.data

import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaTypeInitializationTest {
    /** Each group is touched first in its own class loader, since classes initialize only once per loader. */
    @Test
    fun fromExtensionWorksWhicheverGroupIsUsedFirst() {
        val classPath = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }.toTypedArray()
        val expected = mapOf(
            "Application" to ("pdf" to "application/pdf"),
            "Audio" to ("flac" to "audio/flac"),
            "Image" to ("png" to "image/png"),
            "Text" to ("csv" to "text/csv; charset=UTF-8"),
            "Video" to ("webm" to "video/webm"),
        )
        val actual = expected.mapValues { (group, pair) ->
            URLClassLoader(classPath, ClassLoader.getSystemClassLoader().parent).use { loader ->
                val mediaType = "com.lightningkite.services.data.MediaType"
                Class.forName("$mediaType\$$group", true, loader)
                val companion = Class.forName(mediaType, true, loader).getField("Companion").get(null)
                pair.first to companion.javaClass.getMethod("fromExtension", String::class.java).invoke(companion, pair.first).toString()
            }
        }
        assertEquals(expected, actual)
    }
}
