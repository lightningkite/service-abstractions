@file:Suppress("PackageDirectoryMismatch", "DEPRECATION")
@file:MustUseReturnValues
package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*

import kotlin.jvm.JvmName

/** Returns a single-element sort ordering by this field from smallest to largest. */
public fun <K, V : Comparable<V>> Optic<K, V>.ascending(): List<SortPart<K>> = listOf(SortPart(this, ascending = true))

/** Returns a single-element sort ordering by this field from largest to smallest. */
public fun <K, V : Comparable<V>> Optic<K, V>.descending(): List<SortPart<K>> = listOf(SortPart(this, ascending = false))

/** Returns a single-element sort ordering by this string field from smallest to largest, ignoring case if [ignoreCase] is `true`. */
@JvmName("stringAscending")
public fun <K> Optic<K, String>.ascending(ignoreCase: Boolean): List<SortPart<K>> = listOf(SortPart(this, ascending = true, ignoreCase = ignoreCase))

/** Returns a single-element sort ordering by this string field from largest to smallest, ignoring case if [ignoreCase] is `true`. */
@JvmName("stringDescending")
public fun <K> Optic<K, String>.descending(ignoreCase: Boolean): List<SortPart<K>> = listOf(SortPart(this, ascending = false, ignoreCase = ignoreCase))

@RequiresOptIn("This will sort by the enum's name, not its ordinal value", RequiresOptIn.Level.WARNING)
public annotation class SortByEnumName

/** Returns a single-element sort ordering by this enum field's name, from smallest to largest. */
@SortByEnumName
@JvmName("enumAscending")
public fun <K, E : Enum<E>> Optic<K, E>.ascending(): List<SortPart<K>> = listOf(SortPart(this, ascending = true))

/** Returns a single-element sort ordering by this enum field's name, from largest to smallest. */
@SortByEnumName
@JvmName("enumDescending")
public fun <K, E : Enum<E>> Optic<K, E>.descending(): List<SortPart<K>> = listOf(SortPart(this, ascending = false))

/** Returns a sort that orders by this sort first and breaks ties with [next], e.g. `User.age.descending() thenBy User.name.ascending()`. */
public infix fun <K> List<SortPart<K>>.then(next: List<SortPart<K>>): List<SortPart<K>> = this + next

/** Returns a sort that orders by each of [parts] in turn, e.g. `sortOf(User.age.descending(), User.name.ascending(), User._id.ascending())`. */
public fun <K> sortOf(vararg parts: List<SortPart<K>>): List<SortPart<K>> = parts.flatMap { it }

public inline fun <reified T> sort(setup: SortBuilder<T>.(Lens<T, T>) -> Unit): List<SortPart<T>> {
    return SortBuilder<T>().apply {
        setup(this, Lens())
    }.build()
}

@Deprecated("Build the sort directly from optics, e.g. `User.age.descending() thenBy User.name.ascending()`.")
public class SortBuilder<K>() {
    private val sortParts: ArrayList<SortPart<K>> = ArrayList()
    public fun add(sort: SortPart<K>) {
        sortParts.add(sort)
    }

    public fun build(): List<SortPart<K>> = sortParts.toList()

    public fun <V : Comparable<V>> Optic<K, V>.sort(ascending: Boolean): Unit = add(SortPart(this, ascending))
    public fun <V : Comparable<V>> Optic<K, V>.ascending(): Unit = sort(true)
    public fun <V : Comparable<V>> Optic<K, V>.descending(): Unit = sort(false)

    @JvmName("stringSort")
    public fun Optic<K, String>.sort(ascending: Boolean, ignoreCase: Boolean): Unit =
        add(SortPart(this, ascending, ignoreCase))

    public fun Optic<K, String>.ascending(ignoreCase: Boolean): Unit = sort(true, ignoreCase)
    public fun Optic<K, String>.descending(ignoreCase: Boolean): Unit = sort(false, ignoreCase)

    @RequiresOptIn("This will sort by the enum's name, not its ordinal value", RequiresOptIn.Level.WARNING)
    public annotation class SortByEnumName

    @SortByEnumName
    @JvmName("enumSort")
    public fun <V : Enum<V>> Optic<K, V>.sort(ascending: Boolean): Unit = add(SortPart(this, ascending))

    @SortByEnumName
    @JvmName("enumAscending")
    public fun <V : Enum<V>> Optic<K, V>.ascending(): Unit = sort(true)

    @SortByEnumName
    @JvmName("enumDescending")
    public fun <V : Enum<V>> Optic<K, V>.descending(): Unit = sort(false)
}
