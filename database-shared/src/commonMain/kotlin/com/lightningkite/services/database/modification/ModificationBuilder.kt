@file:Suppress("PackageDirectoryMismatch", "DEPRECATION")
@file:MustUseReturnValues
package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import kotlin.jvm.JvmName

public infix fun <K, T> Optic<K, T>.assign(value: T): Modification<K> =
    mapModification(Modification.Assign(value))

public infix fun <K, T : Comparable<T>> Optic<K, T>.coerceAtMost(value: T): Modification<K> =
    mapModification(Modification.CoerceAtMost(value))

public infix fun <K, T : Comparable<T>> Optic<K, T>.coerceAtLeast(value: T): Modification<K> =
    mapModification(Modification.CoerceAtLeast(value))

public infix fun <K, T : Number> Optic<K, T>.incrementBy(by: T): Modification<K> =
    mapModification(Modification.Increment(by))

public operator fun <K, T : Number> Optic<K, T>.plus(by: T): Modification<K> =
    mapModification(Modification.Increment(by))

public infix fun <K, T : Number> Optic<K, T>.multiply(by: T): Modification<K> =
    mapModification(Modification.Multiply(by))

public infix fun <K, T> Optic<K, List<T>>.add(items: List<T>): Modification<K> =
    mapModification(Modification.ListAppend(items))

public infix fun <K, T> Optic<K, Set<T>>.add(items: Set<T>): Modification<K> =
    mapModification(Modification.SetAppend(items))

@JvmName("addList")
public infix fun <K, T> Optic<K, List<T>>.add(item: T): Modification<K> =
    mapModification(Modification.ListAppend(listOf(item)))

@JvmName("addSet")
public infix fun <K, T> Optic<K, Set<T>>.add(item: T): Modification<K> =
    mapModification(Modification.SetAppend(setOf(item)))

public infix fun <K, T> Optic<K, List<T>>.remove(items: List<T>): Modification<K> =
    mapModification(Modification.ListRemoveInstances(items))

public infix fun <K, T> Optic<K, Set<T>>.remove(items: Set<T>): Modification<K> =
    mapModification(Modification.SetRemoveInstances(items))

@JvmName("removeList")
public infix fun <K, T> Optic<K, List<T>>.remove(item: T): Modification<K> =
    mapModification(Modification.ListRemoveInstances(listOf(item)))

@JvmName("removeSet")
public infix fun <K, T> Optic<K, Set<T>>.remove(item: T): Modification<K> =
    mapModification(Modification.SetRemoveInstances(setOf(item)))

public infix fun <K, T> Optic<K, List<T>>.addAll(items: List<T>): Modification<K> =
    mapModification(Modification.ListAppend(items))

public infix fun <K, T> Optic<K, Set<T>>.addAll(items: Set<T>): Modification<K> =
    mapModification(Modification.SetAppend(items))

@JvmName("removeAllList")
public inline infix fun <K, reified T> Optic<K, List<T>>.removeAll(condition: (Lens<T, T>) -> Condition<T>): Modification<K> =
    mapModification(Modification.ListRemove(condition(IdentityLens(serializerOrContextual<T>()))))

@JvmName("removeAllSet")
public inline infix fun <K, reified T> Optic<K, Set<T>>.removeAll(condition: (Lens<T, T>) -> Condition<T>): Modification<K> =
    mapModification(Modification.SetRemove(condition(IdentityLens(serializerOrContextual<T>()))))

public infix fun <K, T> Optic<K, List<T>>.removeAll(items: List<T>): Modification<K> =
    mapModification(Modification.ListRemoveInstances(items))

public infix fun <K, T> Optic<K, Set<T>>.removeAll(items: Set<T>): Modification<K> =
    mapModification(Modification.SetRemoveInstances(items))

@JvmName("forEachList")
public infix fun <K, T> Optic<K, List<T>>.forEach(modification: Modification<T>): Modification<K> =
    mapModification(Modification.ListPerElement(Condition.Always, modification))

@JvmName("forEachSet")
public infix fun <K, T> Optic<K, Set<T>>.forEach(modification: Modification<T>): Modification<K> =
    mapModification(Modification.SetPerElement(Condition.Always, modification))

