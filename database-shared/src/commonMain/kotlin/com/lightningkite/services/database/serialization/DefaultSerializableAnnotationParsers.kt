@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import com.lightningkite.services.data.AdminHidden
import com.lightningkite.services.data.AdminSearchFields
import com.lightningkite.services.data.AdminTableColumns
import com.lightningkite.services.data.AdminTitleFields
import com.lightningkite.services.data.AdminViewOnly
import com.lightningkite.services.data.Denormalized
import com.lightningkite.services.data.Description
import com.lightningkite.services.data.DisplayName
import com.lightningkite.services.data.DoesNotNeedLabel
import com.lightningkite.services.data.ExpectedPattern
import com.lightningkite.services.data.FloatRange
import com.lightningkite.services.data.Group
import com.lightningkite.services.data.Hint
import com.lightningkite.services.data.Importance
import com.lightningkite.services.data.Index
import com.lightningkite.services.data.IndexSet
import com.lightningkite.services.data.IndexUniqueness
import com.lightningkite.services.data.IntegerRange
import com.lightningkite.services.data.JsonSchemaFormat
import com.lightningkite.services.data.MaxLength
import com.lightningkite.services.data.MaxSize
import com.lightningkite.services.data.MimeType
import com.lightningkite.services.data.Multiline
import com.lightningkite.services.data.MultipleReferences
import com.lightningkite.services.data.NaturalSort
import com.lightningkite.services.data.References
import com.lightningkite.services.data.Reverse
import com.lightningkite.services.data.Sentence
import com.lightningkite.services.data.Status
import com.lightningkite.services.data.TextIndex
import com.lightningkite.services.data.UiWidget

/**
 * Registers [SerializableAnnotation.parser] entries for the built-in `@SerialInfo` annotations
 * shipped with `data-shared` and `database-shared`.
 *
 * Previously these registrations were emitted into a `prepareModels<Module>.kt` file by the KSP
 * `database-processor`. That generation step was removed in commit 4be314e9 ("Field generation and
 * serializable properties without prepareModels"), leaving non-JVM targets with no parsers — JVM
 * still works because [SerializableAnnotation.parseOrNull] falls back to reflection.
 *
 * Touched (via a private property) from [SerializableAnnotation]'s companion to ensure registration
 * happens before the first lookup.
 */
