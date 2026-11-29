package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.IOException
import javax.crypto.AEADBadTagException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * This store was written by a newer version: current code does not recognise its format. The reading layer leaves it exactly as is: not read in, not changed, not saved elsewhere; switching back to the newer version can still read it.
 * (What the user asks to delete is still deleted: "clear all" and the like delete an unreadable store whole, whatever the reason it cannot be read.)
 */
class NewerStoreVersion(val found: Int, val known: Int) : IOException("store written by a newer version: $found > $known")

/**
 * The shared way to read the four encrypted stores of the proactive feature (topics, contacts, raw notification text, digests of every level): tell "the file is really corrupt" apart from "cannot be read for now".
 *
 * Only what has evidence counts as corrupt: authentication failed (the ciphertext was altered, or the key changed and can never decrypt it), or too short to be a ciphertext.
 * Any other error counts as cannot be read for now, thrown as usual and the file left alone:
 * - keystore busy, an IO error when fetching the key, not unlocked... none of these show the ciphertext is corrupt;
 * - decrypted but not understood is not corrupt either: authentication passed, so this is the very data Aira wrote, and not understanding it is most likely because another version wrote it
 *   (an enum value added by a newer version, a changed format); switching back to a version that can read it still reads it, while deleting it loses it for good.
 * The reverse (only a few exceptions count as "cannot be read", and all others are treated as a corrupt file and deleted or renamed aside) would let one IO error while fetching the key delete the monthly digests kept for two years.
 *
 * Version number: each store has `version` at the outermost level ([write] always writes it, not relying on the data class default -- defaults are omitted when serialised).
 * On reading, look at it first, then read into the data class: if newer than what is known, throw [NewerStoreVersion]. If not checked first, a newer version's file would mostly still read in
 * (unknown fields are ignored), the next save would rewrite it in the old format, and what the newer version added would be lost. One with no version number counts as 1.
 */
internal object StoreCodec {
    val json = Json { ignoreUnknownKeys = true }

    private const val VERSION = "version"

    /** Plaintext for the store: the content of [data], with [version] at the outermost level. */
    fun <T> write(serializer: SerializationStrategy<T>, data: T, version: Int): ByteArray {
        val body = json.encodeToJsonElement(serializer, data) as JsonObject
        return JsonObject(mapOf(VERSION to JsonPrimitive(version)) + (body - VERSION)).toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Reads it; null when the file is really corrupt (the caller deletes it or renames it aside). Cannot be read for now is thrown as usual;
     * one with a version newer than [known] throws [NewerStoreVersion].
     */
    fun <T> read(bytes: ByteArray, cipher: KeyCipher, serializer: DeserializationStrategy<T>, known: Int): T? {
        val plain = try {
            cipher.decrypt(bytes)
        } catch (e: AEADBadTagException) {
            return null
        } catch (e: IllegalArgumentException) {
            // Too short to hold the IV and the authentication tag
            return null
        }
        // Not understood: thrown as usual (SerializationException), the file left alone
        val root = json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject ?: throw SerializationException("store is not an object")
        val version = when (val v = root[VERSION]) {
            null -> 1
            else -> (v as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: throw SerializationException("store version is not a number")
        }
        if (version > known) throw NewerStoreVersion(version, known)
        return json.decodeFromJsonElement(serializer, root)
    }
}