@JvmName("forEachIfList")
public fun <K, T> Optic<K, List<T>>.forEachIf(
    condition: Condition<T>,
    modification: Modification<T>,
): Modification<K> =
    mapModification(Modification.ListPerElement(condition, modification))

@JvmName("forEachIfSet")
public fun <K, T> Optic<K, Set<T>>.forEachIf(
    condition: Condition<T>,
    modification: Modification<T>,
): Modification<K> =
    mapModification(Modification.SetPerElement(condition, modification))

public infix fun <T> Modification<T>.then(next: Modification<T>): Modification<T> {
    val thisIsChain = this is Modification.Chain<T>
    val nextIsChain = next is Modification.Chain<T>
    return when {
        thisIsChain && nextIsChain -> Modification.Chain(this.modifications + next.modifications)
        thisIsChain -> Modification.Chain(this.modifications + next)
        nextIsChain -> Modification.Chain(listOf(this) + next.modifications)
        else -> Modification.Chain(this, next)
    }
}

@Deprecated("Build the modification directly from an optic, e.g. `User.path.age assign 25`; combine with Modification(...).")
public inline fun <reified T> Modification(setup: ModificationBuilder<T>.(Lens<T, T>) -> Unit): Modification<T> {
    return ModificationBuilder<T>().apply {
        setup(this, Lens())
    }.build()
}

@Deprecated("Build the modification directly from an optic, e.g. `User.path.age assign 25`; combine with Modification(...).")
public inline fun <T> Modification(
    path: Optic<T, T>,
    setup: ModificationBuilder<T>.(Optic<T, T>) -> Unit,
): Modification<T> {
    return ModificationBuilder<T>().apply {
        setup(this, path)
    }.build()
}

@Deprecated("Use Modification.Chain(this, other)")
public inline fun <reified T> Modification<T>.and(setup: ModificationBuilder<T>.(Lens<T, T>) -> Unit): Modification<T> {
    return ModificationBuilder<T>().apply {
        this.modifications.add(this@and)
        setup(this, Lens())
    }.build()
}

@Deprecated("Build modifications directly from optics, e.g. `User.path.age assign 25`.")
public class ModificationBuilder<K> {
    public val modifications: ArrayList<Modification<K>> = ArrayList()
    public fun add(modification: Modification<K>) {
        modifications.add(modification)
    }
    public fun build(): Modification<K> {
        return if (modifications.size == 1) modifications[0]
        else Modification.Chain(modifications)
    }

    public infix fun <T> Optic<K, T>.assign(value: T) {
        modifications.add(mapModification(Modification.Assign(value)))
    }

    public infix fun <T : Comparable<T>> Optic<K, T>.coerceAtMost(value: T) {
        modifications.add(mapModification(Modification.CoerceAtMost(value)))
    }

    public infix fun <T : Comparable<T>> Optic<K, T>.coerceAtLeast(value: T) {
        modifications.add(mapModification(Modification.CoerceAtLeast(value)))
    }

    public infix operator fun <T : Number> Optic<K, T>.plusAssign(by: T) {
        modifications.add(mapModification(Modification.Increment(by)))
    }

    public infix operator fun <T : Number> Optic<K, T>.timesAssign(by: T) {
        modifications.add(mapModification(Modification.Multiply(by)))
    }

    public infix operator fun <T> Optic<K, List<T>>.plusAssign(items: List<T>) {
        modifications.add(mapModification(Modification.ListAppend(items)))
    }

    public infix operator fun <T> Optic<K, Set<T>>.plusAssign(items: Set<T>) {
        modifications.add(mapModification(Modification.SetAppend(items)))
    }

    @JvmName("plusAssignList")
    public infix operator fun <T> Optic<K, List<T>>.plusAssign(item: T) {
        modifications.add(mapModification(Modification.ListAppend(listOf(item))))
    }

    @JvmName("plusAssignSet")
    public infix operator fun <T> Optic<K, Set<T>>.plusAssign(item: T) {
        modifications.add(mapModification(Modification.SetAppend(setOf(item))))
    }

    public infix operator fun <T> Optic<K, List<T>>.minusAssign(items: List<T>) {
        modifications.add(mapModification(Modification.ListRemoveInstances(items)))
    }