@Suppress("DEPRECATION") // reverseName is still parsed for models that haven't moved to @Reverse
internal object DefaultSerializableAnnotationParsers {
    init {
        SerializableAnnotation.parser<NaturalSort>(
            "com.lightningkite.services.data.NaturalSort",
            { mapOf("fields" to SerializableAnnotationValue(it.fields)) },
            { NaturalSort(it.strings("fields") ?: return@parser null) },
        )
        SerializableAnnotation.parser<AdminSearchFields>(
            "com.lightningkite.services.data.AdminSearchFields",
            { mapOf("fields" to SerializableAnnotationValue(it.fields)) },
            { AdminSearchFields(it.strings("fields") ?: return@parser null) },
        )
        SerializableAnnotation.parser<AdminTableColumns>(
            "com.lightningkite.services.data.AdminTableColumns",
            { mapOf("fields" to SerializableAnnotationValue(it.fields)) },
            { AdminTableColumns(it.strings("fields") ?: return@parser null) },
        )
        SerializableAnnotation.parser<AdminTitleFields>(
            "com.lightningkite.services.data.AdminTitleFields",
            { mapOf("fields" to SerializableAnnotationValue(it.fields)) },
            { AdminTitleFields(it.strings("fields") ?: return@parser null) },
        )
        SerializableAnnotation.parser<AdminHidden>(
            "com.lightningkite.services.data.AdminHidden",
            { mapOf() },
            { AdminHidden() },
        )
        SerializableAnnotation.parser<AdminViewOnly>(
            "com.lightningkite.services.data.AdminViewOnly",
            { mapOf() },
            { AdminViewOnly() },
        )
        SerializableAnnotation.parser<Multiline>(
            "com.lightningkite.services.data.Multiline",
            { mapOf() },
            { Multiline() },
        )
        SerializableAnnotation.parser<UiWidget>(
            "com.lightningkite.services.data.UiWidget",
            { mapOf("type" to SerializableAnnotationValue(it.type)) },
            { UiWidget(it.string("type") ?: return@parser null) },
        )
        SerializableAnnotation.parser<JsonSchemaFormat>(
            "com.lightningkite.services.data.JsonSchemaFormat",
            { mapOf("format" to SerializableAnnotationValue(it.format)) },
            { JsonSchemaFormat(it.string("format") ?: return@parser null) },
        )
        SerializableAnnotation.parser<IntegerRange>(
            "com.lightningkite.services.data.IntegerRange",
            { mapOf("min" to SerializableAnnotationValue(it.min), "max" to SerializableAnnotationValue(it.max)) },
            { IntegerRange(it.long("min") ?: return@parser null, it.long("max") ?: return@parser null) },
        )
        SerializableAnnotation.parser<FloatRange>(
            "com.lightningkite.services.data.FloatRange",
            { mapOf("min" to SerializableAnnotationValue(it.min), "max" to SerializableAnnotationValue(it.max)) },
            { FloatRange(it.double("min") ?: return@parser null, it.double("max") ?: return@parser null) },
        )
        SerializableAnnotation.parser<ExpectedPattern>(
            "com.lightningkite.services.data.ExpectedPattern",
            { mapOf("pattern" to SerializableAnnotationValue(it.pattern)) },
            { ExpectedPattern(it.string("pattern") ?: return@parser null) },
        )
        SerializableAnnotation.parser<DisplayName>(
            "com.lightningkite.services.data.DisplayName",
            { mapOf("text" to SerializableAnnotationValue(it.text)) },
            { DisplayName(it.string("text") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Hint>(
            "com.lightningkite.services.data.Hint",
            { mapOf("text" to SerializableAnnotationValue(it.text)) },
            { Hint(it.string("text") ?: return@parser null) },
        )
        SerializableAnnotation.parser<MimeType>(
            "com.lightningkite.services.data.MimeType",
            { mapOf("whitelist" to SerializableAnnotationValue(it.whitelist), "blacklist" to SerializableAnnotationValue(it.blacklist), "maxSize" to SerializableAnnotationValue(it.maxSize)) },
            {
                MimeType(
                    *(it.strings("whitelist") ?: return@parser null),
                    blacklist = it.strings("blacklist") ?: return@parser null,
                    maxSize = it.long("maxSize") ?: return@parser null,
                )
            },
        )
        SerializableAnnotation.parser<MaxLength>(
            "com.lightningkite.services.data.MaxLength",
            { mapOf("size" to SerializableAnnotationValue(it.size), "average" to SerializableAnnotationValue(it.average)) },
            { MaxLength(it.int("size") ?: return@parser null, it.int("average") ?: return@parser null) },
        )
        SerializableAnnotation.parser<MaxSize>(
            "com.lightningkite.services.data.MaxSize",
            { mapOf("size" to SerializableAnnotationValue(it.size), "average" to SerializableAnnotationValue(it.average)) },
            { MaxSize(it.int("size") ?: return@parser null, it.int("average") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Denormalized>(
            "com.lightningkite.services.data.Denormalized",
            { mapOf("calculationId" to SerializableAnnotationValue(it.calculationId)) },
            { Denormalized(it.string("calculationId") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Description>(
            "com.lightningkite.services.data.Description",
            { mapOf("text" to SerializableAnnotationValue(it.text)) },
            { Description(it.string("text") ?: return@parser null) },
        )
        // A reference is stored as the referenced type's serial name, which can't be turned back into its KClass here.
        SerializableAnnotation.parser<References>(
            "com.lightningkite.services.data.References",
            { mapOf("references" to SerializableAnnotationValue(it.references), "reverseName" to SerializableAnnotationValue(it.reverseName)) },
            { null },
        )
        SerializableAnnotation.parser<MultipleReferences>(
            "com.lightningkite.services.data.MultipleReferences",
            { mapOf("references" to SerializableAnnotationValue(it.references), "reverseName" to SerializableAnnotationValue(it.reverseName)) },
            { null },
        )
        SerializableAnnotation.parser<Reverse>(
            "com.lightningkite.services.data.Reverse",
            { mapOf("name" to SerializableAnnotationValue(it.name)) },
            { Reverse(it.string("name") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Status>(
            "com.lightningkite.services.data.Status",
            { mapOf() },
            { Status() },
        )
        SerializableAnnotation.parser<DoesNotNeedLabel>(
            "com.lightningkite.services.data.DoesNotNeedLabel",
            { mapOf() },
            { DoesNotNeedLabel() },
        )
        SerializableAnnotation.parser<Group>(
            "com.lightningkite.services.data.Group",
            { mapOf("name" to SerializableAnnotationValue(it.name)) },
            { Group(it.string("name") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Sentence>(
            "com.lightningkite.services.data.Sentence",
            { mapOf("text" to SerializableAnnotationValue(it.text)) },
            { Sentence(it.string("text") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Importance>(
            "com.lightningkite.services.data.Importance",
            { mapOf("size" to SerializableAnnotationValue(it.size)) },
            { Importance(it.int("size") ?: return@parser null) },
        )
        SerializableAnnotation.parser<Index>(
            "com.lightningkite.services.data.Index",
            { mapOf("unique" to SerializableAnnotationValue(it.unique), "name" to SerializableAnnotationValue(it.name)) },
            { Index(it.uniqueness("unique") ?: return@parser null, it.string("name") ?: return@parser null) },
        )
        SerializableAnnotation.parser<IndexSet>(
            "com.lightningkite.services.data.IndexSet",
            { mapOf("fields" to SerializableAnnotationValue(it.fields), "unique" to SerializableAnnotationValue(it.unique), "name" to SerializableAnnotationValue(it.name)) },
            { IndexSet(it.strings("fields") ?: return@parser null, it.uniqueness("unique") ?: return@parser null, it.string("name") ?: return@parser null) },
        )
        SerializableAnnotation.parser<TextIndex>(
            "com.lightningkite.services.data.TextIndex",
            { mapOf("fields" to SerializableAnnotationValue(it.fields)) },
            { TextIndex(it.strings("fields") ?: return@parser null) },
        )
    }

    private fun Map<String, SerializableAnnotationValue>.string(name: String) = (this[name] as? SerializableAnnotationValue.StringValue)?.value
    private fun Map<String, SerializableAnnotationValue>.int(name: String) = (this[name] as? SerializableAnnotationValue.IntValue)?.value
    private fun Map<String, SerializableAnnotationValue>.long(name: String) = (this[name] as? SerializableAnnotationValue.LongValue)?.value
    private fun Map<String, SerializableAnnotationValue>.double(name: String) = (this[name] as? SerializableAnnotationValue.DoubleValue)?.value
    private fun Map<String, SerializableAnnotationValue>.strings(name: String): Array<String>? {
        val array = this[name] as? SerializableAnnotationValue.ArrayValue ?: return null
        return array.value.map { (it as? SerializableAnnotationValue.StringValue)?.value ?: return null }.toTypedArray()
    }
    private fun Map<String, SerializableAnnotationValue>.uniqueness(name: String) =
        string(name)?.let { stored -> IndexUniqueness.entries.find { it.name == stored } }
}
