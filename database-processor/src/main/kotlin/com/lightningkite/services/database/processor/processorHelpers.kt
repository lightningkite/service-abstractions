package com.lightningkite.services.database.processor

import com.google.devtools.ksp.symbol.*
import java.util.*
import kotlin.math.min

data class ResolvedAnnotation(
    val type: KSClassDeclaration,
    val arguments: Map<String, Any?>,
)

fun KSTypeReference.tryResolve(): KSType? = try {
    resolve()
} catch (e: Exception) {
    null
}

val KSDeclaration.importSafeName: String
    get() = when (packageName.asString()) {
        // Exposed's DSL package was renamed org.jetbrains.exposed.sql -> org.jetbrains.exposed.v1.core in 1.0.
        "kotlin", "kotlin.collection", "com.lightningkite.services.database.processor", "org.jetbrains.exposed.v1.core" -> this.simpleName.asString()
        else -> this.qualifiedName!!.asString()
    }

fun KSDeclaration.safeLocalReference(): String =
    qualifiedName!!.asString().split('.').dropWhile { it.firstOrNull()?.isLowerCase() == true }.joinToString(".")

/** For types the generated code depends on: working around one that does not resolve would silently leave things out. */
internal fun KSTypeReference.resolveOrFail(): KSType {
    val type = resolve()
    check(!type.isError) {
        // An unresolved reference often has no location of its own, and nothing in a library has one.
        val place = generateSequence<KSNode>(this) { it.parent }.firstNotNullOfOrNull { it.location as? FileLocation }
            ?.let { "at ${it.filePath}:${it.lineNumber}" }
            ?: "in a library"
        "KSP could not resolve $this $place, which the generated fields depend on. " +
            "Either nothing in this module or its dependencies declares it, or KSP 2.3.13 lost a library because KSP " +
            "tasks ran at the same time (https://github.com/google/ksp/issues/3286): use another version, such as 2.3.12, " +
            "or build with --max-workers=1."
    }
    return type
}

fun KSTypeReference.toKotlin(annotations: Sequence<KSAnnotation>? = null): String =
    this.resolveOrFail().toKotlin(annotations ?: sequenceOf())

fun KSType.toKotlin(annotations: Sequence<KSAnnotation> = this.annotations): String {
    (this.declaration as? KSTypeParameter)?.let { return it.name.asString() + if (isMarkedNullable) "?" else "" }

    val annotationString = annotations.joinToString(" ") {
        it.toString()
    }.let { if (it.isBlank()) "" else "$it " }

    return annotationString + (declaration.safeLocalReference() + if (arguments.isNotEmpty()) {
        arguments.joinToString(", ", "<", ">") { it.type?.toKotlin() ?: "*" }
    } else "") + if (isMarkedNullable) "?" else ""
}

fun KSType.toKotlinSerializer(contextualTypes: List<KSDeclaration>): String {
    val allAnnos = this.annotations.asSequence() + generateSequence((this as? KSTypeAlias)?.type?.tryResolve()) {
        (it as? KSTypeAlias)?.type?.tryResolve()
    }.flatMap { it.annotations }
    return run {
        if (allAnnos.any { it.resolve().type.qualifiedName?.asString() == "kotlinx.serialization.Contextual" }) return@run "ContextualSerializer(${
            this.makeNotNullable().toKotlin(sequenceOf())
        }::class)"
        if (this.declaration in contextualTypes) return@run "ContextualSerializer(${
            this.makeNotNullable().toKotlin(sequenceOf())
        }::class)"
        if ((this.declaration as? KSTypeAlias)?.type?.tryResolve()?.declaration in contextualTypes) return@run "ContextualSerializer(${
            this.makeNotNullable().toKotlin(sequenceOf())
        }::class)"
        val typeArgsAndEnding =
            arguments.joinToString(", ", "(", ")") { it.type?.resolve()?.toKotlinSerializer(contextualTypes) ?: "*" }
        when (this.declaration.qualifiedName?.asString()) {
            "kotlin.collections.List" -> return@run "ListSerializer$typeArgsAndEnding"
            "kotlin.collections.Set" -> return@run "SetSerializer$typeArgsAndEnding"
            "kotlin.collections.Map" -> return@run "MapSerializer$typeArgsAndEnding"
        }
        (this.declaration as? KSTypeParameter)?.let {
            return@run it.name.asString().replaceFirstChar { it.lowercase(Locale.getDefault()) }
        }

        return@run declaration.safeLocalReference() + ".serializer$typeArgsAndEnding"
    } + if (isMarkedNullable) ".nullable2" else ""
}

fun KSType.toKotlinLeast(
    annotations: Sequence<KSAnnotation> = this.annotations,
    alreadyProcessed: Set<KSName> = setOf(),
): String {
    (this.declaration as? KSTypeParameter)?.let { tp ->
        if (alreadyProcessed.contains(tp.name)) return "Any?"
        return tp.bounds.firstOrNull()?.resolve()?.toKotlinLeast(alreadyProcessed = alreadyProcessed + tp.name)
            ?: "Any?"
    }

    val annotationString = annotations.joinToString(" ") {
        it.toString()
    }.let { if (it.isBlank()) "" else "$it " }

    return annotationString + (declaration.safeLocalReference() + if (arguments.isNotEmpty() && this.declaration !is KSTypeAlias) {
        arguments.joinToString(", ", "<", ">") {
            it.type?.resolve()?.toKotlinLeast(alreadyProcessed = alreadyProcessed) ?: "*"
        }
    } else "") + if (isMarkedNullable) "?" else ""
}

fun List<ResolvedAnnotation>.byName(
    name: String,
    packageName: String = "com.lightningkite.services.data",
): ResolvedAnnotation? = this.find {
    it.type.qualifiedName?.asString() == "$packageName.$name"
}

fun KSAnnotation.resolve(): ResolvedAnnotation {
    val type = this.annotationType.resolve().declaration as KSClassDeclaration
    val params = type.primaryConstructor?.parameters ?: listOf()
    return ResolvedAnnotation(
        type = type,
        arguments = this.arguments.withIndex().associate {
            val paramName =
                it.value.name?.getShortName() ?: params[min(params.lastIndex, it.index)].name!!.getShortName()
            paramName to it.value.value
        }
    )
}

fun KSAnnotated.annotation(name: String, packageName: String = "com.lightningkite.services.data"): KSAnnotation? {
    return this.annotations.find {
        it.shortName.getShortName() == name &&
                it.annotationType.resolve().declaration.qualifiedName?.asString() == "$packageName.$name"
    }
}

/** Like [annotation], but fails when an annotation with this short name does not resolve, instead of ignoring it. */
internal fun KSAnnotated.annotationOrFail(name: String, packageName: String = "com.lightningkite.services.data"): KSAnnotation? {
    return this.annotations.find {
        it.shortName.getShortName() == name &&
                it.annotationType.resolveOrFail().declaration.qualifiedName?.asString() == "$packageName.$name"
    }
}

internal fun KSDeclaration.findClassDeclaration(): KSDeclaration? {
    return when (this) {
        is KSClassDeclaration -> this
        is KSTypeAlias -> this.type.resolve().declaration
        else -> null
    }
}


internal fun KSType.allClassDeclarations(): Sequence<KSClassDeclaration> {
    return sequenceOf(this.declaration).plus(
        this.arguments.asSequence().flatMap { it.type?.resolve()?.allClassDeclarations() ?: sequenceOf() }
    ).mapNotNull { it as? KSClassDeclaration }
}