    public infix operator fun <T> Optic<K, Set<T>>.minusAssign(items: Set<T>) {
        modifications.add(mapModification(Modification.SetRemoveInstances(items)))
    }

    @JvmName("minusAssignList")
    public infix operator fun <T> Optic<K, List<T>>.minusAssign(item: T) {
        modifications.add(mapModification(Modification.ListRemoveInstances(listOf(item))))
    }

    @JvmName("minusAssignSet")
    public infix operator fun <T> Optic<K, Set<T>>.minusAssign(item: T) {
        modifications.add(mapModification(Modification.SetRemoveInstances(setOf(item))))
    }

    public infix fun <T> Optic<K, List<T>>.addAll(items: List<T>) {
        modifications.add(mapModification(Modification.ListAppend(items)))
    }

    public infix fun <T> Optic<K, Set<T>>.addAll(items: Set<T>) {
        modifications.add(mapModification(Modification.SetAppend(items)))
    }

    @JvmName("removeAllList")
    public inline infix fun <reified T> Optic<K, List<T>>.removeAll(condition: (Lens<T, T>) -> Condition<T>) {
        modifications.add(mapModification(Modification.ListRemove(Condition(condition))))
    }

    @JvmName("removeAllSet")
    public inline infix fun <reified T> Optic<K, Set<T>>.removeAll(condition: (Lens<T, T>) -> Condition<T>) {
        modifications.add(mapModification(Modification.SetRemove(Condition(condition))))
    }

    public infix fun <T> Optic<K, List<T>>.removeAll(items: List<T>) {
        modifications.add(mapModification(Modification.ListRemoveInstances(items)))
    }

    public infix fun <T> Optic<K, Set<T>>.removeAll(items: Set<T>) {
        modifications.add(mapModification(Modification.SetRemoveInstances(items)))
    }

    @JvmName("forEachList")
    public inline infix fun <reified T> Optic<K, List<T>>.forEach(modification: ModificationBuilder<T>.(Lens<T, T>) -> Unit) {
        val builder = ModificationBuilder<T>()
        modification(builder, Lens())
        modifications.add(
            mapModification(
                Modification.ListPerElement(
                    condition = Condition.Always,
                    modification = builder.build()
                )
            )
        )
    }

    @JvmName("forEachSet")
    public inline infix fun <reified T> Optic<K, Set<T>>.forEach(modification: ModificationBuilder<T>.(Lens<T, T>) -> Unit) {
        val builder = ModificationBuilder<T>()
        modification(builder, Lens())
        modifications.add(
            mapModification(
                Modification.SetPerElement(
                    condition = Condition.Always,
                    modification = builder.build()
                )
            )
        )
    }

    @JvmName("forEachIfList")
    public inline fun <reified T> Optic<K, List<T>>.forEachIf(
        condition: (Lens<T, T>) -> Condition<T>,
        modification: ModificationBuilder<T>.(Lens<T, T>) -> Unit,
    ) {
        val builder = ModificationBuilder<T>()
        modification(builder, Lens())
        modifications.add(
            mapModification(
                Modification.ListPerElement(
                    condition = Condition(condition),
                    modification = builder.build()
                )
            )
        )
    }

    @JvmName("forEachIfSet")
    public inline fun <reified T> Optic<K, Set<T>>.forEachIf(
        condition: (Lens<T, T>) -> Condition<T>,
        modification: ModificationBuilder<T>.(Lens<T, T>) -> Unit,
    ) {
        val builder = ModificationBuilder<T>()
        modification(builder, Lens())
        modifications.add(
            mapModification(
                Modification.SetPerElement(
                    condition = Condition(condition),
                    modification = builder.build()
                )
            )
        )
    }
}

public fun <T, V> OpticWithValue<T, V>.modify(): Modification<T> =
    path.mapModification(Modification.Assign(value))

public inline fun <reified T> Partial<T>.toModification(): Modification<T> = toModification(serializer())
public fun <T> Partial<T>.toModification(serializer: KSerializer<T>): Modification<T> {
    val out = ArrayList<Modification<T>>()
    perPath(IdentityLens(serializer)) { out += it.modify() }
    return Modification.Chain(out)
}
