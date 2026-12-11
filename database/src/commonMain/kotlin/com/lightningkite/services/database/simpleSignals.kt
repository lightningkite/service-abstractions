package com.lightningkite.services.database

import com.lightningkite.services.database.optics.*

import kotlinx.coroutines.flow.toList
import kotlin.collections.map

/**
 * Runs after an item is created.
 */
public fun <Model : Any> Table<Model>.postCreate(
    onCreate: suspend (Model) -> Unit,
): Table<Model> = object : Table<Model> by this@postCreate {
    override val wraps = this@postCreate
    override suspend fun insert(models: Iterable<Model>): List<Model> {
        val result = wraps.insert(models)
        result.forEach { onCreate(it) }
        return result
    }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> = wraps.upsertOne(condition, modification, model).also {
        if (it.old == null) onCreate(it.new!!)
    }
}

/**
 * Runs after an item is deleted.
 */
public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.postDelete(
    onDelete: suspend (Model) -> Unit,
): Table<Model> = object : Table<Model> by this@postDelete {
    override val wraps = this@postDelete
    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int {
        return wraps.deleteMany(condition).also { it.forEach { onDelete(it) } }.size
    }

    override suspend fun deleteOneIgnoringOld(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Boolean {
        return wraps.deleteOne(condition, orderBy)?.also { onDelete(it) } != null
    }

    override suspend fun deleteMany(condition: Condition<Model>): List<Model> {
        return wraps.deleteMany(condition).also { it.forEach { onDelete(it) } }
    }

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? {
        return wraps.deleteOne(condition, orderBy)?.also { onDelete(it) }
    }
}

/**
 * Runs after an existing item is changed.
 */
public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.postChange(
    changed: suspend (Model, Model) -> Unit,
): Table<Model> = object : Table<Model> by this@postChange {
    override val wraps = this@postChange

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> =
        wraps.replaceOne(condition, model, orderBy)
            .also { if (it.old != null && it.new != null) changed(it.old!!, it.new!!) }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> =
        wraps.upsertOne(condition, modification, model)
            .also { if (it.old != null && it.new != null) changed(it.old!!, it.new!!) }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> =
        wraps.updateOne(condition, modification, orderBy)
            .also { if (it.old != null && it.new != null) changed(it.old!!, it.new!!) }

    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> = wraps.updateMany(condition, modification).also { changes ->
        changes.changes.forEach {
            if (it.old != null && it.new != null)
                changed(it.old!!, it.new!!)
        }
    }

    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean = replaceOne(
        condition,
        model,
        orderBy
    ).new != null

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean = upsertOne(condition, modification, model).old != null

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean = updateOne(condition, modification, orderBy).new != null

    override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
        updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

    override suspend fun updateManyIgnoringResult(condition: Condition<Model>, modification: Modification<Model>): Int =
        updateMany(condition, modification).changes.size
}

/**
 * Runs after any value is added or modified in the database.
 */
public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.postNewValue(
    changed: suspend (Model) -> Unit,
): Table<Model> = object : Table<Model> by this@postNewValue {
    override val wraps = this@postNewValue

    override suspend fun insert(models: Iterable<Model>): List<Model> {
        return wraps.insert(models).onEach { changed(it) }
    }

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> =
        wraps.replaceOne(condition, model, orderBy).also { if (it.old != null && it.new != null) changed(it.new!!) }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> =
        wraps.upsertOne(condition, modification, model).also { it.new?.let { changed(it) } }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> =
        wraps.updateOne(condition, modification, orderBy)
            .also { if (it.old != null && it.new != null) changed(it.new!!) }

    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> = wraps.updateMany(condition, modification).also { changes ->
        changes.changes.forEach {
            if (it.old != null && it.new != null)
                changed(it.new!!)
        }
    }

    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean = replaceOne(
        condition,
        model,
        orderBy
    ).new != null

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean = upsertOne(condition, modification, model).old != null

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean = updateOne(condition, modification, orderBy).new != null

    override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
        updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

    override suspend fun updateManyIgnoringResult(condition: Condition<Model>, modification: Modification<Model>): Int =
        updateMany(condition, modification).changes.size
}

public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.postRawChanges(
    changed: suspend (List<EntryChange<Model>>) -> Unit,
): Table<Model> = object : Table<Model> by this@postRawChanges {
    override val wraps = this@postRawChanges

    override suspend fun insert(models: Iterable<Model>): List<Model> = wraps.insert(models)
        .also { changed(it.map { EntryChange(null, it) }) }

    override suspend fun deleteMany(condition: Condition<Model>): List<Model> = wraps.deleteMany(condition)
        .also { changed(it.map { EntryChange(it, null) }) }

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? =
        wraps.deleteOne(condition, orderBy)
            .also { changed(listOf(EntryChange(it, null))) }

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.replaceOne(condition, model, orderBy)
        .also { changed(listOf(it)) }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.updateOne(condition, modification, orderBy)
        .also { changed(listOf(it)) }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> = wraps.upsertOne(condition, modification, model)
        .also { changed(listOf(it)) }

    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> = wraps.updateMany(condition, modification)
        .also { changed(it.changes) }


    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean = replaceOne(condition, model, orderBy).new != null

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean = upsertOne(condition, modification, model).old != null

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean = updateOne(condition, modification, orderBy).new != null

    override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
        updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

    override suspend fun updateManyIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): Int = updateMany(condition, modification).changes.size

    override suspend fun deleteOneIgnoringOld(
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean = deleteOne(condition, orderBy) != null

    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int = deleteMany(condition).size

}

public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.withChangeListeners(
    changeListeners: List<suspend (CollectionChanges<Model>) -> Unit>,
): Table<Model> = object : Table<Model> by this@withChangeListeners {
    override val wraps = this@withChangeListeners

    suspend fun changed(changes: List<EntryChange<Model>>) {
        val changeSet = CollectionChanges(changes)
        changeListeners.forEach { it.invoke(changeSet) }
    }

    override suspend fun insert(models: Iterable<Model>): List<Model> = wraps.insert(models)
        .also { changed(it.map { EntryChange(null, it) }) }

    override suspend fun deleteMany(condition: Condition<Model>): List<Model> = wraps.deleteMany(condition)
        .also { changed(it.map { EntryChange(it, null) }) }

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? =
        wraps.deleteOne(condition, orderBy)
            .also { changed(listOf(EntryChange(it, null))) }

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.replaceOne(condition, model, orderBy)
        .also { changed(listOf(it)) }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.updateOne(condition, modification, orderBy)
        .also { changed(listOf(it)) }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> = wraps.upsertOne(condition, modification, model)
        .also { changed(listOf(it)) }

    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> = wraps.updateMany(condition, modification)
        .also { changed(it.changes) }


    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean =
        if (changeListeners.isEmpty()) wraps.replaceOneIgnoringResult(condition, model, orderBy) else replaceOne(
            condition,
            model,
            orderBy
        ).new != null

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean =
        if (changeListeners.isEmpty()) wraps.upsertOneIgnoringResult(condition, modification, model) else upsertOne(
            condition,
            modification,
            model
        ).old != null

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean =
        if (changeListeners.isEmpty()) wraps.updateOneIgnoringResult(condition, modification, orderBy) else updateOne(
            condition,
            modification,
            orderBy
        ).new != null

    override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
        if (changeListeners.isEmpty()) wraps.updateEachIgnoringResult(updates)
        else updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

    override suspend fun updateManyIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): Int = if (changeListeners.isEmpty()) wraps.updateManyIgnoringResult(
        condition,
        modification
    ) else updateMany(condition, modification).changes.size

    override suspend fun deleteOneIgnoringOld(
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean = if (changeListeners.isEmpty()) wraps.deleteOneIgnoringOld(condition, orderBy) else deleteOne(
        condition,
        orderBy
    ) != null

    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int =
        if (changeListeners.isEmpty()) wraps.deleteManyIgnoringOld(condition) else deleteMany(condition).size

}

public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.withChangeListener(
    changeListener: suspend (CollectionChanges<Model>) -> Unit,
): Table<Model> = object : Table<Model> by this@withChangeListener {
    override val wraps = this@withChangeListener

    override suspend fun insert(models: Iterable<Model>): List<Model> = wraps.insert(models)
        .also {
            changeListener(CollectionChanges<Model>(it.map { EntryChange(null, it) }))
        }

    override suspend fun deleteMany(condition: Condition<Model>): List<Model> = wraps.deleteMany(condition)
        .also {
            changeListener(CollectionChanges<Model>(it.map { EntryChange(it, null) }))
        }

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? =
        wraps.deleteOne(condition, orderBy)
            .also {
                changeListener(CollectionChanges<Model>(listOf<EntryChange<Model>>(EntryChange(it, null))))
            }

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.replaceOne(condition, model, orderBy)
        .also {
            changeListener(CollectionChanges<Model>(listOf<EntryChange<Model>>(it)))
        }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = wraps.updateOne(condition, modification, orderBy)
        .also {
            changeListener(CollectionChanges<Model>(listOf<EntryChange<Model>>(it)))
        }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> = wraps.upsertOne(condition, modification, model)
        .also {
            changeListener(CollectionChanges<Model>(listOf<EntryChange<Model>>(it)))
        }

    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> = wraps.updateMany(condition, modification)
        .also {
            changeListener(CollectionChanges<Model>(it.changes))
        }


    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean =
        replaceOne(
            condition,
            model,
            orderBy
        ).new != null

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean =
        upsertOne(
            condition,
            modification,
            model
        ).old != null

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean =
        updateOne(
            condition,
            modification,
            orderBy
        ).new != null

    override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
        updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

    override suspend fun updateManyIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): Int = updateMany(condition, modification).changes.size

    override suspend fun deleteOneIgnoringOld(
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean =
        deleteOne(
            condition,
            orderBy
        ) != null

    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int = deleteMany(condition).size

}

/**
 * Intercept all kinds of creates, including [Table.insert], [Table.upsertOne], and [Table.upsertOneIgnoringResult].
 * Allows you to modify the object before it is actually created.
 */
public inline fun <Model : Any> Table<Model>.interceptCreate(crossinline interceptor: suspend (Model) -> Model): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptCreate
        override suspend fun insert(models: Iterable<Model>): List<Model> =
            wraps.insert(models.map { interceptor(it) })

        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> = wraps.upsertOne(condition, modification, interceptor(model))

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean = wraps.upsertOneIgnoringResult(condition, modification, interceptor(model))
    }

