package app.bookaspace.telemetry

import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.sdk.trace.data.LinkData
import io.opentelemetry.sdk.trace.samplers.Sampler
import io.opentelemetry.sdk.trace.samplers.SamplingResult
import kotlinx.coroutines.withContext

/** Leaf timings only make sense within a recorded trace. They never start a trace of their own. */
internal inline fun <T> Tracer.measure(name: String, block: () -> T): T =
    if (Span.current().isRecording) spanBuilder(name).startSpan().measure(block) else block()

/** Exception messages can contain credentials, SQL values or request bodies. */
internal inline fun <T> Span.measure(block: () -> T): T =
    try {
        block()
    } catch (failure: Throwable) {
        setAttribute("error.type", failure.javaClass.name)
        setStatus(StatusCode.ERROR)
        throw failure
    } finally {
        end()
    }

/** Keep the whole context, including the sampling decision, across suspensions and dispatcher changes. */
internal suspend fun <T> Tracer.inSpan(
    name: String,
    parent: Context = Context.current(),
    kind: SpanKind = SpanKind.INTERNAL,
    block: suspend (Span) -> T,
): T {
    val span = spanBuilder(name).setParent(parent).setSpanKind(kind).startSpan()
    return span.measure { withContext(parent.with(span).asContextElement()) { block(span) } }
}

// Mark the whole poll so even an always-on SDK sampler doesn't export its JDBC children as orphan spans.
private val polling = ContextKey.named<Boolean>("bookaspace.polling")

internal suspend fun <T> Tracer.poll(name: String, block: suspend () -> T): T =
    inSpan(name, Context.root().with(polling, true)) { block() }

internal class ExcludePolling(private val delegate: Sampler) : Sampler by delegate {
    override fun shouldSample(
        parentContext: Context,
        traceId: String,
        name: String,
        spanKind: SpanKind,
        attributes: Attributes,
        parentLinks: List<LinkData>,
    ): SamplingResult =
        if (parentContext.get(polling) == true) SamplingResult.drop()
        else delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks)
}
