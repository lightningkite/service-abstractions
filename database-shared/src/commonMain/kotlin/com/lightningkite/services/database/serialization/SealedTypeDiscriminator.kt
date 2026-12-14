@file:Suppress("PackageDirectoryMismatch")
package com.lightningkite.services.database

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.internal.GeneratedSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Identifies one variant of a sealed type by its [serialName], the type name kotlinx.serialization stores for it.
 *
 * Variants are identified regardless of their type arguments, so discriminators for `Ok<Int>` and `Ok<String>` are
 * equal. [typeArgumentCount] is the number of type parameters the variant's class declares.
 *
 * It serializes as a string: [serialName] when [typeArgumentCount] is `0`, otherwise `"<serialName>#<count>"`.
 */
@Serializable(SealedTypeDiscriminator.Serializer::class)
public data class SealedTypeDiscriminator<T>(
    public val serialName: String,
    public val typeArgumentCount: Int = 0,
) {
    @OptIn(InternalSerializationApi::class)
    public constructor(serializer: KSerializer<T>) : this(
        serializer.descriptor.serialName,
        (serializer as? GeneratedSerializer<*>)?.typeParametersSerializers()?.size ?: 0,
    )

    /** Serializes a [SealedTypeDiscriminator] as a string, in the same form as before generic variants were supported. */
    public class Serializer<T>(@Suppress("UNUSED_PARAMETER") typeSerializer: KSerializer<T>) :
        KSerializer<SealedTypeDiscriminator<T>> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("com.lightningkite.services.database.SealedTypeDiscriminator", PrimitiveKind.STRING)

        override fun serialize(encoder: Encoder, value: SealedTypeDiscriminator<T>) {
            encoder.encodeString(
                if (value.typeArgumentCount == 0) value.serialName
                else "${value.serialName}#${value.typeArgumentCount}"
            )
        }

        override fun deserialize(decoder: Decoder): SealedTypeDiscriminator<T> {
            val text = decoder.decodeString()
            val count = text.substringAfterLast('#', "").toIntOrNull()
                ?: return SealedTypeDiscriminator(text, 0)
            return SealedTypeDiscriminator(text.substringBeforeLast('#'), count)
        }
    }
}

/**
 * The name of a variant relative to this sealed supertype, e.g. "Bar" for "com.example.Polymorphic.Bar" under
 * "com.example.Polymorphic". Null when the variant's serial name isn't nested under the supertype's.
 *
 * The database processor rejects sealed types where these names conflict (`TableGenerator.validateVariantShortNames`).
 */
internal fun <T, V : T> KSerializer<T>.variantShortName(discriminator: SealedTypeDiscriminator<V>): String? =
    discriminator.serialName.removePrefix(descriptor.serialName + ".").takeIf { it != discriminator.serialName }


@OptIn(ExperimentalSerializationApi::class)
internal fun <T, V : T> SealedTypeDiscriminator<V>.matches(value: T): Boolean {
    if (value == null) return false
    // Claude: kotlinx needs exactly as many type argument serializers as the class has, but any will do for reading its
    // serial name. A class with a different count can't be this variant, and kotlinx throws for it.
    val typeArguments = List(typeArgumentCount) { SerializationRegistry.GenericPlaceholderSerializer(serialName, it) }
    return try {
        serializer(value::class, typeArguments, false).descriptor.serialName == serialName
    } catch (_: SerializationException) {
        false
    } catch (_: IndexOutOfBoundsException) {
        false
    }
}

@Suppress("UNCHECKED_CAST")
internal inline fun <T, V : T, R> SealedTypeDiscriminator<V>.handle(
    value: T,
    matchFail: () -> R,
    matchSuccess: (V) -> R
): R =
    if (matches(value)) matchSuccess(value as V)
    else matchFail()