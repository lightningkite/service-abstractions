@file:Suppress("UNCHECKED_CAST")

package com.lightningkite.services.database.test

import com.lightningkite.services.data.IndexUniqueness
import com.lightningkite.services.database.*
import com.lightningkite.services.database.optics.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlin.test.*
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Models defined only at runtime, as [VirtualStruct]s with no compiled class behind them, stored and queried through
 * [Database] and [Table].
 */
abstract class VirtualModelTests {

    abstract val database: Database

    private val registry = SerializationRegistry(EmptySerializersModule())

    // VirtualEnum is also a KSerializer, so a plain register(enum) resolves to register(KSerializer), which returns
    // Unit and leaves it out of registry.virtualTypes.  The type argument picks the VirtualType overload.
    private val statusEnum = registry.register<VirtualEnum>(
        VirtualEnum(
            serialName = "virtualtest.CustomerStatus",
            annotations = listOf(),
            options = listOf(
                VirtualEnumOption("Active", listOf(), 0),
                VirtualEnumOption("Paused", listOf(), 1),
                VirtualEnumOption("Archived", listOf(), 2),
            ),
        )
    )

    private val streetField = VirtualField(0, "street", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
    private val cityField = VirtualField(1, "city", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
    private val address = registry.register(
        VirtualStruct("virtualtest.Address", listOf(), listOf(streetField, cityField), listOf())
    ).let { registry["virtualtest.Address", arrayOf()] as VirtualStruct.Concrete }

    private val idField = VirtualField(
        0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false),
        optional = true, annotations = listOf(), defaultCode = "Uuid.random()",
    )
    private val nameField = VirtualField(
        1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false,
        annotations = listOf(
            SerializableAnnotation(
                "com.lightningkite.services.data.Index",
                mapOf(
                    "unique" to SerializableAnnotationValue(IndexUniqueness.NotUnique),
                    "name" to SerializableAnnotationValue(""),
                ),
            )
        ),
    )
    private val emailField = VirtualField(
        2, "email", VirtualTypeReference("kotlin.String", listOf(), true), optional = true,
        annotations = listOf(
            SerializableAnnotation(
                "com.lightningkite.services.data.Index",
                mapOf(
                    "unique" to SerializableAnnotationValue(IndexUniqueness.UniqueNullSparse),
                    "name" to SerializableAnnotationValue(""),
                ),
            )
        ),
        defaultJson = "null",
    )
    private val ageField = VirtualField(3, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf())
    private val tagsField = VirtualField(
        4, "tags",
        VirtualTypeReference("kotlin.collections.ArrayList", listOf(VirtualTypeReference("kotlin.String", listOf(), false)), false),
        optional = true, annotations = listOf(), defaultJson = "[]",
    )
    private val statusField = VirtualField(5, "status", VirtualTypeReference("virtualtest.CustomerStatus", listOf(), false), optional = false, annotations = listOf())
    private val addressField = VirtualField(
        6, "address", VirtualTypeReference("virtualtest.Address", listOf(), true),
        optional = true, annotations = listOf(), defaultJson = "null",
    )
    private val createdAtField = VirtualField(
        7, "createdAt", VirtualTypeReference("kotlin.time.Instant", listOf(), false),
        optional = true, annotations = listOf(), defaultCode = "now()",
    )
    private val customer = registry.register(
        VirtualStruct(
            serialName = "virtualtest.Customer",
            annotations = listOf(),
            fields = listOf(idField, nameField, emailField, ageField, tagsField, statusField, addressField, createdAtField),
            parameters = listOf(),
        )
    ).let { registry["virtualtest.Customer", arrayOf()] as VirtualStruct.Concrete }

    private val orderIdField = VirtualField(
        0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false),
        optional = true, annotations = listOf(), defaultCode = "Uuid.random()",
    )
    private val orderCustomerField = VirtualField(
        1, "customer", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false,
        annotations = listOf(
            SerializableAnnotation(
                "com.lightningkite.services.data.References",
                mapOf(
                    "references" to SerializableAnnotationValue.ClassValue("virtualtest.Customer"),
                    "reverseName" to SerializableAnnotationValue(""),
                ),
            )
        ),
    )
    private val orderTotalField = VirtualField(2, "total", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf())
    private val order = registry.register(
        VirtualStruct("virtualtest.Order", listOf(), listOf(orderIdField, orderCustomerField, orderTotalField), listOf())
    ).let { registry["virtualtest.Order", arrayOf()] as VirtualStruct.Concrete }

