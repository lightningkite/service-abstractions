package com.lightningkite.services.database.processor

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.impl.KotlinSymbolProcessing.ExitCode
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * KSP 2.3.13 sometimes fails to resolve classes from library jars when KSP tasks overlap (google/ksp#3286).  Leaving
 * the declarations out has the same effect every time.
 */
class UnresolvedTypeTest {
    private val dir = kotlin.io.path.createTempDirectory("unresolved-type-test").toFile()
    private val errors = ArrayList<String>()

    private val annotations = """
        package com.lightningkite.services.data
        annotation class Queryable
    """.trimIndent()

    private val item = """
        package test
        import com.lightningkite.services.data.Queryable
        @Queryable
        data class Item(val name: String) { companion object }
    """.trimIndent()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun source(name: String, content: String, sourceSet: String = "main") {
        dir.resolve("src/$sourceSet/kotlin/$name").apply { parentFile.mkdirs() }.writeText(content)
    }

    /** [output] is the task's folder in build/generated/ksp, which is how the processor tells the tasks apart. */
    private fun runKsp(output: String = "main", library: File? = null) {
        val generated = dir.resolve("build/generated/ksp/$output")
        val config = KSPJvmConfig.Builder().apply {
            moduleName = "test"
            sourceRoots = listOf(dir.resolve("src"))
            projectBaseDir = dir
            outputBaseDir = generated
            cachesDir = dir.resolve("build/kspCaches")
            classOutputDir = generated.resolve("classes")
            kotlinOutputDir = generated.resolve("kotlin")
            javaOutputDir = generated.resolve("java")
            resourceOutputDir = generated.resolve("resources")
            languageVersion = "2.3"
            apiVersion = "2.3"
            jvmTarget = "17"
            libraries = listOfNotNull(library)
            jdkHome = File(System.getProperty("java.home"))
        }.build()
        val logger = object : KSPLogger {
            override fun logging(message: String, symbol: KSNode?) = Unit
            override fun info(message: String, symbol: KSNode?) = Unit
            override fun warn(message: String, symbol: KSNode?) = Unit
            override fun error(message: String, symbol: KSNode?) { errors += message }
            override fun exception(e: Throwable) { errors += e.stackTraceToString() }
        }
        val exitCode = KotlinSymbolProcessing(config, listOf(MyProvider()), logger).execute()
        assertEquals(ExitCode.OK, exitCode, errors.joinToString("\n"))
    }

    private fun assertFailsAt(place: String, output: String = "main") {
        val message = assertFailsWith<IllegalStateException> { runKsp(output) }.message!!
        assertTrue("KSP could not resolve" in message && place in message, message)
    }

    private fun generatedFields() =
        dir.resolve("build").walkTopDown().filter { it.name.startsWith("ModelFields") }.toList()

    @Test
    fun generatesFieldsWhenEverythingResolves() {
        source("Queryable.kt", annotations)
        source("Item.kt", item)
        runKsp()
        assertTrue("Item.Companion.name" in generatedFields().single().readText())
    }

    @Test
    fun generatesNothingWithoutModels() {
        source("Plain.kt", "package test\n@Deprecated(\"\") class Plain")
        runKsp()
        assertTrue(generatedFields().isEmpty())
    }

    @Test
    fun failsWhenQueryableDoesNotResolve() {
        source("Item.kt", item)
        assertFailsAt("Item.kt:3")
    }

    @Test
    fun failsWhenAFieldTypeDoesNotResolve() {
        source("Queryable.kt", annotations)
        source("Item.kt", item.replace("String", "Missing"))
        assertFailsAt("Item.kt:4")
    }

    @Test
    fun failsWhenASharedPropertyTypeOfASealedInterfaceDoesNotResolve() {
        source("Queryable.kt", annotations)
        source("Serializable.kt", "package kotlinx.serialization\nannotation class Serializable")
        source(
            "Shape.kt",
            """
            package test
            import com.lightningkite.services.data.Queryable
            @Queryable
            sealed interface Shape { val color: Missing; companion object }
            @kotlinx.serialization.Serializable
            data class Circle(override val color: Missing) : Shape
            """.trimIndent()
        )
        assertFailsAt("Shape.kt:4")
    }

    @Test
    fun ignoresAnUnresolvedAnnotationThatDoesNotAffectTheOutput() {
        source("Queryable.kt", annotations)
        source("Item.kt", item.replace("val name", "@property:Missing val name"))
        runKsp()
        assertTrue("Item.Companion.name" in generatedFields().single().readText())
    }

    @Test
    fun ignoresUnresolvedSerializableOnClassesThatAreNotVariants() {
        source("Queryable.kt", annotations)
        source("Item.kt", item)
        source("Dto.kt", "package test\n@kotlinx.serialization.Serializable\n@kotlinx.serialization.SerialName(\"x\") data class Dto(val a: Int)")
        runKsp()
        assertTrue("Item.Companion.name" in generatedFields().single().readText())
    }

    private fun shape(circle: String) = """
        package test
        import com.lightningkite.services.data.Queryable
        @Queryable
        sealed interface Shape { val color: String; companion object }
        $circle
    """.trimIndent()

    @Test
    fun failsWhenSerializableOnAVariantDoesNotResolve() {
        source("Queryable.kt", annotations)
        source("Shape.kt", shape("@kotlinx.serialization.Serializable data class Circle(override val color: String) : Shape"))
        assertFailsAt("Shape.kt:5")
    }

    @Test
    fun failsWhenSerialNameOnAVariantDoesNotResolve() {
        source("Queryable.kt", annotations)
        source("Shape.kt", shape("@Queryable @kotlinx.serialization.SerialName(\"c\") data class Circle(override val color: String) : Shape"))
        assertFailsAt("Shape.kt:5")
    }

    @Test
    fun failsWhenOnlyTheVariantsTypeDoesNotResolve() {
        source("Queryable.kt", annotations)
        source("Serializable.kt", "package kotlinx.serialization\nannotation class Serializable")
        source("Shape.kt", shape("@kotlinx.serialization.Serializable data class Circle(override val color: Missing) : Shape"))
        assertFailsAt("Shape.kt:5")
    }

    @Test
    fun saysWhatFailedWhenItIsALibraryProperty() {
        val library = dir.resolve("library")
        val shape = LibraryShape::class.java.name.replace('.', '/') + ".class"
        library.resolve(shape).apply { parentFile.mkdirs() }
            .writeBytes(LibraryShape::class.java.classLoader.getResource(shape)!!.readBytes())
        source("Queryable.kt", annotations)
        source(
            "Shape.kt",
            """
            package test
            import com.lightningkite.services.data.Queryable
            @Queryable
            sealed interface Shape : com.lightningkite.services.database.processor.LibraryShape { companion object }
            @Queryable data class Circle(override val color: Int) : Shape
            """.trimIndent()
        )
        val message = assertFailsWith<IllegalStateException> { runKsp(library = library) }.message!!
        assertTrue("KSP could not resolve" in message, message)
    }

    @Test
    fun multiplatformMetadataTaskFailsWhenQueryableDoesNotResolve() {
        source("Item.kt", item, sourceSet = "commonMain")
        assertFailsAt("Item.kt:3", output = "metadata/commonMain")
    }

    @Test
    fun multiplatformTargetTaskIgnoresUnresolvedQueryable() {
        source("Item.kt", item, sourceSet = "commonMain")
        runKsp(output = "jvm/jvmMain")
        assertTrue(generatedFields().isEmpty())
    }
}

/** Given to KSP as a library that lacks [LibraryColor]. */
interface LibraryShape {
    val color: LibraryColor
}

class LibraryColor
