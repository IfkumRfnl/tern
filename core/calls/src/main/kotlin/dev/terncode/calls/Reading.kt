package dev.terncode.calls

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// What a machine says is read with patience: what is missing or of another kind is null, and never an exception.

operator fun JsonElement?.get(name: String): JsonElement? = (this as? JsonObject)?.get(name)?.takeIf { it !is JsonNull }

fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { at, name -> at[name] }

fun JsonElement?.text(name: String): String? = this[name].asText

fun JsonElement?.words(name: String): String = text(name).orEmpty()

fun JsonElement?.flag(name: String): Boolean = maybe(name) == true

/** Null when it is not said. */
fun JsonElement?.maybe(name: String): Boolean? = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

fun JsonElement?.long(name: String): Long? = (this[name] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

fun JsonElement?.int(name: String): Int = long(name)?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt() ?: 0

fun JsonElement?.double(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull

fun JsonElement?.list(name: String): List<JsonElement> = this[name].items

val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()

/** A list of words; what is none is left out. */
fun JsonElement?.texts(name: String): List<String> = list(name).mapNotNull { it.asText }

val JsonElement?.asText: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

val JsonElement?.fields: Map<String, JsonElement> get() = (this as? JsonObject).orEmpty()
