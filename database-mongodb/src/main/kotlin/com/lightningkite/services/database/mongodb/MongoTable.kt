package com.lightningkite.services.database.mongodb

import com.lightningkite.services.database.optics.*

import com.lightningkite.services.Namespaced
import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.*
import com.lightningkite.services.database.*
import com.lightningkite.services.database.mongodb.bson.KBson
import com.lightningkite.services.telemetry.telemetryTrace
import com.mongodb.MongoCommandException
import com.mongodb.client.model.*
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Field
import com.lightningkite.services.database.optics.Field as OpticField
import com.mongodb.client.model.Aggregates.match
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Filters.ne
import com.mongodb.kotlin.client.coroutine.MongoCollection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import org.bson.BsonDocument
import org.bson.Document
import org.bson.conversions.Bson
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

// Rows to fetch per round trip.  Unset, the driver asks for as many as its coroutine wrapper buffers, which is 64.
// Each is one more than a round number because Mongo keeps a cursor open, costing one more round trip, when a batch holds
// exactly the rows left.

/** For reads this module collects itself. */
internal const val DRAINED_BATCH_SIZE = 1001

/**
 * For flows given to callers.  Smaller because Mongo drops a cursor once its session has gone unused for 30 minutes, and
 * nothing uses it while the caller works through a batch.
 */
internal const val STREAMED_BATCH_SIZE = 251

