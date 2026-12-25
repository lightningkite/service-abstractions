package com.lightningkite.services.files

import com.lightningkite.services.SettingContext
import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.data.Data
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.kfile.KFile
import com.lightningkite.services.files.test.FileSystemTests
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class KotlinxIoExternalFileSystemTest : FileSystemTests() {
    override val system: ExternalFileSystem =
        ExternalFileSystem.Settings("file://local/test?serveUrl=http://localhost:8080/files")
            .invoke("test", TestSettingContext())

    @Test
    override fun testSignedUrlAccess() { /*skip, not hosted*/
    }

    @Test
    override fun testSignedUpload() { /*skip, not hosted*/
    }

    val kfileSystem = KotlinxIoExternalFileSystem(
        "files",
        TestSettingContext(),
        KFile("local/test"),
        serveUrl = "http://localhost:8080/files"
    )

    @Test
    override fun testSingleUseUpload() { /*not hosted; see the acceptUpload tests below*/
    }

    @Test
    fun uploadUrl() {
        println(kfileSystem.root.then("test.txt").uploadUrl(1.minutes))
    }

    @Test
    fun uploadRequestCreatesOnlyOnce() = runTest {
        val file = kfileSystem.root.then("single-use", "${kotlin.random.Random.nextLong()}.txt")
        val request = file.uploadRequest(1.minutes)
        assertEquals("PUT", request.method)
        kfileSystem.acceptUpload(request.url, TypedData(Data.Text("first"), MediaType.Text.Plain))
        assertFailsWith<IllegalArgumentException> {
            kfileSystem.acceptUpload(request.url, TypedData(Data.Text("second"), MediaType.Text.Plain))
        }
        assertEquals("first", file.get()!!.data.text())
        file.delete()
    }

    /** Stripping the flag must break the signature, not turn the request into a reusable upload URL. */
    @Test
    fun uploadRequestFlagCannotBeStripped() = runTest {
        val file = kfileSystem.root.then("single-use", "${kotlin.random.Random.nextLong()}.txt")
        val stripped = file.uploadRequest(1.minutes).url.replace("&createOnly=true", "")
        assertFailsWith<IllegalArgumentException> {
            kfileSystem.acceptUpload(stripped, TypedData(Data.Text("x"), MediaType.Text.Plain))
        }
    }

    /** URLs from [ExternalFileSystem.uploadUrl] keep working as they always have, overwrites included. */
    @Test
    fun legacyUploadUrlsStillOverwrite() = runTest {
        val file = kfileSystem.root.then("single-use", "${kotlin.random.Random.nextLong()}.txt")
        val url = file.uploadUrl(1.minutes)
        kfileSystem.acceptUpload(url, TypedData(Data.Text("first"), MediaType.Text.Plain))
        kfileSystem.acceptUpload(url, TypedData(Data.Text("second"), MediaType.Text.Plain))
        assertEquals("second", file.get()!!.data.text())
        file.delete()
    }

    /**
     * [ExternalPath] segments are literal, so a path that reads as navigation can be built - a local
     * file system is the thing that has to refuse it, since it resolves paths against a real
     * hierarchy. Every operation must reject it, not just the ones a caller happens to test.
     */
    @Test
    fun traversal() = runTest {
        val escaping = listOf(
            ExternalPath(".."),
            ExternalPath("..", "test.txt"),
            ExternalPath("subfolder", "..", "..", "test.txt"),
            ExternalPath("."),
            ExternalPath("../test.txt"),      // one literal segment that contains a separator
            ExternalPath("..\\test.txt"),
            ExternalPath(""),
        )
        val content = TypedData(Data.Text("x"), MediaType.Text.Plain)
        for (path in escaping) {
            assertFailsWith<IllegalArgumentException>("get $path") { kfileSystem.get(path) }
            assertFailsWith<IllegalArgumentException>("getRange $path") { kfileSystem.getRange(path, 0L..1L) }
            assertFailsWith<IllegalArgumentException>("put $path") { kfileSystem.put(path, content) }
            assertFailsWith<IllegalArgumentException>("delete $path") { kfileSystem.delete(path) }
            assertFailsWith<IllegalArgumentException>("head $path") { kfileSystem.head(path) }
            assertFailsWith<IllegalArgumentException>("list $path") { kfileSystem.list(path) }
        }
        // Dots that are part of a longer name are ordinary names, not navigation.
        kfileSystem.root.then("test..txt")
        kfileSystem.root.then("subfolder/test..txt")
        kfileSystem.root.then(".test..txt")
        kfileSystem.root.then("subfolder/.test..txt")
    }

    /**
     * The serve URL is the one path an attacker can type, so parsing one must not be able to
     * manufacture a traversal - neither by writing it plainly nor by escaping it.
     */
    @Test
    fun servedUrlCannotTraverse() = runTest {
        val unsigned = KotlinxIoExternalFileSystem(
            "unsigned",
            TestSettingContext(),
            KFile("local/test"),
            serveUrl = "http://localhost:8080/files/",
        )
        assertFailsWith<IllegalArgumentException> {
            unsigned.parseExternalUrl("http://localhost:8080/files/../../etc/passwd")
        }
        // Escaped traversal parses to a literal segment, which the file system then refuses.
        val escaped = unsigned.parseExternalUrl("http://localhost:8080/files/_002e_002e/etc/passwd")!!
        assertEquals(listOf("..", "etc", "passwd"), escaped.path.parts)
        assertFailsWith<IllegalArgumentException> { escaped.get() }
    }

    /**
     * Content types are served back to browsers, so whoever can write a file must not be able to
     * choose the content type of a *different* file by writing its sidecar.
     */
    @Test
    fun contentTypeCannotBeForged() = runTest {
        val image = kfileSystem.root.then("photo.jpg")
        try {
            image.put(TypedData(Data.Text("not really a jpeg"), MediaType.Image.JPEG))

            // A file that merely looks like a sidecar is an ordinary file and changes nothing.
            val lookalike = kfileSystem.root.then("photo.jpg.contenttype")
            lookalike.put(TypedData(Data.Text("text/html"), MediaType.Text.Plain))
            assertEquals(MediaType.Image.JPEG, image.head()!!.type)
            assertEquals(MediaType.Image.JPEG, image.get()!!.mediaType)
            lookalike.delete()

            // The real sidecar lives in the reserved subtree, which is not addressable at all.
            assertFailsWith<IllegalArgumentException> {
                kfileSystem.root.then(".metadata/photo.jpg.contenttype")
                    .put(TypedData(Data.Text("text/html"), MediaType.Text.Plain))
            }
            assertFailsWith<IllegalArgumentException> { kfileSystem.root.then(".metadata").list() }
        } finally {
            image.delete()
        }
    }

    @Test
    fun signingKey() = runTest {
        // Path construction succeeds - the .signingKey path itself is a valid path. The guard
        // rejects direct operations against it, since it backs URL signing.
        assertFailsWith<IllegalArgumentException> {
            kfileSystem.root.then(".signingKey").put(TypedData(Data.Text("x"), MediaType.Text.Plain))
        }
        // Nested paths named .signingKey are unaffected - only the top-level file is reserved.
        kfileSystem.root.then("subfolder/.signingKey").put(TypedData(Data.Text("x"), MediaType.Text.Plain))
    }

    /** A host whose deployment secret derives a key per purpose, recording the purposes asked for. */
    private class SecretHost : SettingContext by TestSettingContext() {
        val purposes = mutableListOf<String>()
        override fun deriveSecret(purpose: String): ByteArray =
            ByteArray(32) { purpose.hashCode().plus(it).toByte() }.also { purposes += purpose }
    }

    private fun signedSystem(name: String, context: SettingContext, root: String) = KotlinxIoExternalFileSystem(
        name,
        context,
        KFile(root),
        serveUrl = "http://localhost:8080/files/",
        signedUrlDuration = 1.hours,
    )

    /**
     * With a derived secret, servers that keep files in different directories still verify each
     * other's URLs, and no key is written into the served directory.
     */
    @Test
    fun derivedSigningKey() {
        val host = SecretHost()
        val a = signedSystem("files", host, "build/test-files/derived-a")
        val b = signedSystem("files", host, "build/test-files/derived-b")
        assertEquals(listOf("files-local/files", "files-local/files"), host.purposes)

        val url = a.root.then("test.txt").signedUrl
        assertEquals(listOf("test.txt"), b.parseExternalUrl(url)!!.path.parts)
        assertEquals(listOf("test.txt"), b.parseUploadUrl(a.root.then("test.txt").uploadUrl(1.minutes))!!.path.parts)
        assertFalse(KFile("build/test-files/derived-a/.signingKey").exists())

        // Each setting name gets its own key.
        val other = signedSystem("other", host, "build/test-files/derived-a")
        assertFailsWith<IllegalArgumentException> { other.parseExternalUrl(url) }
    }

    /** Without a derived secret, the key comes from the `.signingKey` file in the root. */
    @Test
    fun fileSigningKeyWithoutDerivedSecret() {
        val a = signedSystem("files", TestSettingContext(), "build/test-files/file-key")
        assertTrue(KFile("build/test-files/file-key/.signingKey").exists())
        val b = signedSystem("other", TestSettingContext(), "build/test-files/file-key")
        assertEquals(listOf("test.txt"), b.parseExternalUrl(a.root.then("test.txt").signedUrl)!!.path.parts)
    }
}