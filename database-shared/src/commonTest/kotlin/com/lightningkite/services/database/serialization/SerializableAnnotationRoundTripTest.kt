@file:Suppress("PackageDirectoryMismatch", "DEPRECATION")
package com.lightningkite.services.database

import com.lightningkite.services.data.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SerializableAnnotationRoundTripTest {
    @Test
    fun everyBuiltInAnnotationComesBackAsItWent() {
        val annotations: List<Annotation> = listOf(
            NaturalSort(arrayOf("a", "-b")),
            AdminSearchFields(arrayOf("a", "b")),
            AdminTableColumns(arrayOf("a")),
            AdminTitleFields(arrayOf("a", "b")),
            AdminHidden(),
            AdminViewOnly(),
            Multiline(),
            UiWidget("color"),
            JsonSchemaFormat("email"),
            IntegerRange(-1, 10),
            FloatRange(0.5, 2.5),
            ExpectedPattern("[a-z]+"),
            DisplayName("Name"),
            Hint("A hint"),
            MimeType("image/*", "text/plain", blacklist = arrayOf("image/svg+xml"), maxSize = 1000),
            MaxLength(10, 4),
            MaxSize(3, 1),
            Denormalized("calc"),
            Description("Text"),
            Reverse("Children"),
            Status(),
            DoesNotNeedLabel(),
            Group("Group"),
            Sentence("is a sentence"),
            Importance(3),
            Index(IndexUniqueness.Unique, "byName"),
            IndexSet(arrayOf("a", "b"), IndexUniqueness.UniqueNullSparse, "pair"),
            TextIndex(arrayOf("a", "b")),
        )
        for (annotation in annotations) {
            val serializable = SerializableAnnotation.parseOrNull(annotation)!!
            assertEquals(annotation, serializable.toAnnotationOrNull(), "for $serializable")
        }
    }

    @Test
    fun referencesAreNotRebuiltBecauseOnlyTheSerialNameIsKept() {
        assertNull(SerializableAnnotation.parseOrNull(References(String::class))!!.toAnnotationOrNull())
        assertNull(SerializableAnnotation.parseOrNull(MultipleReferences(String::class))!!.toAnnotationOrNull())
    }

    @Test
    fun valuesThatDontFitGiveNull() {
        val maxLength = "com.lightningkite.services.data.MaxLength"
        assertNull(SerializableAnnotation(maxLength, mapOf("size" to SerializableAnnotationValue("5"), "average" to SerializableAnnotationValue(-1))).toAnnotationOrNull())
        assertNull(SerializableAnnotation(maxLength, mapOf("average" to SerializableAnnotationValue(-1))).toAnnotationOrNull())
        assertNull(SerializableAnnotation("com.lightningkite.services.data.NaturalSort", mapOf("fields" to SerializableAnnotationValue(arrayOf(1, 2)))).toAnnotationOrNull())
        assertNull(SerializableAnnotation("com.lightningkite.services.data.Index", mapOf("unique" to SerializableAnnotationValue("Sometimes"), "name" to SerializableAnnotationValue(""))).toAnnotationOrNull())
        assertNull(SerializableAnnotation("com.example.Unregistered", mapOf()).toAnnotationOrNull())
    }
}