/**
 * Intercept all kinds of creates, including [Table.insert], [Table.upsertOne], and [Table.upsertOneIgnoringResult].
 * Allows you to modify the object before it is actually created.
 */
public inline fun <Model : Any> Table<Model>.interceptCreates(crossinline interceptor: suspend (Iterable<Model>) -> List<Model>): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptCreates
        override suspend fun insert(models: Iterable<Model>): List<Model> =
            wraps.insert(models.let { interceptor(it) })

        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> = wraps.upsertOne(condition, modification, interceptor(listOf(model)).first())

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean = wraps.upsertOneIgnoringResult(condition, modification, interceptor(listOf(model)).first())
    }

/**
 * Intercepts all kinds of replace operations.
 */
public inline fun <Model : Any> Table<Model>.interceptReplace(crossinline interceptor: suspend (Model) -> Model): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptReplace

        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> = if (modification is Modification.Assign)
            wraps.upsertOne(condition, Modification.Assign(interceptor(modification.value)), model)
        else
            wraps.upsertOne(condition, modification, model)

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean = if (modification is Modification.Assign)
            wraps.upsertOneIgnoringResult(condition, Modification.Assign(interceptor(modification.value)), model)
        else
            wraps.upsertOneIgnoringResult(condition, modification, model)

        override suspend fun replaceOne(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> =
            wraps.replaceOne(
                condition,
                interceptor(model),
                orderBy
            )

        override suspend fun replaceOneIgnoringResult(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): Boolean =
            wraps.replaceOneIgnoringResult(
                condition,
                interceptor(model),
                orderBy
            )
    }

