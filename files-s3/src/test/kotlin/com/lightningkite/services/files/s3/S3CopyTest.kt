package com.lightningkite.services.files.s3

import com.lightningkite.services.TestSettingContext
import kotlinx.coroutines.test.runTest
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3AsyncClient
import software.amazon.awssdk.services.s3.model.*
import java.time.Instant
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class S3CopyTest {
    private class FakeS3(val keys: MutableSet<String>) : S3AsyncClient {
        override fun serviceName(): String = "s3"
        override fun close() = Unit

        override fun headObject(request: HeadObjectRequest): CompletableFuture<HeadObjectResponse> =
            if (request.key() in keys) CompletableFuture.completedFuture(HeadObjectResponse.builder().contentLength(1).contentType("text/plain").lastModified(Instant.EPOCH).build())
            else CompletableFuture.failedFuture(NoSuchKeyException.builder().statusCode(404).build())

        override fun copyObject(request: CopyObjectRequest): CompletableFuture<CopyObjectResponse> = when {
            request.sourceKey() !in keys -> CompletableFuture.failedFuture(NoSuchKeyException.builder().statusCode(404).build())
            request.sourceKey() == request.destinationKey() -> CompletableFuture.failedFuture(
                S3Exception.builder().statusCode(400)
                    .message("This copy request is illegal because it is trying to copy an object to itself").build()
            )
            else -> {
                keys += request.destinationKey()
                CompletableFuture.completedFuture(CopyObjectResponse.builder().build())
            }
        }
    }

    private val fake = FakeS3(mutableSetOf("a.txt"))
    private val system = S3ExternalFileSystem(
        name = "test",
        region = Region.US_EAST_1,
        credentialProvider = AnonymousCredentialsProvider.create(),
        bucket = "test-bucket",
        signedUrlDuration = null,
        context = TestSettingContext(),
    ).also {
        val field = S3ExternalFileSystem::class.java.getDeclaredField("s3Async\$delegate")
        field.isAccessible = true
        field.set(it, lazyOf(fake))
    }

    @Test
    fun copies() = runTest {
        system.root.then("a.txt").copyTo(system.root.then("b.txt"))
        assertEquals(setOf("a.txt", "b.txt"), fake.keys)
    }

    @Test
    fun copyingAFileOntoItselfDoesNothing() = runTest {
        system.root.then("a.txt").copyTo(system.root.then("a.txt"))
        assertEquals(setOf("a.txt"), fake.keys)
    }

    @Test
    fun copyingAMissingFileIsAnIllegalArgument() = runTest {
        for (destination in listOf("b.txt", "missing.txt")) assertFailsWith<IllegalArgumentException> {
            system.root.then("missing.txt").copyTo(system.root.then(destination))
        }
    }
}
