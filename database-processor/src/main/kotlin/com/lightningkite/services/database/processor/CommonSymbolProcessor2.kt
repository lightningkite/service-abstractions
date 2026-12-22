package com.lightningkite.services.database.processor

import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSFile
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.io.Writer
import java.security.MessageDigest

abstract class CommonSymbolProcessor2(
    private val myCodeGenerator: CodeGenerator,
    val myId: String,
    val version: Int = 0,
    private val singleTarget: Boolean,
) : SymbolProcessor {
    lateinit var log: Appendable
    abstract fun process2(resolver: Resolver, files: Set<KSFile>)
    abstract fun interestedIn(resolver: Resolver): Set<KSFile>

    /** Throws if something that decides what to generate did not resolve.  Not called for tasks that generate nothing. */
    protected open fun requireResolved(files: Sequence<KSFile>) {}

    private lateinit var fileCreator: (dependencies: Dependencies, packageName: String, fileName: String, extensionName: String) -> Writer

    private var invoked = false
    final override fun process(resolver: Resolver): List<KSAnnotated> {
        if (invoked) return listOf()
        invoked = true

        val log = myCodeGenerator.createNewFile(
            Dependencies.ALL_FILES,
            fileName = "$myId-log",
            extensionName = "txt",
            packageName = "com.lightningkite.lightningserver"
        ).writer()
        this.log = log

        myCodeGenerator.createNewFile(
            Dependencies.ALL_FILES,
            fileName = "$myId",
            extensionName = "txt",
            packageName = "com.lightningkite.lightningserver"
        ).writer().use {
            it.appendLine("All reported files below")
            resolver.getAllFiles().forEach { f -> it.appendLine(f.filePath) }
        }
        val outSample = myCodeGenerator.generatedFile.first().absoluteFile
        val projectFolder = generateSequence(outSample) { it.parentFile!! }
            .first { it.name == "build" }
            .parentFile!!
        val flavor = outSample.path.split(File.separatorChar)
            .dropWhile { it != "ksp" }
            .drop(2)
            .first()
            .let {
                if (it.contains("test", true)) "Test"
                else "Main"
            }
        // Within the project, not anywhere in the absolute path: a JVM project checked out under .../src/common-api
        // is not a common source set.
        val commonSourceSet = projectFolder.resolve("src/common$flavor")
        val commonFiles = resolver.getAllFiles().filter { File(it.filePath).startsWith(commonSourceSet) }
        val common = commonFiles.any()

        val interestedIn = interestedIn(object : Resolver by resolver {
            override fun getAllFiles(): Sequence<KSFile> = if (common) commonFiles else resolver.getAllFiles()
        })

        try {
            val metaFolder = projectFolder.resolve("build/lightningserver/cache")
            val outFolder = projectFolder.resolve("build/generated/ksp/common/common$flavor/kotlin")
            metaFolder.mkdirs()
            outFolder.mkdirs()

            // Only commonMain's own (metadata) KSP task fills the shared commonMain folder.  Every target's KSP task
            // runs this processor too, and some see none of commonMain's models (an empty input hash), so letting them
            // write would empty the folder under whatever is compiling it.  commonTest has no metadata task, so its
            // targets still write.  A single-target module has no metadata task, so its one target writes instead.
            // Consumers must therefore make their other KSP and compile tasks depend on kspCommonMainKotlinMetadata:
            // see "Build Setup" in docs/database-query-dsl.md.
            val target = outSample.path.split(File.separatorChar).dropWhile { it != "ksp" }.drop(1).first()
            if (common && flavor == "Main" && target != "metadata" && !singleTarget) {
                requireGeneratedByMetadataTask(
                    version = version,
                    dependencies = interestedIn.asSequence().map { File(it.filePath) },
                    lockFile = metaFolder.resolve("$myId-commonMain.lock"),
                )
                return listOf()
            }
            requireResolved(if (common) commonFiles else resolver.getAllFiles())

            if (common) {
                // DO NOT route the real generated output through myCodeGenerator.createNewFile -
                // this is a deliberate deviation from the normal KSP pattern, not an oversight.
                // Every consumer of this processor (database, database-test, ai, ai-bedrock,
                // ai-embedded, database-shared, embedding, embedding-bedrock, voiceagent - see
                // their build.gradle.kts) manually registers ONE shared folder,
                // build/generated/ksp/common/common$flavor/kotlin, as a commonMain/commonTest
                // srcDir, specifically because KSP has no built-in notion of "one output shared
                // across every target's KSP task." myCodeGenerator.createNewFile instead writes
                // into *this task's own per-target* generated folder (e.g. jvmMain's) - which
                // Gradle compiles *alongside* that manually-registered shared folder. Writing the
                // real declarations to both would be a duplicate-declaration compile error on
                // every single target. The real content is written below via `this.file(...)`
                // into the shared folder instead (see fileCreator + processFiles/syncInto).
                //
                // What we register here is a separate, harmless side-output whose only purpose is
                // to give KSP's own incremental engine a genuine dependency edge from these real
                // input files, as a second line of defense alongside the content hash in
                // checksum() below - it is never read back and carries no generated code.
                myCodeGenerator.createNewFile(
                    Dependencies(false, *interestedIn.toTypedArray()),
                    fileName = "$myId-common$flavor-dependencies",
                    extensionName = "txt",
                    packageName = "com.lightningkite.lightningserver"
                ).writer().use {
                    it.write("Tracked for KSP incremental invalidation only; the actual cache gate is checksum() below.")
                }

                processFiles(
                    version = version,
                    dependencies = interestedIn.asSequence().map { it.filePath.let(::File) },
                    // Keyed by flavor as well as processor: main and test generate from different
                    // sources into different folders, so sharing one hash file made each run see the
                    // other flavor's hash, miss the cache, and regenerate on every build.
                    lockFile = metaFolder.resolve("$myId-common$flavor.lock"),
                    destinationFolder = outFolder.resolve(myId).also { it.mkdirs() },
                    action = {
                        fileCreator = label@{ _, packageName, fileName, extensionName ->
                            val packagePath =
                                packageName.split('.').filter { it.isNotBlank() }.joinToString("") { "$it/" }
                            this.file("${packagePath}$fileName.$extensionName")
                        }
                        process2(resolver, interestedIn)
                    }
                )
            } else {
                myCodeGenerator.createNewFile(
                    Dependencies.ALL_FILES,
                    fileName = "$myId.analyzed",
                    extensionName = "txt",
                    packageName = "com.lightningkite.lightningserver"
                ).writer().use {
                    it.appendLine("Analyzed files below")
                    interestedIn.forEach { f -> it.appendLine(f.filePath) }
                }
                fileCreator = label@{ dependencies, packageName, fileName, extensionName ->
                    myCodeGenerator.createNewFile(
                        dependencies,
                        packageName,
                        fileName,
                        extensionName
                    ).bufferedWriter()
                }
                process2(resolver, interestedIn)
            }
        } finally {
            log.close()
        }

        return listOf()
    }

    fun createNewFile(
        dependencies: Dependencies,
        packageName: String,
        fileName: String,
        extensionName: String = "kt",
    ): Writer {
        return fileCreator(dependencies, packageName, fileName, extensionName)
    }
}