/**
 * Intercepts all modifications sent to the database.
 */
public inline fun <Model : Any> Table<Model>.interceptModification(crossinline interceptor: suspend (Modification<Model>) -> Modification<Model>): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptModification
        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> = wraps.upsertOne(condition, interceptor(modification), model)

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean = wraps.upsertOneIgnoringResult(condition, interceptor(modification), model)

        override suspend fun updateOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> = wraps.updateOne(condition, interceptor(modification), orderBy)

        override suspend fun updateOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): Boolean = wraps.updateOneIgnoringResult(condition, interceptor(modification), orderBy)

        override suspend fun updateMany(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): CollectionChanges<Model> = wraps.updateMany(condition, interceptor(modification))

        override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
            wraps.updateEachIgnoringResult(updates.map { (condition, modification) -> condition to interceptor(modification) })

        override suspend fun updateManyIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): Int = wraps.updateManyIgnoringResult(condition, interceptor(modification))
    }

/**
 * Intercepts all changes sent to the database, including inserting, replacing, upserting, and updating.
 */
public inline fun <Model : Any> Table<Model>.interceptChange(crossinline interceptor: suspend (Modification<Model>) -> Modification<Model>): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptChange
        override suspend fun insert(models: Iterable<Model>): List<Model> =
            wraps.insert(models.map { interceptor(Modification.Assign(it))(it) })

        override suspend fun replaceOne(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> =
            wraps.replaceOne(
                condition,
                interceptor(Modification.Assign(model))(model),
                orderBy
            )

        override suspend fun replaceOneIgnoringResult(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): Boolean =
            wraps.replaceOneIgnoringResult(
                condition,
                interceptor(Modification.Assign(model))(model),
                orderBy
            )

        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> =
            wraps.upsertOne(condition, interceptor(modification), interceptor(Modification.Assign(model))(model))

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean = wraps.upsertOneIgnoringResult(
            condition,
            interceptor(modification),
            interceptor(Modification.Assign(model))(model)
        )

        override suspend fun updateOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> = wraps.updateOne(condition, interceptor(modification), orderBy)

        override suspend fun updateOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): Boolean = wraps.updateOneIgnoringResult(condition, interceptor(modification), orderBy)

        override suspend fun updateMany(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): CollectionChanges<Model> = wraps.updateMany(condition, interceptor(modification))

        override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
            wraps.updateEachIgnoringResult(updates.map { (condition, modification) -> condition to interceptor(modification) })

        override suspend fun updateManyIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): Int = wraps.updateManyIgnoringResult(condition, interceptor(modification))
    }

