@file:OptIn(ExperimentalSerializationApi::class)

package com.lightningkite.services.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.MetaSerializable
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialKind
import kotlin.reflect.KClass

/**
 * Data model annotations for validation, admin UI generation, and database indexing.
 *
 * This file contains annotations used to:
 * - Define validation rules ([MaxLength], [IntegerRange], [FloatRange], [ExpectedPattern])
 * - Configure admin UI behavior ([AdminSearchFields], [AdminTableColumns], [AdminHidden], etc.)
 * - Specify database indexes ([Index], [IndexSet], [TextIndex])
 * - Add metadata ([DisplayName], [Description], [Hint])
 * - Define relationships ([References], [MultipleReferences], [Reverse])
 * - Mark the field holding a record's state ([Status])
 *
 * These annotations are processed by:
 * - `database-processor` KSP plugin for code generation
 * - Validation framework in validate.kt
 * - Admin UI generators
 * - Database schema generators
 */

/**
 * Marks that the return value of this function should not be ignored.
 *
 * Used for static analysis tools to warn when important return values are discarded.
 */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
public annotation class CheckReturnValue

/**
 * Meta-annotation that marks an annotation as used to validate the data it is applied to.
 * If an annotation has `@ValidationAnnotation` applied, it states that any data with the annotation applied will
 * be validated. If the data is not a viable type for validation a warning will be printed.
 * */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.ANNOTATION_CLASS)
public annotation class ValidationAnnotation

/**
 * Specifies the default sorting order for query results.
 *
 * Field names can be prefixed with:
 * - `-` for descending order
 * - `~` for case-insensitive sorting (text fields only)
 *
 * ## Example
 * ```kotlin
 * @NaturalSort(["-createdAt", "~name"])  // Sort by createdAt descending, then name ascending (case-insensitive)
 * data class Article(val createdAt: Instant, val name: String)
 * ```
 *
 * @param fields Array of field names with optional prefixes
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class NaturalSort(val fields: Array<String>)

/**
 * Specifies which fields should be searchable via text search in admin interfaces.
 *
 * @param fields Array of field names to include in text search
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class AdminSearchFields(val fields: Array<String>)

/**
 * Specifies which fields should appear as columns in admin list views.
 *
 * @param fields Array of field names to show as columns
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class AdminTableColumns(val fields: Array<String>)

/**
 * Specifies which fields should be used to generate display titles in admin views.
 *
 * Fields will be concatenated to create a human-readable title.
 *
 * @param fields Array of field names to use for the title
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class AdminTitleFields(val fields: Array<String>)

/**
 * Hides this field from admin forms (both create and edit).
 *
 * Use for computed fields, internal IDs, or fields that shouldn't be user-editable.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class AdminHidden()

/**
 * Makes this field read-only in admin forms.
 *
 * The field will be visible but not editable.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class AdminViewOnly()

/**
 * Multiline widget in admin.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Multiline()

/**
 * Set widget in admin using RJSF.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class UiWidget(val type: String)


/**
 * Format, passed onto schema
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class JsonSchemaFormat(val format: String)

/**
 * Minimum and Maximum values using whole numbers
 *
 * Only works when [SerialKind] is any of
 * [PrimitiveKind.BYTE], [PrimitiveKind.SHORT], [PrimitiveKind.INT], [PrimitiveKind.LONG]
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class IntegerRange(val min: Long, val max: Long)

/**
 * Minimum and Maximum values using floating point numbers
 *
 * Only works when [SerialKind] is [PrimitiveKind.FLOAT] or [PrimitiveKind.DOUBLE]
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class FloatRange(val min: Double, val max: Double)

/**
 * [pattern] to use on this property
 *
 * Only works when [SerialKind] is [PrimitiveKind.STRING]
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class ExpectedPattern(val pattern: String)

/**
 * A display name of the item in question.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class DisplayName(val text: String)

/**
 * Hint for what should be placed here
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Hint(val text: String)

/**
 * Which mime types are valid
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class MimeType(vararg val whitelist: String, val blacklist: Array<String> = [], val maxSize: Long = Long.MAX_VALUE)

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class MaxLength(val size: Int, val average: Int = -1)

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@ValidationAnnotation
public annotation class MaxSize(val size: Int, val average: Int = -1)

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Denormalized(val calculationId: String = "")

/**
 * A description of the item in question.
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Description(val text: String)

@Deprecated("Use @Queryable instead, which applies both @Serializable and @GenerateDataClassPaths at the same time", replaceWith = ReplaceWith("Queryable", "com.lightningkite.services.data.Queryable"))
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class GenerateDataClassPaths

@OptIn(ExperimentalSerializationApi::class)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
@MetaSerializable
public annotation class Queryable

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.CLASS)
public annotation class References(
    val references: KClass<*>,
    @Deprecated("Use @Reverse on the same field.")
    val reverseName: String = "",
)

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class MultipleReferences(
    val references: KClass<*>,
    @Deprecated("Use @Reverse on the same field.")
    val reverseName: String = "",
)

/**
 * Names what the records pointing here through this field are called from the other side:
 * `@Reverse("Placements") val location: CareLocation.ID` lists a location's "Placements".
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY)
public annotation class Reverse(val name: String)

/** This field says what state the record is in. UIs show it as a chip beside the record's title and in lists. */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY)
public annotation class Status

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class DoesNotNeedLabel

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.CLASS)
public annotation class Group(val name: String)

/**
 * [text] should be formatted as "_ in stock"
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Sentence(val text: String)

/**
 * An integer indicating how important this is.
 * Corresponds to header sizes.
 * 1-6 represent H1-H6
 * 7 represents text
 * 8 represents subtext
 */
@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Importance(val size: Int)

public enum class IndexUniqueness(public val isUnique: Boolean) {
    NotUnique(false),
    Unique(true),
    UniqueNullSparse(true)
}

@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
public annotation class Index(val unique: IndexUniqueness = IndexUniqueness.NotUnique, val name: String = "")


@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
@Repeatable
public annotation class IndexSet(
    val fields: Array<String>,
    val unique: IndexUniqueness = IndexUniqueness.NotUnique,
    val name: String = "",
)


@SerialInfo
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class TextIndex(val fields: Array<String>)


@RequiresOptIn(level = RequiresOptIn.Level.WARNING)
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.ANNOTATION_CLASS,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.FIELD,
    AnnotationTarget.LOCAL_VARIABLE,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.PROPERTY_SETTER,
    AnnotationTarget.TYPEALIAS
)
public annotation class ExperimentalLightningServer(val explanation: String)

/**
 * When a function or constructor is marked as [Unsafe] it means that it bypasses some invariant,
 * and it is the user or caller's responsibility to ensure the invariant is upheld.
 * Failure to uphold the invariant can and will result in undefined behavior.
 *
 * This annotation is meant to mimic `unsafe` block behavior in Rust.
 *
 * ## Opt-In
 *
 * Using [Unsafe] functions requires opt-in to make sure the caller is aware of the requirements.
 * When opting in to an [Unsafe] function it is best practice to leave a comment explaining how the invariant is upheld.
 *
 * ## Usage
 *
 * Code applying this annotation should explain exactly what invariant is that it breaks, and
 * what the caller must do to ensure the invariant is upheld in the docstring.
 * */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR)
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_SETTER,
)
public annotation class Unsafe(val invariant: String)