public class MongoTable<Model : Any>(
    override val name: String,
    override val serializer: KSerializer<Model>,
    public val atlasSearch: Boolean,
    internal val access: MongoCollectionAccess,
    override val context: SettingContext,
    public val supportsCollation: Boolean = true,
    public val supportsOverlappingArrayFilters: Boolean = true,
) : Table<Model>, Namespaced {
    internal val bson: KBson = KBson(context.internalSerializersModule)

    public val indexedTextFields: List<AnyOptic<Model>>? by lazy {
        val ser = AnyOpticSerializer(serializer)
        serializer.descriptor.annotations.filterIsInstance<TextIndex>().firstOrNull()?.fields?.map {
            ser.fromString(it)
        }
    }


    private suspend inline fun <T> access(crossinline action: suspend MongoCollection<BsonDocument>.() -> T): T {
        return access.run {
            action()
        }
    }

    /**
     * Eagerly runs the collection/index setup that would otherwise happen lazily on first access.
     * Idempotent (guarded by [preparedAlready]), so callers who prepare up-front don't pay for lazy
     * setup on their first real operation. The per-access lazy prepare remains as a safety net.
     */
    public suspend fun prepare() {
        if (preparedAlready) return
        access {
            coroutineScope {
                val requireCompletion = ArrayList<Job>()

                serializer.descriptor.annotations.filterIsInstance<TextIndex>().firstOrNull()?.let {
                    requireCompletion += launch {
                        if (atlasSearch) {
                            val name = "default"
                            val keys = documentOf()
                            val ser = AnyOpticSerializer(serializer)
                            val mongoPaths = it.fields.map { ser.fromString(it).mongo.split('.') }
                            for (key in it.fields) {
                                val path = ser.fromString(key)

                                @Suppress("UNCHECKED_CAST")
                                @OptIn(ExperimentalSerializationApi::class)
                                fun KSerializer<*>.unwrap(): KSerializer<*> {
                                    return when {
                                        this.descriptor.isNullable -> this.innerElement()
                                        this.descriptor.kind == StructureKind.LIST -> this.innerElement()
                                        this.descriptor.kind == SerialKind.CONTEXTUAL -> context.internalSerializersModule.getContextual<Any>(
                                            this.descriptor.capturedKClass as KClass<Any>
                                        ) as KSerializer<*>

                                        else -> this
                                    }
                                }

                                val type = path.serializer.unwrap()
                                val mongoType = when (type.descriptor.serialName) {
                                    "kotlin.Boolean" -> "boolean"
                                    "kotlinx.datetime.Instant" -> "date"
                                    "kotlin.Byte",
                                    "kotlin.Short",
                                    "kotlin.Int",
                                    "kotlin.Long",
                                    "kotlin.UByte",
                                    "kotlin.UShort",
                                    "kotlin.UInt",
                                    "kotlin.ULong",
                                    "kotlin.Float",
                                    "kotlin.Double",
                                        -> "number"

                                    "kotlin.String" -> "string"
                                    "kotlin.uuid.Uuid" -> "uuid"
                                    else -> continue
                                }
                                // Claude: Atlas reads a dotted key as one field named "a.b", so nest a document mapping per level.
                                val parts = path.mongo.split('.')
                                var fields = keys
                                for (part in parts.dropLast(1)) {
                                    val parent = fields.getOrPut(part) {
                                        documentOf("type" to "document", "dynamic" to false, "fields" to documentOf())
                                    } as Document
                                    fields = parent["fields"] as Document
                                }
                                fields[parts.last()] = listOf(documentOf("type" to mongoType))
                            }
                            val existing = listSearchIndexes().name(name).toList().firstOrNull()
                            if (existing == null) {
                                try {
                                    createSearchIndex(
                                        name, documentOf(
                                            "mappings" to documentOf(
                                                "dynamic" to false,
                                                "fields" to keys
                                            )
                                        )
                                    )
                                } catch (e: MongoCommandException) {
                                    if (e.errorCode == 26) {
                                        access.wholeDb {
                                            createCollection(this@access.namespace.collectionName)
                                        }
                                        createSearchIndex(
                                            name, documentOf(
                                                "mappings" to documentOf(
                                                    "dynamic" to false,
                                                    "fields" to keys
                                                )
                                            )
                                        )
                                    } else throw e
                                }
                            } else if (mongoPaths.any { parts ->
                                    existing.getEmbedded(
                                        listOf("latestDefinition", "mappings", "fields") +
                                                parts.dropLast(1).flatMap { listOf(it, "fields") } + parts.last(),
                                        Any::class.java
                                    ) == null
                                }) {
                                try {
                                    updateSearchIndex(
                                        name, documentOf(
                                            "mappings" to documentOf(
                                                "dynamic" to false,
                                                "fields" to keys
                                            )
                                        )
                                    )
                                } catch (_: NoSuchElementException) {
                                    // suppress dumb issue in library
                                }
                            }
                        } else {
                            val name = "${namespace.fullName}TextIndex"
                            val options = IndexOptions().name(name)
                            val keys = documentOf(*it.fields.map { it.replace("?", "") to "text" }.toTypedArray())
                            try {
                                createIndex(keys, options)
                            } catch (e: MongoCommandException) {
                                if (e.errorCode == 85) {
                                    //there is an exception if the parameters of an existing index are changed.
                                    //then drop the index and create a new one
                                    try {
                                        dropIndex(name)
                                        createIndex(
                                            keys,
                                            options
                                        )
                                    } catch (e2: MongoCommandException) {
                                        context.reportException(
                                            Exception(
                                                "Creating text index failed on ${this@access.namespace.fullName}",
                                                e
                                            )
                                        )
                                        context.reportException(
                                            Exception(
                                                "Creating text index failed on ${this@access.namespace.fullName} even after attempted removal",
                                                e2
                                            )
                                        )
                                    }
                                } else {
                                    context.reportException(e)
                                }
                            }
                        }
                    }
                }
                serializer.descriptor.indexes().forEach {
                    if (it.type == GeoCoordinateGeoJsonSerializer.descriptor.serialName) {
                        requireCompletion += launch {
                            val nameOrDefault = it.name ?: it.fields[0].plus("_geo")
                            try {
                                createIndex(Indexes.geo2dsphere(it.fields), IndexOptions().name(nameOrDefault))
                            } catch (e: MongoCommandException) {
                                // Reform index if it already exists but with some difference in options
                                if (e.errorCode == 85) {
                                    try {
                                        dropIndex(nameOrDefault)
                                        createIndex(Indexes.geo2dsphere(it.fields), IndexOptions().name(nameOrDefault))
                                    } catch (e2: MongoCommandException) {
                                        context.reportException(
                                            Exception(
                                                "Creating geo index failed on ${this@access.namespace.fullName}",
                                                e
                                            )
                                        )
                                        context.reportException(
                                            Exception(
                                                "Creating geo index failed on ${this@access.namespace.fullName} even after attempted removal",
                                                e2
                                            )
                                        )
                                    }
                                } else {
                                    context.reportException(e)
                                }
                            }
                        }
                    } else {
                        requireCompletion += launch {
                            val keys = Sorts.orderBy(it.fields.map { field ->
                                if (field.startsWith('-')) Sorts.descending(
                                    field.drop(1)
                                ) else Sorts.ascending(field)
                            })

                            suspend fun makeIndex(options: IndexOptions) = try {
                                createIndex(keys, options)
                            } catch (e: MongoCommandException) {
                                // Reform index if it already exists but with some difference in options
                                if (e.errorCode == 85) {
                                    try {
                                        dropIndex(keys)
                                        createIndex(keys, options)
                                    } catch (e2: MongoCommandException) {
                                        val unique = when (it.unique) {
                                            IndexUniqueness.NotUnique -> ""
                                            IndexUniqueness.Unique -> "unique "
                                            IndexUniqueness.UniqueNullSparse -> "unique null-sparse "
                                        }
                                        context.reportException(
                                            Exception(
                                                "Creating ${unique}index failed on ${this@access.namespace.fullName}",
                                                e
                                            )
                                        )
                                        context.reportException(
                                            Exception(
                                                "Creating ${unique}index failed on ${this@access.namespace.fullName} even after attempted removal",
                                                e2
                                            )
                                        )
                                    }
                                } else {
                                    context.reportException(e)
                                }
                            }

                            when (it.unique) {
                                IndexUniqueness.NotUnique -> makeIndex(
                                    IndexOptions().name(it.name)
                                )

                                IndexUniqueness.Unique -> makeIndex(
                                    IndexOptions()
                                        .name(it.name)
                                        .unique(true)
                                        .background(false)
                                )

                                IndexUniqueness.UniqueNullSparse -> {
                                    val nullableFields = it.fields
                                        .associateWith { field ->
                                            val idx = serializer.descriptor.getElementIndex(field)

                                            if (idx == CompositeDecoder.UNKNOWN_NAME)
                                                throw IllegalArgumentException("Field $field is unrecognized for ${serializer.descriptor.serialName}")

                                            serializer.descriptor.getElementDescriptor(idx)
                                        }
                                        .filter { it.value.isNullable }

                                    if (nullableFields.isEmpty()) makeIndex(    // No need for sparse index, just use regular unique index
                                        IndexOptions()
                                            .name(it.name)
                                            .unique(true)
                                            .background(false)
                                    )
                                    else {
                                        makeIndex(
                                            IndexOptions().name(it.name)
                                        )
                                        makeIndex(IndexOptions().apply {
                                            val name = it.name ?: if (it.fields.size == 1) {
                                                val field = it.fields.first()
                                                if (field.startsWith('-')) "${field.drop(1)}_-1" else "${field}_1"
                                            } else
                                                it.fields.joinToString("_") { field ->
                                                    if (field.startsWith('-')) "${field.drop(1)}_-1" else "${field}_1"
                                                }

                                            name("${name}_sparse")
                                            unique(true)
                                            partialFilterExpression(
                                                nullableFields.map { (field, descriptor) ->
                                                    field to documentOf(    // Mongo partial indexes don't support the $ne operator, if they did this would say `$ne to null`
                                                        "\$type" to descriptor.bsonType(context.internalSerializersModule).value
                                                    )
                                                }.toDocument()
                                            )
                                        })
                                    }
                                }
                            }

                        }
                    }
                }
                requireCompletion.joinAll()
            }
            preparedAlready = true
        }
    }

    override suspend fun insert(models: Iterable<Model>): List<Model> = telemetryTrace("insert") {
        access {
            if (models.none()) return@access emptyList()
            val asList = models.toList()
            insertMany(asList.map { bson.stringify(serializer, it) })
            return@access asList
        }
    }

    override suspend fun replaceOne(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> = updateOne(condition, Modification.Assign(model), orderBy)

    override suspend fun replaceOneIgnoringResult(
        condition: Condition<Model>,
        model: Model,
        orderBy: List<SortPart<Model>>,
    ): Boolean {
        val cs = condition.simplify()
        if (cs is Condition.Never) return false
        if (orderBy.isNotEmpty()) return updateOneIgnoringResult(cs, Modification.Assign(model), orderBy)
        return telemetryTrace("replaceOneIgnoringResult") {
            access {
                replaceOne(
                    cs.bson(serializer, bson = bson),
                    bson.stringify(serializer, model)
                ).matchedCount != 0L
            }
        }
    }

    /**
     * Builds the [FindOneAndUpdateOptions] this update's [UpdateWithOptions.options] describe. Both
     * branches of every `findOneAndUpdate` call site below need the exact same translation, so it's
     * factored out here rather than repeated.
     */
    private fun UpdateWithOptions.findOneAndUpdateOptions(sort: Bson? = null): FindOneAndUpdateOptions =
        FindOneAndUpdateOptions()
            .returnDocument(ReturnDocument.BEFORE)
            .let { if (sort == null) it else it.sort(sort) }
            .upsert(options.isUpsert)
            .bypassDocumentValidation(options.bypassDocumentValidation)
            .collation(options.collation)
            .arrayFilters(options.arrayFilters)
            .hint(options.hint)
            .hintString(options.hintString)

    private fun Bson.andCheck(check: Document?): Bson = if (check == null) this else Filters.and(this, check)

    // A row that matched but failed the modification's check: it's left as it is, and an upsert mustn't insert a copy.
    private suspend fun MongoCollection<BsonDocument>.existingUnchanged(
        filter: Bson,
        update: UpdateWithOptions
    ): EntryChange<Model>? =
        if (update.check == null) null
        else find(filter).limit(1).firstOrNull()?.let { bson.parse(serializer, it) }?.let { EntryChange(it, it) }

    override suspend fun upsertOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): EntryChange<Model> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return EntryChange(null, null)
        val simplifiedModification = modification.simplify()
        val filter = cs.bson(
            serializer,
            bson = bson,
        )
        if (simplifiedModification.isNothing) return telemetryTrace("upsertOne") {
            access {
                find(filter).limit(1).firstOrNull()?.let { bson.parse(serializer, it) }?.let { EntryChange(it, it) }
                    ?: run { insertOne(bson.stringify(serializer, model)); EntryChange(null, model) }
            }
        }
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        return telemetryTrace("upsertOne") {
            access {
                // TODO: Ugly hack for handling weird upserts
                if (m.upsert(filter, model, serializer, bson)) {
                    findOneAndUpdate(filter, m.document, m.findOneAndUpdateOptions())
                        ?.let { bson.parse(serializer, it) }?.let { EntryChange(it, modification(it)) }
                        ?: EntryChange(null, model)
                } else {
                    findOneAndUpdate(filter.andCheck(m.check), m.document, m.findOneAndUpdateOptions())
                        ?.let { bson.parse(serializer, it) }?.let { EntryChange(it, modification(it)) }
                        ?: existingUnchanged(filter, m)
                        ?: run {
                            insertOne(bson.stringify(serializer, model)); EntryChange(
                            null,
                            model
                        )
                        }
                }
            }
        }
    }

    override suspend fun upsertOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        model: Model,
    ): Boolean {
        val cs = condition.simplify()
        if (cs is Condition.Never) return false
        val simplifiedModification = modification.simplify()
        val filter = cs.bson(
            serializer,
            bson = bson,
        )
        if (simplifiedModification.isNothing) return telemetryTrace("upsertOneIgnoringResult") {
            access {
                if (find(filter).limit(1).firstOrNull() != null) true
                else {
                    insertOne(bson.stringify(serializer, model)); false
                }
            }
        }
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        return telemetryTrace("upsertOneIgnoringResult") {
            access {
                // TODO: Ugly hack for handling weird upserts
                if (m.upsert(filter, model, serializer, bson)) {
                    updateOne(filter, m.document, m.options).matchedCount > 0
                } else {
                    if (updateOne(
                            filter.andCheck(m.check),
                            m.document,
                            m.options
                        ).matchedCount != 0L || existingUnchanged(filter, m) != null
                    ) {
                        true
                    } else {
                        insertOne(bson.stringify(serializer, model))
                        false
                    }
                }
            }
        }
    }

    override suspend fun updateOne(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): EntryChange<Model> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return EntryChange(null, null)
        val simplifiedModification = modification.simplify()
        if (simplifiedModification.isNothing) return EntryChange(null, null)
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        // With orderBy, this updates the first row that passes the modification's check.
        val filter = cs.bson(serializer, bson = bson).andCheck(m.check)
        val before = telemetryTrace("updateOne") {
            access<Model?> {
                findOneAndUpdate(
                    filter,
                    m.document,
                    m.findOneAndUpdateOptions(if (orderBy.isEmpty()) null else sort(orderBy))
                )?.let { bson.parse(serializer, it) }
            }
        }
        val after = before?.let { modification(it) }
        return EntryChange(before, after)
    }

    override suspend fun updateOneIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean {
        val cs = condition.simplify()
        if (cs is Condition.Never) return false
        // `updateOne` takes no sort; only `findOneAndUpdate` does, so hand off when order matters.
        if (orderBy.isNotEmpty()) return updateOne(cs, modification, orderBy).old != null
        val simplifiedModification = modification.simplify()
        if (simplifiedModification.isNothing) return false
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        val filter = cs.bson(serializer, bson = bson).andCheck(m.check)
        return telemetryTrace("updateOneIgnoringResult") {
            access {
                updateOne(filter, m.document, m.options).matchedCount != 0L
            }
        }
    }

    /**
     * The parts of this simplified condition to check again when writing rows already found by it.  Conditions on `_id`
     * can't change, and might be a long list to send again.  A geo condition would make Mongo search outward from the
     * center for every write.
     */
    private fun Condition<Model>.partsToRecheck(): Condition<Model> {
        val parts = if (this is Condition.And) conditions else listOf(this)
        return Condition.And(parts.filterNot { part ->
            var hasGeo = false
            part.walk { if (it is Condition.GeoDistance) hasGeo = true }
            hasGeo || (part is Condition.OnField<*, *> && part.key.name == "_id")
        }).simplify()
    }

    /**
     * Reads every matching id, then for each 1000 reads the rows and changes them with one command.  Use
     * [updateManyIgnoringResult] when you don't need the changes: it is a single command.
     *
     * - Each row is changed at most once, unless a connection is lost (see below).  Rows that start matching after the ids
     *   are read are left alone.
     * - A row someone else changes meanwhile so it no longer matches is left alone, except that the part of the condition
     *   containing a [Condition.GeoDistance] isn't checked again.
     * - Old values were read just before the write, so a change someone else makes in between is missing from them.  A row
     *   that stops matching in between, or is deleted, is reported though it wasn't changed.  [updateOne] has neither problem.
     * - A lost connection, or a socket timeout if one is set, is retried up to twice.  If the server had already got the
     *   command, up to 1000 rows that still match are changed again each time.  They are reported once.
     * - If this throws or is cancelled, earlier rows, and possibly some of the current 1000, stay changed and aren't
     *   reported.  A row that can't be decoded stops the update before any of its 1000 are changed.
     */
    override suspend fun updateMany(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): CollectionChanges<Model> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return CollectionChanges()
        val simplifiedModification = modification.simplify()
        if (simplifiedModification.isNothing) return CollectionChanges()
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        // todo: this new method is stupid and expensive, can we please do something more like the old one?
        val stillMatches = cs.partsToRecheck().bson(serializer, bson = bson).andCheck(m.check)
        return telemetryTrace("updateMany") {
            // Read every id before writing: a write that moves a row ahead in the scanned index makes the cursor find it again.
            val ids = access {
                find(cs.bson(serializer, bson = bson).andCheck(m.check))
                    .projection(Projections.include("_id"))
                    .batchSize(DRAINED_BATCH_SIZE)
                    .map { it["_id"] }
                    .toList()
                    .distinct()
            }
            val changes = ArrayList<EntryChange<Model>>(ids.size)
            for (batch in ids.chunked(1000)) {
                val found = access {
                    find(Filters.and(Filters.`in`("_id", batch), stillMatches))
                        .batchSize(DRAINED_BATCH_SIZE)
                        .toList()
                        .distinctBy { it["_id"] }
                }
                if (found.isEmpty()) continue
                // Decode before writing, so a row that can't be decoded stops the update before its batch is changed.
                val batchChanges = found.map { bson.parse(serializer, it) }.map { EntryChange(it, modification(it)) }
                // Apart from the find, so a retry after a lost reply still reports the rows the first try changed.
                access {
                    updateMany(
                        Filters.and(Filters.`in`("_id", found.map { it["_id"] }), stillMatches),
                        m.document,
                        m.options
                    )
                }
                changes += batchChanges
            }
            CollectionChanges(changes = changes)
        }
    }

    override suspend fun updateManyIgnoringResult(
        condition: Condition<Model>,
        modification: Modification<Model>,
    ): Int {
        val cs = condition.simplify()
        if (cs is Condition.Never) return 0
        val simplifiedModification = modification.simplify()
        if (simplifiedModification.isNothing) return 0
        val m = simplifiedModification.bson(
            serializer,
            bson = bson,
            overlappingArrayFilters = supportsOverlappingArrayFilters
        )
        val filter = cs.bson(serializer, bson = bson).andCheck(m.check)
        return telemetryTrace("updateManyIgnoringResult") {
            access {
                updateMany(filter, m.document, m.options).matchedCount.toInt()
            }
        }
    }

    override suspend fun deleteOne(condition: Condition<Model>, orderBy: List<SortPart<Model>>): Model? {
        val cs = condition.simplify()
        if (cs is Condition.Never) return null
        return telemetryTrace("deleteOne") {
            access {
                withDocumentClass<BsonDocument>().findOneAndDelete(
                    cs.bson(serializer, bson = bson),
                    FindOneAndDeleteOptions()
                        .let { if (orderBy.isEmpty()) it else it.sort(sort(orderBy)) }
                )?.let { bson.parse(serializer, it) }
            }
        }
    }

    override suspend fun deleteOneIgnoringOld(
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
    ): Boolean {
        val cs = condition.simplify()
        if (cs is Condition.Never) return false
        if (orderBy.isNotEmpty()) return deleteOne(condition, orderBy) != null
        return telemetryTrace("deleteOneIgnoringOld") {
            access {
                deleteOne(
                    cs.bson(
                        serializer,
                        bson = bson,
                    )
                ).deletedCount > 0
            }
        }
    }

    /**
     * Find-then-bulk-delete in chunks of 1000.
     *
     * **Atomicity caveat:** the find and the subsequent `deleteMany(IN ids)` are not atomic as a pair.
     * Under concurrent contention, two callers seeing the same matching docs will both return them
     * in their result list even though only one actually deleted each doc. Callers that genuinely
     * need to know which docs *this* call deleted (e.g. queue-style "claim N work items") must do
     * the claim themselves via per-id [deleteOne] / `findOneAndDelete`.
     *
     * A row that stops matching after it's found is neither deleted nor returned, except that a [Condition.GeoDistance]
     * isn't checked again.
     *
     * If the connection is lost after the server deleted a chunk, those rows are missing from the returned list.
     *
     * The non-atomic chunked bulk delete is preserved because the per-id atomic alternative is
     * orders of magnitude slower (N round-trips vs N/1000) and the imperfect atomicity is
     * acceptable for the typical cleanup/wipe use case. If you don't need the returned list,
     * use [deleteManyIgnoringOld] — it does a single bulk delete with no read step.
     */
    override suspend fun deleteMany(condition: Condition<Model>): List<Model> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return listOf()
        val stillMatches = cs.partsToRecheck().bson(serializer, bson = bson)
        val remove = ArrayList<Model>()
        telemetryTrace("deleteMany") {
            access {
                withDocumentClass<BsonDocument>().find(
                    cs.bson(
                        serializer,
                        bson = bson,
                    )
                )
                    .batchSize(DRAINED_BATCH_SIZE)
                    .collectChunked(1000) { list ->
                        val ids = list.map { it["_id"] }
                        val deletedCount = deleteMany(Filters.and(Filters.`in`("_id", ids), stillMatches)).deletedCount
                        val kept = if (deletedCount == ids.size.toLong()) emptySet()
                        else find(Filters.`in`("_id", ids))
                            .projection(Projections.include("_id"))
                            .batchSize(DRAINED_BATCH_SIZE)
                            .map { it["_id"] }
                            .toSet()
                        for (document in list) if (document["_id"] !in kept) remove.add(bson.parse(serializer, document))
                    }
            }
        }
        return remove
    }

    override suspend fun deleteManyIgnoringOld(condition: Condition<Model>): Int {
        val cs = condition.simplify()
        if (cs is Condition.Never) return 0
        return telemetryTrace("deleteManyIgnoringOld") {
            access {
                deleteMany(
                    cs.bson(
                        serializer,
                        bson = bson,
                    )
                ).deletedCount.toInt()
            }
        }
    }


    override suspend fun find(
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
        skip: Int,
        limit: Int,
        maxQueryMs: Long,
    ): Flow<Model> = findDocuments("find", condition, orderBy, skip, limit, maxQueryMs, projection = null)
        .map { bson.parse(serializer, it) }

    override suspend fun findPartial(
        fields: Set<AnyOptic<Model>>,
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
        skip: Int,
        limit: Int,
        maxQueryMs: Long,
    ): Flow<Partial<Model>> {
        // Claude: fetches each optic's top-level field whole, then trims with partialOf, so any optic gives what
        // trimming the full model would. Only the whole-document lens and sealed models need every field.
        val topLevelNames = fields.map { it.fields.firstOrNull()?.name ?: return super.findPartial(fields, condition, orderBy, skip, limit, maxQueryMs) }
        val deserializer = projectedDeserializer ?: return super.findPartial(fields, condition, orderBy, skip, limit, maxQueryMs)
        val projection = if ("_id" in topLevelNames) Projections.include(topLevelNames.distinct())
        else Projections.fields(Projections.include(topLevelNames.distinct()), Projections.excludeId())
        return findDocuments("findPartial", condition, orderBy, skip, limit, maxQueryMs, projection)
            .map { partialOf(bson.parse(deserializer, it), fields) }
    }

    // Claude: null when the model has no fields (sealed) or no default to fill unprojected fields with.
    private val projectedDeserializer: ProjectedModelDeserializer<Model>? by lazy {
        val modelFields = serializer.fields ?: return@lazy null
        val blank = try { serializer.default() } catch (e: SerializationException) { return@lazy null }
        ProjectedModelDeserializer(serializer, modelFields.asList(), blank)
    }

    /** Runs a find, optionally keeping only the fields in [projection], and returns the raw documents. */
    private fun findDocuments(
        operation: String,
        condition: Condition<Model>,
        orderBy: List<SortPart<Model>>,
        skip: Int,
        limit: Int,
        maxQueryMs: Long,
        projection: Bson?,
    ): Flow<BsonDocument> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return emptyFlow()
        // A limit of zero means zero rows, and neither Mongo path expresses that: `$limit: 0` is a
        // hard error in an aggregation pipeline, while `FindIterable.limit(0)` quietly means
        // "unlimited" and would return everything. Answer it here instead of asking the server.
        if (limit <= 0) return emptyFlow()
        // Wrap the cold result flow so the metric measures the actual query round-trip (driven by the
        // consumer's collect), not just the lazy pipeline construction.
        return recordingFlow(operation) {
            access {
                var hasGeo = false
                condition.walk {
                    if (it is Condition.GeoDistance) hasGeo = true
                }

                // $nearSphere (used for GeoDistance) is banned inside aggregate().$match in MongoDB 5+.
                // Use collection.find() directly when the query contains a geo distance condition.
                if (hasGeo) {
                    val filter = cs.bson(serializer, bson = bson)
                    val hasCiSort = orderBy.any { s -> s.ignoreCase }
                    withDocumentClass<BsonDocument>().find(filter)
                        .let { if (orderBy.isNotEmpty()) it.sort(sort(orderBy)) else it }
                        .let {
                            if (hasCiSort && supportsCollation) it.collation(
                                Collation.builder().locale("en").build()
                            ) else it
                        }
                        .skip(skip)
                        .limit(limit)
                        .batchSize(STREAMED_BATCH_SIZE)
                        .maxTime(maxQueryMs, TimeUnit.MILLISECONDS)
                        .let { if (projection != null) it.projection(projection) else it }
                } else {
                    val hasCiSort = orderBy.any { it.ignoreCase }
                    aggregate<BsonDocument>(
                        buildList {
                            add(Aggregates.match(cs.bson(serializer, bson = bson)))
                            if (orderBy.isNotEmpty()) {
                                if (hasCiSort && !supportsCollation) {
                                    add(addCiFields(orderBy))
                                    add(Aggregates.sort(sortCi(orderBy)))
                                } else {
                                    add(Aggregates.sort(sort(orderBy)))
                                }
                            }
                            add(Aggregates.skip(skip))
                            add(Aggregates.limit(limit))
                            if (projection != null) add(Aggregates.project(projection))
                        }
                    )
                        .let {
                            if (hasCiSort && supportsCollation) {
                                it.collation(Collation.builder().locale("en").build())
                            } else it
                        }
                        .batchSize(STREAMED_BATCH_SIZE)
                        .maxTime(maxQueryMs, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    /**
     * Records a [telemetryTrace] operation that spans the full collection of a cold result [Flow].
     * The query round-trip happens while the consumer collects, so timing the suspend setup alone
     * would report ~0 duration; instead we time from first collect through completion.
     *
     * [telemetryTrace] opens the operation span and makes it current via the coroutine context;
     * collecting the inner flow under that changed context is fine, but emitting straight through it
     * would violate Flow's context-preservation invariant. We therefore use [channelFlow] and `send`
     * (which is allowed across contexts) to forward each element back to the collector.
     */
    private fun <T> recordingFlow(operation: String, build: suspend () -> Flow<T>): Flow<T> = channelFlow {
        telemetryTrace(operation) {
            build().collect { send(it) }
        }
    }

    @Serializable
    private data class KeyHolder<Key>(val _id: Key)

    override suspend fun count(condition: Condition<Model>): Int {
        val cs = condition.simplify()
        if (cs is Condition.Never) return 0
        var hasGeo = false
        cs.walk { if (it is Condition.GeoDistance) hasGeo = true }
        return telemetryTrace("count") {
            access {
                if (hasGeo) {
                    // countDocuments uses aggregate internally; $nearSphere in $match is disallowed in MongoDB 5+.
                    // Fall back to find() which supports geo operators, then count the results.
                    withDocumentClass<BsonDocument>()
                        .find(cs.bson(serializer, bson = bson))
                        .batchSize(DRAINED_BATCH_SIZE)
                        .toList().size
                } else {
                    countDocuments(cs.bson(serializer, bson = bson)).toInt()
                }
            }
        }
    }

    override suspend fun <Key> groupCount(
        condition: Condition<Model>,
        groupBy: Optic<Model, Key>,
    ): Map<Key, Int> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return mapOf()
        return telemetryTrace("groupCount") {
            access {
                aggregate<BsonDocument>(
                    listOf(
                        Aggregates.match(cs.bson(serializer, bson = bson)),
                        Aggregates.group("\$" + groupBy.mongo, Accumulators.sum("count", 1)),
                    ) + if (groupBy.serializer.descriptor.isNullable) emptyList() else listOf(
                        match(
                            ne(
                                "_id",
                                null
                            )
                        )
                    )
                )
                    .batchSize(DRAINED_BATCH_SIZE)
                    .toList()
                    .associate {
                        bson.parse(
                            KeyHolder.serializer(groupBy.serializer),
                            it
                        )._id to it.getNumber("count").intValue()
                    }
            }
        }
    }

    private fun Aggregate.asValueBson(propertyName: String) = when (this) {
        Aggregate.Sum -> Accumulators.sum("value", "\$" + propertyName)
        Aggregate.Average -> Accumulators.avg("value", "\$" + propertyName)
        Aggregate.StandardDeviationPopulation -> Accumulators.stdDevPop("value", "\$" + propertyName)
        Aggregate.StandardDeviationSample -> Accumulators.stdDevSamp("value", "\$" + propertyName)
    }

    override suspend fun aggregate(
        aggregate: Aggregate,
        condition: Condition<Model>,
        property: Optic<Model, out Number?>,
    ): Double? {
        val cs = condition.simplify()
        if (cs is Condition.Never) return null
        return telemetryTrace("aggregate") {
            access {
                aggregate(
                    listOf(
                        Aggregates.match(cs.bson(serializer, bson = bson)),
                        Aggregates.group(null, aggregate.asValueBson(property.mongo))
                    )
                )
                    .toList()
                    .map {
                        if (it.isNull("value")) null
                        else it.getNumber("value").doubleValue()
                    }
                    .firstOrNull()
            }
        }
    }

    override suspend fun <Key> groupAggregate(
        aggregate: Aggregate,
        condition: Condition<Model>,
        groupBy: Optic<Model, Key>,
        property: Optic<Model, out Number?>,
    ): Map<Key, Double?> {
        val cs = condition.simplify()
        if (cs is Condition.Never) return mapOf()
        return telemetryTrace("groupAggregate") {
            access {
                aggregate(
                    listOf(
                        Aggregates.match(cs.bson(serializer, bson = bson)),
                        Aggregates.group("\$" + groupBy.mongo, aggregate.asValueBson(property.mongo)),
                    ) + if (groupBy.serializer.descriptor.isNullable) emptyList() else listOf(
                        match(
                            ne(
                                "_id",
                                null
                            )
                        )
                    )
                )
                    .batchSize(DRAINED_BATCH_SIZE)
                    .toList()
                    .associate {
                        bson.parse(
                            KeyHolder.serializer(groupBy.serializer),
                            it
                        )._id to (if (it.isNull("value")) null else it.getNumber("value").doubleValue())
                    }
            }
        }
    }

    @Volatile
    private var preparedAlready = false

    private fun sort(orderBy: List<SortPart<Model>>): Bson = Sorts.orderBy(orderBy.map {
        if (it.ascending)
            Sorts.ascending(it.field.mongo)
        else
            Sorts.descending(it.field.mongo)
    })

    // DocumentDB and some other engines don't support MongoDB collation. Instead, for case-insensitive
    // sorts we add computed $toLower fields and sort by those.
    private fun ciFieldName(sortPart: SortPart<Model>) = "__sort_ci_${sortPart.field.mongo.replace(".", "_")}"

    private fun addCiFields(orderBy: List<SortPart<Model>>): Bson =
        Aggregates.addFields(orderBy.filter { it.ignoreCase }.map { s ->
            Field(ciFieldName(s), documentOf("\$toLower" to "\$${s.field.mongo}"))
        })

    private fun sortCi(orderBy: List<SortPart<Model>>, lastly: Bson? = null): Bson = Sorts.orderBy(orderBy.map {
        val fieldName = if (it.ignoreCase) ciFieldName(it) else it.field.mongo
        if (it.ascending) Sorts.ascending(fieldName) else Sorts.descending(fieldName)
    })

    override suspend fun findByTextIndex(
        query: String,
        condition: Condition<Model>,
        skip: Int,
        limit: Int,
        maxQueryMs: Long,
    ): Flow<ScoredResult<Model>> {
        val fields =
            checkNotNull(indexedTextFields) { "findByTextIndex needs a @TextIndex on ${serializer.descriptor.serialName}" }
        val textQuery = TextQuery.fromString(query)
        val cs = condition.simplify()
        if (cs is Condition.Never || limit <= 0 || (textQuery.exact.isEmpty() && textQuery.fuzzy.isEmpty())) return emptyFlow()
        return recordingFlow("findByTextIndex") {
            access {
                val pipeline = if (atlasSearch) {
                    val paths = fields.map { it.mongo }
                    val words = textQuery.fuzzy.map { term ->
                        val edits = textQuery.allowedEdits(term)
                        documentOf("text" to documentOf("query" to term, "path" to paths).apply {
                            if (edits > 0) this["fuzzy"] = documentOf("maxEdits" to edits)
                        })
                    }
                    val phrases =
                        textQuery.exact.map {
                            documentOf(
                                "phrase" to documentOf(
                                    "query" to it,
                                    "path" to paths
                                )
                            )
                        }
                    val compound = documentOf("must" to words + phrases)
                    if (textQuery.reject.isNotEmpty()) {
                        compound["mustNot"] =
                            textQuery.reject.map {
                                documentOf(
                                    "phrase" to documentOf(
                                        "query" to it,
                                        "path" to paths
                                    )
                                )
                            }
                    }
                    // Claude: $search already returns results by score, so no sort stage is needed.
                    buildList {
                        add(documentOf("\$search" to documentOf("index" to "default", "compound" to compound)))
                        add(Aggregates.addFields(Field("__text_score", documentOf("\$meta" to "searchScore"))))
                        if (cs !is Condition.Always) add(
                            Aggregates.match(
                                cs.bson(
                                    serializer,
                                    bson = bson
                                )
                            )
                        )
                    }
                } else {
                    // Claude: $text matches any one plain word, but all quoted phrases, so every term is quoted.
                    val search = (textQuery.fuzzy + textQuery.exact).map { "\"$it\"" }
                        .plus(textQuery.reject.map { "-\"$it\"" })
                        .joinToString(" ")
                    val text = Filters.text(search)
                    listOf(
                        Aggregates.match(
                            if (cs is Condition.Always) text
                            else Filters.and(text, cs.bson(serializer, bson = bson))
                        ),
                        Aggregates.addFields(Field("__text_score", documentOf("\$meta" to "textScore"))),
                        Aggregates.sort(Sorts.descending("__text_score")),
                    )
                } + listOf(Aggregates.skip(skip), Aggregates.limit(limit))
                aggregate<BsonDocument>(pipeline)
                    .batchSize(STREAMED_BATCH_SIZE)
                    .maxTime(maxQueryMs, TimeUnit.MILLISECONDS)
                    .map {
                        ScoredResult(
                            bson.parse(serializer, it),
                            it.getNumber("__text_score").doubleValue().toFloat()
                        )
                    }
            }
        }
    }
}

/**
 * Decodes a projected document into a model: fields present in the document are decoded normally, and missing ones
 * keep their value in [blank], as a full decode would give a missing field its default.
 */
private class ProjectedModelDeserializer<T>(
    serializer: KSerializer<T>,
    private val fields: List<OpticField<T, *>>,
    private val blank: T,
) : DeserializationStrategy<T> {
    @OptIn(ExperimentalSerializationApi::class)
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(serializer.descriptor.serialName) {
        val source = serializer.descriptor
        for (index in 0 until source.elementsCount) {
            element(source.getElementName(index), source.getElementDescriptor(index), source.getElementAnnotations(index), isOptional = true)
        }
    }

    override fun deserialize(decoder: Decoder): T = decoder.decodeStructure(descriptor) {
        var model = blank
        while (true) {
            val index = decodeElementIndex(descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            if (index == CompositeDecoder.UNKNOWN_NAME) continue
            @Suppress("UNCHECKED_CAST")
            val field = fields[index] as OpticField<T, Any?>
            model = field.set(model, decodeSerializableElement(descriptor, index, field.serializer))
        }
        model
    }
}