    private val id = customer.fields[idField.index]
    private val name = customer.fields[nameField.index]
    private val email = customer.fields[emailField.index]
    private val age = customer.fields[ageField.index]
    private val tags = customer.fields[tagsField.index]
    private val status = customer.fields[statusField.index]
    private val addressOptic = customer.fields[addressField.index]
    private val city = address.fields[cityField.index]

    // Databases keep instants at millisecond (Mongo) or microsecond (Postgres) precision.
    private val createdAt = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private val alice = customer(
        mapOf(
            nameField to "Alice", emailField to "alice@example.com", ageField to 30, tagsField to listOf("vip", "early"),
            statusField to VirtualEnumValue(statusEnum, 0),
            addressField to address(mapOf(streetField to "1 Main St", cityField to "Springfield")),
            createdAtField to createdAt,
        )
    )
    private val bob = customer(
        mapOf(
            nameField to "Bob", ageField to 45, statusField to VirtualEnumValue(statusEnum, 1), createdAtField to createdAt,
        )
    )
    private val carol = customer(
        mapOf(
            nameField to "Carol", emailField to "carol@example.com", ageField to 22, tagsField to listOf("vip"),
            statusField to VirtualEnumValue(statusEnum, 2),
            addressField to address(mapOf(streetField to "2 Elm St", cityField to "Shelbyville")),
            createdAtField to createdAt,
        )
    )

    private suspend fun Table<VirtualInstance>.names(condition: Condition<VirtualInstance>): Set<Any?> =
        find(condition).toList().map { it.values[nameField.index] }.toSet()

    @Test
    fun insertGetFindCountDelete() = runTest {
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualCrud"))
        table.deleteManyIgnoringOld(Condition.Always)

        table.insert(listOf(alice, bob))

        assertEquals(alice, table.find(id.mapCondition(Condition.Equal(alice._id))).toList().single())
        assertEquals(setOf(alice, bob), table.find(Condition.Always).toList().toSet())
        assertEquals(2, table.count(Condition.Always))
        assertEquals(alice, table.deleteOne(id.mapCondition(Condition.Equal(alice._id))))
        assertEquals(listOf(bob), table.find(Condition.Always).toList())

        val stored = table.find(Condition.Always).toList().single()
        assertEquals(stored, Json.decodeFromString(customer, Json.encodeToString(customer, stored)))
    }

    @Test
    fun foreignKeyReference() = runTest {
        val customers = database.prepare(DatabaseTableDefinition(customer, "VirtualFkCustomers"))
        val orders = database.prepare(DatabaseTableDefinition(order, "VirtualFkOrders"))
        customers.deleteManyIgnoringOld(Condition.Always)
        orders.deleteManyIgnoringOld(Condition.Always)
        customers.insert(listOf(alice, bob))
        orders.insert(
            listOf(
                order(mapOf(orderCustomerField to alice._id, orderTotalField to 10)),
                order(mapOf(orderCustomerField to alice._id, orderTotalField to 20)),
                order(mapOf(orderCustomerField to bob._id, orderTotalField to 5)),
            )
        )

        val references = order.fields[orderCustomerField.index].serializableAnnotations.single()
        assertEquals("com.lightningkite.services.data.References", references.fqn)
        val aliceOrders = orders.find(order.fields[orderCustomerField.index].mapCondition(Condition.Equal(alice._id))).toList()
        assertEquals(setOf(10, 20), aliceOrders.map { it.values[orderTotalField.index] }.toSet())
    }

