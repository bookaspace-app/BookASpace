package app.bookaspace.fbs.app

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.telemetry.FbsMetrics
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter
import io.opentelemetry.exporter.otlp.metrics.OtlpGrpcMetricExporter
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import java.time.Duration
import java.util.Collections
import java.util.WeakHashMap

/**
 * Where the application's metrics come from: OpenTelemetry (`Fbs.ServiceDefaults/Extensions.cs`), with the meter named `Fbs.WebApi`
 * ([FbsMetrics.METER_NAME]) and the application's requests (`http.server.request.duration` and a span for each, but for the health checks, which are
 * left out of the traces). They are exported via OTLP to wherever `OTEL_EXPORTER_OTLP_ENDPOINT` points, if it is set, and nowhere if not. The standard
 * variables are read as the exporter reads them: `OTEL_EXPORTER_OTLP_PROTOCOL` (`grpc`, which is the default, or `http/protobuf`), `OTEL_EXPORTER_OTLP_HEADERS`,
 * `OTEL_SERVICE_NAME`, `OTEL_RESOURCE_ATTRIBUTES` and `OTEL_METRIC_EXPORT_INTERVAL` (milliseconds, 60 seconds unless it says otherwise).
 *
 * A test that wants to look at the metrics passes its own in [AppOverrides.metrics], which takes the place of this.
 */
internal object OpenTelemetrySetup {
    private val instances: MutableMap<FbsMetrics, OpenTelemetry> = Collections.synchronizedMap(WeakHashMap())

    /** The OpenTelemetry that [metrics] were made on, or null if they were not made here (a test's). */
    fun openTelemetryOf(metrics: FbsMetrics): OpenTelemetry? = instances[metrics]

    /** The metrics, and what to close when the application stops. */
    fun create(config: Configuration): Pair<FbsMetrics, AutoCloseable> {
        val resource =
            Resource.getDefault().merge(
                Resource.create(
                    Attributes.builder()
                        .put(AttributeKey.stringKey("service.name"), config["OTEL_SERVICE_NAME"]?.takeIf { it.isNotBlank() } ?: "Fbs.WebApi")
                        .apply {
                            config["OTEL_RESOURCE_ATTRIBUTES"]?.split(',')?.forEach { pair ->
                                val key = pair.substringBefore('=', "").trim()
                                if (key.isNotEmpty() && pair.contains('=')) put(AttributeKey.stringKey(key), pair.substringAfter('=').trim())
                            }
                        }
                        .build(),
                ),
            )

        val meters = SdkMeterProvider.builder().setResource(resource)
        val tracers = SdkTracerProvider.builder().setResource(resource)

        val endpoint = config["OTEL_EXPORTER_OTLP_ENDPOINT"]
        if (!endpoint.isNullOrBlank()) {
            val http = config["OTEL_EXPORTER_OTLP_PROTOCOL"]?.trim()?.lowercase()?.startsWith("http") == true
            val base = endpoint.trim().trimEnd('/')
            val headers =
                config["OTEL_EXPORTER_OTLP_HEADERS"]?.split(',')?.mapNotNull { pair ->
                    pair.substringBefore('=', "").trim().takeIf { it.isNotEmpty() && pair.contains('=') }?.let { it to pair.substringAfter('=').trim() }
                }.orEmpty()
            val interval = Duration.ofMillis(config.getLong("OTEL_METRIC_EXPORT_INTERVAL", 60_000L))

            val metricExporter =
                if (http) {
                    OtlpHttpMetricExporter.builder().setEndpoint("$base/v1/metrics").also { b -> headers.forEach { (k, v) -> b.addHeader(k, v) } }.build()
                } else {
                    OtlpGrpcMetricExporter.builder().setEndpoint(base).also { b -> headers.forEach { (k, v) -> b.addHeader(k, v) } }.build()
                }
            val spanExporter =
                if (http) {
                    OtlpHttpSpanExporter.builder().setEndpoint("$base/v1/traces").also { b -> headers.forEach { (k, v) -> b.addHeader(k, v) } }.build()
                } else {
                    OtlpGrpcSpanExporter.builder().setEndpoint(base).also { b -> headers.forEach { (k, v) -> b.addHeader(k, v) } }.build()
                }

            meters.registerMetricReader(PeriodicMetricReader.builder(metricExporter).setInterval(interval).build())
            tracers.addSpanProcessor(BatchSpanProcessor.builder(spanExporter).build())
        }

        val sdk = OpenTelemetrySdk.builder().setMeterProvider(meters.build()).setTracerProvider(tracers.build()).build()
        val metrics = FbsMetrics(sdk)
        instances[metrics] = sdk
        return metrics to AutoCloseable { sdk.close() }
    }
}
