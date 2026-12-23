package com.baraa.masroof.application.export

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The movements the receiver was given, so that one that is gone here is taken back there: the receiver only adds and
 * replaces rows by their id, and a row nobody mentions again would count for ever. A row is taken back with the
 * format's own `voided` mark. Kept in the app's private files: one-way ids with kind, amount, currency and time.
 */
class SentRows(private val file: File) {
    private val format = MapSerializer(String.serializer(), String.serializer())

    fun load(): Map<String, String> = if (!file.isFile) emptyMap()
        else runCatching { Json.decodeFromString(format, file.readText(Charsets.UTF_8)) }.getOrDefault(emptyMap())

    fun save(rows: Map<String, String>) {
        val directory = requireNotNull(file.absoluteFile.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create the export directory" }
        val next = File(directory, file.name + ".new")
        next.writeText(Json.encodeToString(format, rows), Charsets.UTF_8)
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private val KEPT = listOf("kind", "amount", "currency", "at")

        fun uid(row: JsonObject): String = row.getValue("uid").jsonPrimitive.content

        fun remember(row: JsonObject): String = KEPT.joinToString("|") { row.getValue(it).jsonPrimitive.content }

        /** The last sent form of a movement that is gone, marked as taken back; null when it was not kept whole. */
        fun voided(uid: String, kept: String): JsonObject? {
            val (kind, amount, currency, at) = kept.split('|').takeIf { it.size == KEPT.size } ?: return null
            val nothing: JsonElement = JsonNull
            return JsonObject(linkedMapOf("uid" to JsonPrimitive(uid), "kind" to JsonPrimitive(kind), "amount" to JsonPrimitive(amount.toLongOrNull() ?: return null),
                "currency" to JsonPrimitive(currency), "at" to JsonPrimitive(at), "merchant" to nothing, "category" to nothing, "last4" to nothing, "account" to nothing,
                "voided" to JsonPrimitive(true)))
        }
    }
}