    @Test
    fun conditionsBuiltInCode() = runTest {
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualConditions"))
        table.deleteManyIgnoringOld(Condition.Always)
        table.insert(listOf(alice, bob, carol))

        assertEquals(setOf<Any?>("Bob"), table.names(name.mapCondition(Condition.Equal("Bob"))))
        assertEquals(setOf<Any?>("Alice", "Bob"), table.names(age.mapCondition(Condition.GreaterThan(25) as Condition<Any?>)))
        assertEquals(setOf<Any?>("Bob", "Carol"), table.names(age.mapCondition(Condition.Inside(setOf<Any?>(22, 45)))))
        assertEquals(
            setOf<Any?>("Carol"),
            table.names(name.mapCondition(Condition.StringContains("AR", ignoreCase = true) as Condition<Any?>))
        )
        assertEquals(setOf<Any?>("Bob"), table.names(email.mapCondition(Condition.Equal(null))))
        assertEquals(
            setOf<Any?>("Carol"),
            table.names(email.mapCondition(Condition.IfNotNull(Condition.StringContains("carol")) as Condition<Any?>))
        )
        assertEquals(
            setOf<Any?>("Alice"),
            table.names(addressOptic.mapCondition(Condition.IfNotNull(city.mapCondition(Condition.Equal("Springfield"))) as Condition<Any?>))
        )
        assertEquals(
            setOf<Any?>("Alice", "Carol"),
            table.names(tags.mapCondition(Condition.CollectionAnyElements<List<String>, String>(Condition.Equal("vip")) as Condition<Any?>))
        )
        // A value built separately from the one stored, as a caller decoding user input would have.
        assertEquals(setOf<Any?>("Bob"), table.names(status.mapCondition(Condition.Equal(VirtualEnumValue(statusEnum, 1)))))
        assertEquals(
            setOf<Any?>("Alice"),
            table.names(
                Condition.And(
                    listOf(
                        age.mapCondition(Condition.GreaterThan(25) as Condition<Any?>),
                        status.mapCondition(Condition.Equal(VirtualEnumValue(statusEnum, 0))),
                    )
                )
            )
        )
        assertEquals(
            setOf<Any?>("Alice", "Bob", "Carol"),
            table.names(
                Condition.Or(
                    listOf(
                        name.mapCondition(Condition.Equal("Bob")),
                        tags.mapCondition(Condition.CollectionAnyElements<List<String>, String>(Condition.Equal("vip")) as Condition<Any?>),
                    )
                )
            )
        )
    }

    @Test
    fun conditionsAndQueriesFromJson() = runTest {
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualJsonConditions"))
        table.deleteManyIgnoringOld(Condition.Always)
        table.insert(listOf(alice, bob, carol))
        val conditionSerializer = Condition.serializer(customer)

        assertEquals(
            setOf<Any?>("Alice"),
            table.names(Json.decodeFromString(conditionSerializer, """{"And":[{"age":{"GreaterThan":25}},{"status":{"Equal":"Active"}}]}"""))
        )
        assertEquals(
            setOf<Any?>("Carol"),
            table.names(Json.decodeFromString(conditionSerializer, """{"address":{"IfNotNull":{"city":{"Equal":"Shelbyville"}}}}"""))
        )
        assertEquals(
            setOf<Any?>("Alice", "Carol"),
            table.names(Json.decodeFromString(conditionSerializer, """{"tags":{"ListAnyElements":{"Equal":"vip"}}}"""))
        )
        assertEquals(setOf<Any?>("Bob"), table.names(Json.decodeFromString(conditionSerializer, """{"email":{"Equal":null}}""")))
        assertEquals(
            setOf<Any?>("Bob", "Carol"),
            table.names(Json.decodeFromString(conditionSerializer, """{"name":{"Inside":["Bob","Carol","Dave"]}}"""))
        )
        assertEquals(
            setOf<Any?>("Carol"),
            table.names(Json.decodeFromString(conditionSerializer, """{"name":{"StringContains":{"value":"ar","ignoreCase":true}}}"""))
        )

        val query = Json.decodeFromString(Query.serializer(customer), """{"orderBy":["-age"],"skip":1,"limit":1}""")
        assertEquals(listOf<Any?>("Alice"), table.query(query).toList().map { it.values[nameField.index] })
        val roundTripped = Json.decodeFromString(Query.serializer(customer), Json.encodeToString(Query.serializer(customer), query))
        assertEquals(query, roundTripped)
    }

    @Test
    fun modifications() = runTest {
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualModifications"))
        table.deleteManyIgnoringOld(Condition.Always)
        table.insert(listOf(alice, bob))
        val isAlice = id.mapCondition(Condition.Equal(alice._id))

        table.updateOne(isAlice, name.mapModification(Modification.Assign("Alicia")))
        table.updateOne(isAlice, age.mapModification(Modification.Increment(1) as Modification<Any?>))
        table.updateOne(isAlice, tags.mapModification(Modification.ListAppend(listOf("loyal")) as Modification<Any?>))
        table.updateOne(
            isAlice,
            addressOptic.mapModification(Modification.IfNotNull(city.mapModification(Modification.Assign("Capital City"))) as Modification<Any?>)
        )
        table.updateOne(isAlice, Json.decodeFromString(Modification.serializer(customer), """{"age":{"Increment":2}}"""))

        val updated = table.find(isAlice).toList().single()
        assertEquals("Alicia", updated.values[nameField.index])
        assertEquals(33, updated.values[ageField.index])
        assertEquals(listOf("vip", "early", "loyal"), updated.values[tagsField.index])
        assertEquals(listOf<Any?>("1 Main St", "Capital City"), (updated.values[addressField.index] as VirtualInstance).values)
        assertEquals(bob, table.find(id.mapCondition(Condition.Equal(bob._id))).toList().single())
    }

