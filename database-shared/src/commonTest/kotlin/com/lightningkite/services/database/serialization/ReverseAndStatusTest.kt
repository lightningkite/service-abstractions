@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import com.lightningkite.services.data.Queryable
import com.lightningkite.services.data.Reverse
import com.lightningkite.services.data.Status
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals

@Queryable
data class ReverseAndStatusModel(
    @Reverse("X") val parent: String,
    @Status val state: String,
)

class ReverseAndStatusTest {
    private val reverseX = SerializableAnnotation(
        "com.lightningkite.services.data.Reverse",
        mapOf("name" to SerializableAnnotationValue.StringValue("X")),
    )
    private val status = SerializableAnnotation("com.lightningkite.services.data.Status", mapOf())

    @Test
    fun fieldsExposeTheAnnotations() {
        assertEquals(listOf(reverseX), ReverseAndStatusModel.parent.serializableAnnotations)
        assertEquals(listOf(status), ReverseAndStatusModel.state.serializableAnnotations)
    }

    @Test
    fun annotationsSurviveTheVirtualStruct() {
        val registry = SerializationRegistry(EmptySerializersModule())
        registry.registerVirtualDeep(ReverseAndStatusModel.serializer())
        val struct = registry.virtualTypes.getValue(ReverseAndStatusModel.serializer().descriptor.serialName) as VirtualStruct

        val decoded = Json.decodeFromString(VirtualStruct.serializer(), Json.encodeToString(VirtualStruct.serializer(), struct))

        assertEquals(listOf(reverseX), decoded.fields.single { it.name == "parent" }.annotations)
        assertEquals(listOf(status), decoded.fields.single { it.name == "state" }.annotations)
    }
}