/**
 * Intercepts all changes sent to the database, including inserting, replacing, upserting, and updating.
 * Also gives you an instance of the model that will be changed.
 *
 * **Warning**: These operations are not atomic, as we must retrieve the data before we can calculate the change. In addition, this makes all database calls more significantly more expensive.
 */
public inline fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.interceptChangePerInstance(
    includeMassUpdates: Boolean = true,
    crossinline interceptor: suspend (Model, Modification<Model>) -> Modification<Model>,
): Table<Model> =
    object : Table<Model> by this {
        override val wraps = this@interceptChangePerInstance
        override suspend fun insert(models: Iterable<Model>): List<Model> =
            wraps.insert(models.map { interceptor(it, Modification.Assign(it))(it) })

        override suspend fun replaceOne(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> {
            val current = wraps.findOne(condition, orderBy) ?: return EntryChange(null, null)
            return wraps.replaceOne(
                Condition.OnField(serializer._id(), Condition.Equal(current._id)),
                interceptor(current, Modification.Assign(model))(model),
                orderBy
            )
        }

        override suspend fun replaceOneIgnoringResult(
            condition: Condition<Model>,
            model: Model,
            orderBy: List<SortPart<Model>>,
        ): Boolean {
            val current = wraps.findOne(condition, orderBy) ?: return false
            return wraps.replaceOneIgnoringResult(
                Condition.OnField(serializer._id(), Condition.Equal(current._id)),
                interceptor(current, Modification.Assign(model))(model),
                orderBy
            )
        }

        override suspend fun upsertOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): EntryChange<Model> {
            val current = wraps.findOne(condition)
                ?: return wraps.upsertOne(condition, modification, interceptor(model, Modification.Assign(model))(model))
            val changed = interceptor(current, modification)
            return wraps.upsertOne(
                condition and Condition.OnField(serializer._id(), Condition.Equal(current._id)),
                changed,
                changed(model)
            )
        }

        override suspend fun upsertOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            model: Model,
        ): Boolean {
            val current = wraps.findOne(condition) ?: return wraps.upsertOneIgnoringResult(
                condition,
                modification,
                interceptor(model, Modification.Assign(model))(model)
            )
            val changed = interceptor(current, modification)
            return wraps.upsertOneIgnoringResult(
                condition and Condition.OnField(
                    serializer._id(),
                    Condition.Equal(current._id)
                ), changed, changed(model)
            )
        }

        override suspend fun updateOne(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): EntryChange<Model> {
            val current = wraps.findOne(condition, orderBy) ?: return EntryChange(null, null)
            return wraps.updateOne(
                Condition.OnField(serializer._id(), Condition.Equal(current._id)),
                interceptor(current, modification),
                orderBy
            )
        }

        override suspend fun updateOneIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
            orderBy: List<SortPart<Model>>,
        ): Boolean {
            val current = wraps.findOne(condition, orderBy) ?: return false
            return wraps.updateOneIgnoringResult(
                Condition.OnField(serializer._id(), Condition.Equal(current._id)),
                interceptor(current, modification),
                orderBy
            )
        }

        override suspend fun updateMany(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): CollectionChanges<Model> {
            if (!includeMassUpdates) return wraps.updateMany(condition, modification)
            val all = ArrayList<EntryChange<Model>>()
            val field = serializer._id()
            wraps.find(condition).collect {
                val altMod = interceptor(it, modification)
                val id = field.get(it)
                all.add(wraps.updateOne((IdentityLens(serializer) + field).eq(id), altMod))
            }
            return CollectionChanges(all)
        }

        override suspend fun updateEachIgnoringResult(updates: List<Pair<Condition<Model>, Modification<Model>>>): Int =
            updates.count { (condition, modification) -> updateOneIgnoringResult(condition, modification) }

        override suspend fun updateManyIgnoringResult(
            condition: Condition<Model>,
            modification: Modification<Model>,
        ): Int {
            if (!includeMassUpdates) return wraps.updateManyIgnoringResult(condition, modification)
            var count = 0
            val field = serializer._id()
            wraps.find(condition).collect {
                val altMod = interceptor(it, modification)
                val id = field.get(it)
                if (wraps.updateOneIgnoringResult((IdentityLens(serializer) + field).eq(id), altMod)) count++
            }
            return count
        }
    }


/**
 * Runs before an item is deleted, passing the row that was actually removed.
 *
 * **Warning**: These operations are not atomic, the intercept requires a separate [find] query.
 */
public fun <Model : HasId<ID>, ID : Comparable<ID>> Table<Model>.interceptDelete(
    onDelete: suspend (Model) -> Unit,
): Table<Model> = object : Table<Model> by this@interceptDelete {
    override val wraps = this@interceptDelete

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? =
        wraps.findOne(condition, orderBy)
            ?.also {
                onDelete(it)
                wraps.deleteOneById(it._id)
            }
            ?: wraps.deleteOne(condition, orderBy)

    override suspend fun deleteMany(condition: Condition<Model>): List<Model> {
        val markedForDeath = wraps.find(condition).toList()

        for (doomed in markedForDeath) onDelete(doomed)

        wraps.deleteManyIgnoringOld(
            Condition.OnField(
                serializer._id(),
                Condition.Inside(markedForDeath.map { it._id })
            )
        )

        return markedForDeath
    }

    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int = deleteMany(condition).size
    override suspend fun deleteOneIgnoringOld(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Boolean = deleteOne(condition, orderBy) != null
}
