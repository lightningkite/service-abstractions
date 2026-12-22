package com.lightningkite.services.cache.dynamodb

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.cache.get
import com.lightningkite.services.cache.set
import com.lightningkite.services.cache.setIfNotExists
import com.lightningkite.services.cache.test.CacheTest
import com.lightningkite.services.test.runTestWithClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import software.amazon.awssdk.services.dynamodb.model.DescribeTimeToLiveRequest
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The shared cache tests, against a DynamoDB that never gets round to deleting expired items. */
class DynamoDbCacheFakeTest : CacheTest() {
    private val fake = FakeDynamoDb()
    override val cache = DynamoDbCache("test", { fake }, context = TestSettingContext())
    override val waitScale: Duration = 2.seconds
    override fun runSuspendingTest(body: suspend CoroutineScope.() -> Unit) = runBlocking { body() }

    @Test
    fun entryLivesAtLeastItsTimeToLive() = runTestWithClock {
        delay(900.milliseconds) // Expiry is stored in whole seconds, and the test clock starts exactly on one.
        cache.set("short", 1, 200.milliseconds)
        cache.set("long", 1, 2.seconds)
        delay(150.milliseconds)
        assertEquals(1, cache.get<Int>("short"))
        assertFalse(cache.setIfNotExists("short", 2))
        delay(1750.milliseconds)
        assertEquals(1, cache.get<Int>("long"))
        assertFalse(cache.setIfNotExists("long", 2))
    }

    @Test
    fun recoversWhenTheFirstRequestFails() = runSuspendingTest {
        fake.onRequest = {
            if (it is DescribeTimeToLiveRequest) throw DynamoDbException.builder().message("Rate exceeded").build()
        }
        assertFailsWith<DynamoDbException> { cache.get<Int>("key") }
        fake.onRequest = {}
        cache.set("key", 1)
        assertEquals(1, cache.get<Int>("key"))
    }
}
