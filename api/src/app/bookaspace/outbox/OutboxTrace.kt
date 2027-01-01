package app.bookaspace.outbox

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.Context
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An optional field in a stored message, ignored by older handlers. Never persist baggage or tracestate. */
internal object OutboxTrace {
    private const val FIELD = "_traceparent"
    private val propagator = W3CTraceContextPropagator.getInstance()

    fun inject(payload: JsonElement): JsonElement {
        if (payload !is JsonObject) return payload
        var result = payload
        propagator.inject(Context.current(), payload) { _, key, value ->
            if (key == "traceparent") result = JsonObject(payload + (FIELD to JsonPrimitive(value)))
        }
        return result
    }

    fun parent(payload: JsonElement): Context =
        propagator.extract(Context.root(), payload as? JsonObject) { carrier, key ->
            if (key == "traceparent") (carrier?.get(FIELD) as? JsonPrimitive)?.content else null
        }

    /** A retry should still refer to the original producer, even after a partial delivery. */
    fun preserve(original: JsonElement, replacement: JsonElement): JsonElement {
        val parent = (original as? JsonObject)?.get(FIELD) ?: return replacement
        return if (replacement is JsonObject) JsonObject(replacement + (FIELD to parent)) else replacement
    }
}
