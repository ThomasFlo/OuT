package com.homestock.data.remote

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.homestock.data.remote.dto.ObjetDto

/** Hilt qualifier name of the OkHttpClient dedicated to the enrichment stream. */
const val ENRICH_STREAM_CLIENT = "enrichStreamClient"

/** Shown when the NDJSON stream stops before a terminal event. */
const val ENRICH_STREAM_INTERRUPTED =
    "Connexion interrompue avant la fin de l'analyse. Réessaie."

/**
 * Single event from the /vins/{id}/enrich/stream NDJSON stream.
 *
 * The server sends one JSON object per line; this sealed interface models
 * the event types the client cares about. Anything we don't recognise
 * (including the `{"type":"ping"}` heartbeat) is mapped to ``null`` so the
 * Flow simply skips it.
 */
sealed interface WineEnrichEvent {
    /**
     * The server accepted the request but another analysis is running:
     * we are number [position] in its queue (1 = next).
     */
    data class Queued(val position: Int) : WineEnrichEvent

    /**
     * Sent immediately by the server once the request is accepted, before
     * the model has produced anything. Lets the UI swap "Analyse…" for
     * "Le modèle réfléchit…" so the user knows the connection is live and
     * we're waiting on Llama, not on the network.
     */
    data object Started : WineEnrichEvent

    /** Partial sommelier summary, growing as the model emits more tokens. */
    data class SummaryDelta(val text: String) : WineEnrichEvent

    /** Tasting window, sent as soon as the model has produced it (years, or null). */
    data class Window(
        val apogeeMin: Int?,
        val apogeeMax: Int?,
        val keepMax: Int?,
    ) : WineEnrichEvent

    /** Terminal event with the persisted DTO ready to be displayed. */
    data class Done(val objet: ObjetDto) : WineEnrichEvent

    /** Terminal event when the server (or the LLM) failed. */
    data class Failed(val message: String) : WineEnrichEvent
}

fun parseWineEnrichEvent(line: String, gson: Gson): WineEnrichEvent? {
    val root: JsonObject = runCatching {
        JsonParser.parseString(line).asJsonObject
    }.getOrNull() ?: return null
    return when (root.stringOrNull("type")) {
        "ping" -> null
        "queued" -> WineEnrichEvent.Queued(root.intOrNull("position") ?: 0)
        "started" -> WineEnrichEvent.Started
        "summary" -> WineEnrichEvent.SummaryDelta(root.stringOrNull("text").orEmpty())
        "window" -> WineEnrichEvent.Window(
            apogeeMin = root.intOrNull("apogee_year_min"),
            apogeeMax = root.intOrNull("apogee_year_max"),
            keepMax = root.intOrNull("keeping_year_max"),
        )
        "done" -> {
            val dto = runCatching {
                gson.fromJson(root.getAsJsonObject("objet"), ObjetDto::class.java)
            }.getOrNull()
            if (dto != null) {
                WineEnrichEvent.Done(dto)
            } else {
                // The server did persist the analysis; only its echo is unreadable.
                WineEnrichEvent.Failed(
                    "Analyse terminée mais réponse illisible. Rouvre la fiche pour la voir.",
                )
            }
        }
        "error" -> WineEnrichEvent.Failed(root.stringOrNull("message") ?: "Erreur inconnue")
        else -> null
    }
}

private fun JsonObject.primitiveOrNull(key: String): JsonElement? =
    get(key)?.takeIf { it.isJsonPrimitive }

private fun JsonObject.stringOrNull(key: String): String? =
    primitiveOrNull(key)?.let { runCatching { it.asString }.getOrNull() }

private fun JsonObject.intOrNull(key: String): Int? =
    primitiveOrNull(key)?.let { runCatching { it.asInt }.getOrNull() }
