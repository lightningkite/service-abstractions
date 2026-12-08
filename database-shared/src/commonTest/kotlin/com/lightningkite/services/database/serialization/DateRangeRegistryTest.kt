@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import com.lightningkite.services.data.ClosedLocalDateRange
import com.lightningkite.services.data.OngoingLocalDateRange
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals

@Serializable
data class DateRangeHolder(
    val employed: OngoingLocalDateRange,
    val season: ClosedLocalDateRange,
)

class DateRangeRegistryTest {
    @Test
    fun aClientReadsRangesAsTheRealTypes() {
        val server = SerializationRegistry(EmptySerializersModule())
        server.registerVirtualDeep(DateRangeHolder.serializer())
        assertEquals(setOf(DateRangeHolder.serializer().descriptor.serialName), server.virtualTypes.keys)

        // What a schema-driven client receives and rebuilds.
        val shipped = Json.encodeToString(VirtualStruct.serializer(), server.virtualTypes.values.single() as VirtualStruct)
        val client = SerializationRegistry(EmptySerializersModule())
        client.register(Json.decodeFromString(VirtualStruct.serializer(), shipped))
        val holder = client[DateRangeHolder.serializer().descriptor.serialName, arrayOf()]!!

        val original = DateRangeHolder(
            employed = OngoingLocalDateRange(LocalDate(2026, 12, 4)),
            season = ClosedLocalDateRange(LocalDate(2026, 6, 1), LocalDate(2026, 8, 31)),
        )
        val read = Json.decodeFromString(holder, Json.encodeToString(DateRangeHolder.serializer(), original)) as VirtualInstance
        assertEquals(original.employed, read.values[0])
        assertEquals(original.season, read.values[1])
    }
}