    @Test
    fun sortAndPage() = runTest {
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualSort"))
        table.deleteManyIgnoringOld(Condition.Always)
        table.insert(listOf(alice, bob, carol))

        val byAgeDescending = listOf(SortPart(age, ascending = false))
        assertEquals(
            listOf<Any?>("Bob", "Alice", "Carol"),
            table.find(Condition.Always, orderBy = byAgeDescending).toList().map { it.values[nameField.index] }
        )
        assertEquals(
            listOf<Any?>("Alice"),
            table.find(Condition.Always, orderBy = byAgeDescending, skip = 1, limit = 1).toList().map { it.values[nameField.index] }
        )
        assertEquals(
            listOf<Any?>("Alice", "Bob", "Carol"),
            table.find(Condition.Always, orderBy = listOf(SortPart(name))).toList().map { it.values[nameField.index] }
        )
    }

    @Test
    fun uniqueIndex() = runTest {
        assertEquals(
            setOf(
                NeededIndex(listOf("name"), IndexUniqueness.NotUnique, type = "kotlin.String"),
                NeededIndex(listOf("email"), IndexUniqueness.UniqueNullSparse, type = "kotlin.String?"),
            ),
            customer.descriptor.indexes()
        )
        val table = database.prepare(DatabaseTableDefinition(customer, "VirtualUnique"))
        table.deleteManyIgnoringOld(Condition.Always)
        table.insert(listOf(alice))

        assertFailsWith<UniqueViolationException> {
            table.insert(listOf(customer(mapOf(nameField to "Imposter", emailField to "alice@example.com", ageField to 1, statusField to VirtualEnumValue(statusEnum, 0), createdAtField to createdAt))))
        }
        assertEquals(1, table.count(Condition.Always))

        table.insert(listOf(bob, customer(mapOf(nameField to "Also no email", ageField to 2, statusField to VirtualEnumValue(statusEnum, 0), createdAtField to createdAt))))
        assertEquals(3, table.count(Condition.Always))
    }

    @Test
    fun permissions() = runTest {
        val raw = database.prepare(DatabaseTableDefinition(customer, "VirtualPermissions"))
        raw.deleteManyIgnoringOld(Condition.Always)
        raw.insert(listOf(alice, bob, carol))
        val table = raw.withPermissions(
            ModelPermissions(
                create = Condition.Always,
                read = status.mapCondition(Condition.NotEqual(VirtualEnumValue(statusEnum, 2))),
                readMask = Mask(listOf(Condition.Never to email.mapModification(Modification.Assign(null)))),
                update = Condition.Always,
                updateRestrictions = UpdateRestrictions(
                    fields = listOf(UpdateRestrictions.Part(age, requires = Condition.Never, limitedTo = Condition.Always))
                ),
                delete = Condition.Never,
            )
        )
        val isAlice = id.mapCondition(Condition.Equal(alice._id))

        assertEquals(setOf<Any?>("Alice", "Bob"), table.names(Condition.Always))
        assertEquals(listOf<Any?>(null, null), table.find(Condition.Always).toList().map { it.values[emailField.index] })
        assertEquals(0, table.count(email.mapCondition(Condition.Equal("alice@example.com"))))

        assertNull(table.updateOne(isAlice, age.mapModification(Modification.Increment(1) as Modification<Any?>)).new)
        assertEquals(30, raw.find(isAlice).toList().single().values[ageField.index])

        assertEquals("Al", table.updateOne(isAlice, name.mapModification(Modification.Assign("Al"))).new?.values?.get(nameField.index))
        assertEquals("Al", raw.find(isAlice).toList().single().values[nameField.index])
    }

    // Schema evolution: the same table opened with a changed struct on the same running database, as when a user
    // edits a model while the server is up.

