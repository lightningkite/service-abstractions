@file:Suppress("PackageDirectoryMismatch")

package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*


import com.lightningkite.services.data.Description
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind

/**
 * One field of a sort order.
 *
 * A sort must produce the same sequence no matter which [Database] answers it.  That takes two
 * rules that backends do not agree on by default, so both are contracts rather than preferences.
 * The in-memory [comparator] below is the reference implementation of both.
 *
 * ## Null ordering
 *
 * **A null value sorts as less than every non-null value.**  Ascending therefore puts nulls first,
 * descending puts them last.
 *
 * This is MongoDB's native ordering and Kotlin's `compareBy` ordering; SQL backends default to the
 * opposite for ascending and have to ask for it explicitly.
 *
 * ## String ordering
 *
 * **Strings compare by code point, not by locale collation.**  So `"Ab" < "aa"`, because uppercase
 * letters precede lowercase ones - Kotlin's `String.compareTo`.  [ignoreCase] is the only way to
 * ask for case-insensitive ordering, and it is a property of the sort, not of the backend.
 *
 * Postgres collates text by locale by default, which interleaves cases; its drivers force binary
 * comparison to comply.
 *
 * ## Why these are contracts
 *
 * Callers that page through results by remembering the last row they saw (see the client's
 * `Sort.after`) derive a boundary condition from the ordering.  A backend that disagrees does not
 * merely reorder the results - it skips and duplicates rows across page boundaries.
 */
@Serializable(SortPartSerializer::class)
@Description("The name of the property to sort by.  Prepend a '-' if you wish to sort descending.  Prepend '~' if you wish to ignore case.")
public data class SortPart<T>(
    val field: AnyOptic<T>,
    val ascending: Boolean = true,
    val ignoreCase: Boolean = false,
) {
    override fun toString(): String = buildString {
        if (!ascending) append('-')
        if (ignoreCase) append('~')
        append(field.toString())
    }
}

/** Creates a [Comparator] comparing by each [SortPart] in this list in descending priority. Returns `null` if the list is empty. */
public fun <T> List<SortPart<T>>.comparatorOrNull(): Comparator<T>? {
    if (this.isEmpty()) return null
    return Comparator { a, b ->
        for (part in this) {
            if (part.ignoreCase && part.field.coerceToOptic().serializer.descriptor.kind == PrimitiveKind.STRING) {
                val aString = part.field.get(a) as String
                val bString = part.field.get(b) as String
                val result = aString.compareTo(bString, ignoreCase = true)
                if (result != 0) return@Comparator if (part.ascending) result else -result
            } else {
                val result = compareValues(part.field.get(a) as? Comparable<*>, part.field.get(b) as? Comparable<*>)
                if (result != 0) return@Comparator if (part.ascending) result else -result
            }
        }
        return@Comparator 0
    }
}

/**
 * Creates a [Comparator] comparing by each [SortPart] in this list in descending priority.
 *
 * This variant throws if the list is empty. To create a comparator without throwing
 * see [comparatorOrNull].
 *
 * @throws IllegalArgumentException if the list is empty
 * */
public fun <T> List<SortPart<T>>.comparator(): Comparator<T> =
    comparatorOrNull() ?: throw IllegalArgumentException("An empty sort list cannot create a comparator because it has nothing to compare by.")

@Deprecated("Use function syntax instead", ReplaceWith("comparatorOrNull()", "com.lightningkite.services.database.comparatorOrNull"))
public val <T> List<SortPart<T>>.comparator: Comparator<T>?
    get() = comparatorOrNull()