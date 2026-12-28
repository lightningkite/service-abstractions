package com.lightningkite.services.database.test

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.database.Database
import com.lightningkite.services.database.InMemoryDatabase
import kotlin.test.Ignore
import kotlin.test.Test

class RamAggregationsTest : AggregationsTest() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamConditionTests : ConditionTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamModificationTests : ModificationTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamSealedLensTests : SealedLensTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamSealedPathTests : SealedPathTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamOperationsTests : OperationsTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamSortTest : SortTest() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamMetaTest : MetaTest() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamInlinePropertiesTest : InlinePropertiesTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())

    @Test
    fun start() {
    }
}

class RamTextSearchTests : TextSearchTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamSingleRowOperationTests : SingleRowOperationTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamIndexTests : IndexTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamReturnContractTests : ReturnContractTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamPaginationTests : PaginationTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamScaleAndBoundaryTests : ScaleAndBoundaryTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamConcurrencyTests : ConcurrencyTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}


class RamConformanceTest {
    @Test
    fun coversEverySharedSuite() {
        assertConformanceSuitesCovered(
            driver = "InMemoryDatabase",
            covered = listOf(
                "AggregationsTest",
                "ConcurrencyTests",
                "ConditionTests",
                "IndexTests",
                "InlinePropertiesTests",
                "MetaTest",
                "ModificationTests",
                "OperationsTests",
                "PaginationTests",
                "ReturnContractTests",
                "ScaleAndBoundaryTests",
                "SingleRowOperationTests",
                "SortTest",
            ),
        )
    }
}

class MetadataTest {
    @Test
    fun check() {
        println(LargeTestModel.uuid.serializer.descriptor.serialName)
        println(LargeTestModel.uuidNullable.serializer.descriptor.serialName)
    }
}
class RamMaskedPermissionsTests : MaskedPermissionsTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())
}

class RamVectorIndexTests : VectorIndexTests() {
    override val database: com.lightningkite.services.database.VectorDatabase = InMemoryDatabase("test", context = TestSettingContext())
}

class RamVirtualModelTests : VirtualModelTests() {
    override val database: Database = InMemoryDatabase("test", context = TestSettingContext())

    // InMemoryDatabase keys its tables by name and descriptor and holds live objects, not a stored form, so a changed
    // struct opens a new, empty table.  There are no old rows to evolve.
    @Ignore @Test override fun addingAnOptionalFieldWithADefault() = super.addingAnOptionalFieldWithADefault()
    @Ignore @Test override fun addingANullableField() = super.addingANullableField()
    @Ignore @Test override fun oldRowsMatchAQueryOnAnAddedFieldsDefault() = super.oldRowsMatchAQueryOnAnAddedFieldsDefault()
    @Ignore @Test override fun removingAFieldThatRowsStillHold() = super.removingAFieldThatRowsStillHold()
    @Ignore @Test override fun reorderingFields() = super.reorderingFields()
}
