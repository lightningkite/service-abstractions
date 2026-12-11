package com.lightningkite.services.files.s3

import com.lightningkite.services.TestSettingContext
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * Offline checks of the single-use upload request. Whether S3 actually refuses the second upload is
 * covered by the shared suite's `testSingleUseUpload`, which needs a real bucket.
 */
class S3UploadRequestTest {
    private val system = S3ExternalFileSystem(
        name = "test",
        region = Region.US_EAST_1,
        credentialProvider = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("AKIAEXAMPLEKEYID0000", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY")
        ),
        bucket = "example-bucket",
        signedUrlDuration = 1.hours,
        context = TestSettingContext(),
    )

    @Test
    fun ifNoneMatchIsSignedAndHandedToTheClient() {
        val request = system.root.then("uploads", "a.file").uploadRequest(1.hours)
        assertEquals("PUT", request.method)
        val signedHeaders = request.url.substringAfter("X-Amz-SignedHeaders=").substringBefore('&')
        assertTrue("if-none-match" in signedHeaders.lowercase(), request.url)
        assertEquals("*", request.headers.entries.single { it.key.equals("if-none-match", ignoreCase = true) }.value)
        assertTrue(request.headers.keys.none { it.equals("host", ignoreCase = true) }, "Host is the client's to set")
    }
}