    @Test
    open fun addingAnOptionalFieldWithADefault() = runTest {
        val v1Id = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Name = VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(VirtualStruct("virtualtest.EvolveAdd", listOf(), listOf(v1Id, v1Name), listOf()))
        val v1 = v1Registry["virtualtest.EvolveAdd", arrayOf()] as VirtualStruct.Concrete
        val v1Table = database.prepare(DatabaseTableDefinition(v1, "VirtualEvolveAdd"))
        v1Table.deleteManyIgnoringOld(Condition.Always)
        val aliceId = Uuid.random()
        val bobId = Uuid.random()
        v1Table.insert(listOf(VirtualInstance(v1, listOf(aliceId, "Alice")), VirtualInstance(v1, listOf(bobId, "Bob"))))

        val v2Score = VirtualField(2, "score", VirtualTypeReference("kotlin.Int", listOf(), false), optional = true, annotations = listOf(), defaultJson = "7")
        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(VirtualStruct("virtualtest.EvolveAdd", listOf(), listOf(v1Id, v1Name, v2Score), listOf()))
        val v2 = v2Registry["virtualtest.EvolveAdd", arrayOf()] as VirtualStruct.Concrete
        val v2Table = database.prepare(DatabaseTableDefinition(v2, "VirtualEvolveAdd"))

        assertEquals(
            setOf(listOf<Any?>(aliceId, "Alice", 7), listOf<Any?>(bobId, "Bob", 7)),
            v2Table.find(Condition.Always).toList().map { it.values }.toSet()
        )
        v2Table.insert(listOf(VirtualInstance(v2, listOf(Uuid.random(), "Carol", 9))))
        assertEquals(setOf<Any?>("Carol"), v2Table.find(v2.fields[2].mapCondition(Condition.Equal(9))).toList().map { it.values[1] }.toSet())
    }

    @Test
    open fun addingANullableField() = runTest {
        val v1Id = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Name = VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(VirtualStruct("virtualtest.EvolveAddNullable", listOf(), listOf(v1Id, v1Name), listOf()))
        val v1 = v1Registry["virtualtest.EvolveAddNullable", arrayOf()] as VirtualStruct.Concrete
        val v1Table = database.prepare(DatabaseTableDefinition(v1, "VirtualEvolveAddNullable"))
        v1Table.deleteManyIgnoringOld(Condition.Always)
        val aliceId = Uuid.random()
        v1Table.insert(listOf(VirtualInstance(v1, listOf(aliceId, "Alice"))))

        val v2Nickname = VirtualField(2, "nickname", VirtualTypeReference("kotlin.String", listOf(), true), optional = true, annotations = listOf(), defaultJson = "null")
        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(VirtualStruct("virtualtest.EvolveAddNullable", listOf(), listOf(v1Id, v1Name, v2Nickname), listOf()))
        val v2 = v2Registry["virtualtest.EvolveAddNullable", arrayOf()] as VirtualStruct.Concrete
        val v2Table = database.prepare(DatabaseTableDefinition(v2, "VirtualEvolveAddNullable"))

        assertEquals(listOf(listOf<Any?>(aliceId, "Alice", null)), v2Table.find(Condition.Always).toList().map { it.values })
        v2Table.insert(listOf(VirtualInstance(v2, listOf(Uuid.random(), "Bob", "Bobby"))))
        assertEquals(setOf<Any?>("Bob"), v2Table.find(v2.fields[2].mapCondition(Condition.Equal("Bobby"))).toList().map { it.values[1] }.toSet())
        assertEquals(setOf<Any?>("Alice"), v2Table.find(v2.fields[2].mapCondition(Condition.Equal(null))).toList().map { it.values[1] }.toSet())
    }

    @Test
    open fun oldRowsMatchAQueryOnAnAddedFieldsDefault() = runTest {
        val v1Id = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Name = VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(VirtualStruct("virtualtest.EvolveAddQuery", listOf(), listOf(v1Id, v1Name), listOf()))
        val v1 = v1Registry["virtualtest.EvolveAddQuery", arrayOf()] as VirtualStruct.Concrete
        val v1Table = database.prepare(DatabaseTableDefinition(v1, "VirtualEvolveAddQuery"))
        v1Table.deleteManyIgnoringOld(Condition.Always)
        v1Table.insert(listOf(VirtualInstance(v1, listOf(Uuid.random(), "Alice")), VirtualInstance(v1, listOf(Uuid.random(), "Bob"))))

        val v2Score = VirtualField(2, "score", VirtualTypeReference("kotlin.Int", listOf(), false), optional = true, annotations = listOf(), defaultJson = "7")
        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(VirtualStruct("virtualtest.EvolveAddQuery", listOf(), listOf(v1Id, v1Name, v2Score), listOf()))
        val v2 = v2Registry["virtualtest.EvolveAddQuery", arrayOf()] as VirtualStruct.Concrete
        val v2Table = database.prepare(DatabaseTableDefinition(v2, "VirtualEvolveAddQuery"))

        assertEquals(
            setOf<Any?>("Alice", "Bob"),
            v2Table.find(v2.fields[2].mapCondition(Condition.Equal(7))).toList().map { it.values[1] }.toSet()
        )
    }

