package com.lightningkite.services.files

import com.lightningkite.services.database.SerializationRegistry
import com.lightningkite.services.database.VirtualAlias
import com.lightningkite.services.database.VirtualTypeReference
import kotlinx.serialization.modules.SerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerFileVirtualTypeTest {
    @Test
    fun describedAsTheStringItsContextualSerializerWrites() {
        val registry = SerializationRegistry(SerializersModule { contextual(ServerFile::class, DirectServerFileSerializer) })
        registry.registerVirtualDeep(ServerFile.serializer())
        val type = registry.virtualTypes.getValue("com.lightningkite.services.files.ServerFile")
        assertEquals(VirtualTypeReference("kotlin.String", listOf(), false), (type as VirtualAlias).wraps)
    }
}
