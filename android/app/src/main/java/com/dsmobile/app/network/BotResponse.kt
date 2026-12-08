package com.dsmobile.app.network

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal val JsonElement.objectOrNull: JsonObject? get() = this as? JsonObject
internal val JsonElement.arrayOrNull: JsonArray? get() = this as? JsonArray
internal val JsonElement.primitiveOrNull: JsonPrimitive? get() = this as? JsonPrimitive

internal fun JsonElement.requireObject(): JsonObject = objectOrNull ?: error("Expected an RPC object")

internal fun JsonElement.requireBotValue(): JsonObject {
    val reply = requireObject()
    when (reply["ok"]?.primitiveOrNull?.booleanOrNull) {
        false -> throw BotRequestRejected()
        null -> error("Invalid RPC status")
        true -> return reply["value"]?.requireObject() ?: error("Missing RPC value")
    }
}

internal class BotRequestRejected : Exception()