    @Test
    open fun removingAFieldThatRowsStillHold() = runTest {
        val v1Id = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Name = VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
        val v1Legacy = VirtualField(2, "legacy", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf())
        val v1Age = VirtualField(3, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(VirtualStruct("virtualtest.EvolveRemove", listOf(), listOf(v1Id, v1Name, v1Legacy, v1Age), listOf()))
        val v1 = v1Registry["virtualtest.EvolveRemove", arrayOf()] as VirtualStruct.Concrete
        val v1Table = database.prepare(DatabaseTableDefinition(v1, "VirtualEvolveRemove"))
        v1Table.deleteManyIgnoringOld(Condition.Always)
        val aliceId = Uuid.random()
        v1Table.insert(listOf(VirtualInstance(v1, listOf(aliceId, "Alice", "old data", 30))))

        val v2Age = VirtualField(2, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf())
        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(VirtualStruct("virtualtest.EvolveRemove", listOf(), listOf(v1Id, v1Name, v2Age), listOf()))
        val v2 = v2Registry["virtualtest.EvolveRemove", arrayOf()] as VirtualStruct.Concrete
        val v2Table = database.prepare(DatabaseTableDefinition(v2, "VirtualEvolveRemove"))

        assertEquals(listOf(listOf<Any?>(aliceId, "Alice", 30)), v2Table.find(Condition.Always).toList().map { it.values })
        val isAlice = v2.fields[0].mapCondition(Condition.Equal(aliceId))
        v2Table.updateOne(isAlice, v2.fields[2].mapModification(Modification.Increment(1) as Modification<Any?>))
        assertEquals(31, v2Table.find(isAlice).toList().single().values[2])
        val bobId = Uuid.random()
        v2Table.insert(listOf(VirtualInstance(v2, listOf(bobId, "Bob", 40))))
        assertEquals(2, v2Table.count(Condition.Always))
    }

    @Test
    open fun reorderingFields() = runTest {
        val idV = VirtualField(0, "_id", VirtualTypeReference("kotlin.uuid.Uuid", listOf(), false), optional = false, annotations = listOf())
        val v1Registry = SerializationRegistry(EmptySerializersModule())
        v1Registry.register(
            VirtualStruct(
                "virtualtest.EvolveReorder", listOf(),
                listOf(
                    idV,
                    VirtualField(1, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(2, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf()),
                ),
                listOf(),
            )
        )
        val v1 = v1Registry["virtualtest.EvolveReorder", arrayOf()] as VirtualStruct.Concrete
        val v1Table = database.prepare(DatabaseTableDefinition(v1, "VirtualEvolveReorder"))
        v1Table.deleteManyIgnoringOld(Condition.Always)
        val aliceId = Uuid.random()
        v1Table.insert(listOf(VirtualInstance(v1, listOf(aliceId, "Alice", 30))))

        val v2Registry = SerializationRegistry(EmptySerializersModule())
        v2Registry.register(
            VirtualStruct(
                "virtualtest.EvolveReorder", listOf(),
                listOf(
                    idV,
                    VirtualField(1, "age", VirtualTypeReference("kotlin.Int", listOf(), false), optional = false, annotations = listOf()),
                    VirtualField(2, "name", VirtualTypeReference("kotlin.String", listOf(), false), optional = false, annotations = listOf()),
                ),
                listOf(),
            )
        )
        val v2 = v2Registry["virtualtest.EvolveReorder", arrayOf()] as VirtualStruct.Concrete
        val v2Table = database.prepare(DatabaseTableDefinition(v2, "VirtualEvolveReorder"))

        assertEquals(listOf(listOf<Any?>(aliceId, 30, "Alice")), v2Table.find(Condition.Always).toList().map { it.values })
        assertEquals(1, v2Table.count(v2.fields[2].mapCondition(Condition.Equal("Alice"))))
    }
}