// A real content hash, not the additive character-code sum this replaced: that sum was
// order-insensitive, so a same-line-count field reorder (same characters, different order)
// produced an identical value and silently defeated cache invalidation below. SHA-256 over
// the file bytes in a fixed (path-sorted) order changes on any content or ordering change.
fun Sequence<File>.checksum(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    sortedBy { it.absolutePath }.forEach { digest.update(it.readBytes()) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun inputHash(version: Int, dependencies: Sequence<File>): String = dependencies.checksum() + ":" + version

/**
 * Called by a target's KSP task, which leaves commonMain's output to kspCommonMainKotlinMetadata.  Without this, a
 * build that never runs that task has an empty generated folder and no hint why.
 */
fun requireGeneratedByMetadataTask(version: Int, dependencies: Sequence<File>, lockFile: File) {
    // A task that sees none of commonMain's models can't tell whether anything should have been generated.
    if (dependencies.none()) return
    val generatedFrom = lockFile.takeIf { it.exists() }?.readText()
    if (generatedFrom == inputHash(version, dependencies)) return
    throw IllegalStateException(
        """
        The generated sources for commonMain are ${if (generatedFrom == null) "missing" else "out of date"}.
        In a multiplatform module only kspCommonMainKotlinMetadata writes them, and it has not run for the current sources.
        Add the processor to the kspCommonMainMetadata configuration, and make everything else wait for that task:

            tasks.matching { (it.name.startsWith("ksp") || it.name.startsWith("compile")) && it.name != "kspCommonMainKotlinMetadata" }
                .configureEach { dependsOn("kspCommonMainKotlinMetadata") }

        A module with a single target has no such task; set ksp { arg("lightningdb.singleTarget", "true") } instead.

        Full setup: "Build Setup" in service-abstractions/docs/database-query-dsl.md.
        """.trimIndent()
    )
}

interface FileGenerator {
    fun file(name: String): Writer
}

fun processFiles(
    version: Int,
    dependencies: Sequence<File>,
    lockFile: File,
    destinationFolder: File,
    action: FileGenerator.() -> Unit,
) {
    lockFile.parentFile.mkdirs()
    File(lockFile.absolutePath + ".dependencies").writeText(dependencies.joinToString("\n"))
    val hash = inputHash(version, dependencies)

    // commonMain has a single writer (see the target check in process), but commonTest is written by every
    // target's test KSP task, so the lock is what makes exactly one of them generate while the rest fall
    // through to the up-to-date check below. Readers are safe
    // because the live output folder is never emptied and files are replaced atomically — see
    // [syncInto]. The wait is generous because a large project can queue up a lot of tasks here.
    val runningFile = File(lockFile.absolutePath + ".running")
    var count = 0
    while (!runningFile.createNewFile() && count++ < 600) {
        Thread.sleep(100)
    }
    if (count >= 600) throw IllegalStateException(
        "Timed out waiting for $runningFile. If no build is running, delete it."
    )
    try {
        val hashFromFile = lockFile.takeIf { it.exists() }?.readText()
        val outputsFile = File(lockFile.absolutePath + ".outputs")
        val previousOutputs = outputsFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }.orEmpty()
        // Up to date when the inputs are unchanged and everything previously produced is still there.
        // The recorded list is what makes this work for a module that legitimately generates nothing:
        // asking the folder whether it holds files would say "no" forever and regenerate every run.
        if (hash == hashFromFile && previousOutputs.all { destinationFolder.resolve(it).exists() }) return

        // Generate to the side, then move only what actually changed into place. Rewriting the
        // destination directly would briefly empty a source root the IDE is indexing, breaking
        // resolution in the common source set every time this runs.
        println("Regenerating $destinationFolder (hash $hashFromFile -> $hash)")
        // Staged beside the lock file rather than beside the destination: the destination lives
        // inside a Kotlin source root, and a folder of .kt files there would be compiled too,
        // producing duplicate declarations. The lock file name already distinguishes the flavor.
        val staging = lockFile.parentFile.resolve(lockFile.nameWithoutExtension + ".staging")
        staging.deleteRecursively()
        staging.mkdirs()
        val written: Set<String>
        try {
            action(object : FileGenerator {
                override fun file(name: String): Writer {
                    return staging.resolve(name).also {
                        it.parentFile.mkdirs()
                    }.bufferedWriter()
                }
            })
            written = staging.syncInto(destinationFolder)
        } finally {
            staging.deleteRecursively()
        }
        // Recorded only once the output is actually valid. Writing it up front meant a failed run
        // left an empty folder marked current, so every later build skipped regenerating it.
        outputsFile.writeText(written.joinToString("\n"))
        lockFile.writeText(hash)
    } finally {
        runningFile.delete()
    }
}

/**
 * Makes [destination] match this folder, rewriting only files whose contents differ and removing
 * only files that are no longer generated. Untouched files keep their identity, so anything
 * watching the folder — the IDE especially — sees a stable set of sources.
 *
 * Returns the destination-relative paths that now make up the generated output.
 */
private fun File.syncInto(destination: File): Set<String> {
    destination.mkdirs()
    val generated = walkTopDown().filter { it.isFile }.map { it.relativeTo(this).path }.toSet()
    for (relative in generated) {
        val from = resolve(relative)
        val to = destination.resolve(relative)
        if (to.exists() && to.readText() == from.readText()) continue
        to.parentFile.mkdirs()
        // Land the content on a temp file beside the target, then rename it into place. Rename is
        // atomic within a filesystem, so a compiler or IDE reading this source root while another
        // target's KSP task regenerates sees either the old file or the new one, never a partial
        // one. The temp name is not a .kt file, so it is never itself compiled.
        val temp = File(to.absolutePath + ".tmp")
        from.copyTo(temp, overwrite = true)
        Files.move(temp.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }
    destination.walkTopDown()
        .filter { it.isFile && it.relativeTo(destination).path !in generated }
        .toList()
        .forEach { it.delete() }
    return generated
}
