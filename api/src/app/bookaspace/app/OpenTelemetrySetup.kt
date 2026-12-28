package app.bookaspace.app

import app.bookaspace.telemetry.BookASpaceMetrics
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk
import java.util.Collections
import java.util.WeakHashMap

/**
 * Where the application's metrics come from: OpenTelemetry's SDK, set up by its autoconfiguration from the standard `OTEL_*` variables (the endpoint, protocol,
 * headers, service name, resource attributes and export interval), with the meter named `BookASpace` ([BookASpaceMetrics.METER_NAME]). Nothing is exported unless
 * `OTEL_EXPORTER_OTLP_ENDPOINT` is set. The requests' spans and `http.server.request.duration` come from the Ktor instrumentation plugin, installed in [module].
 *
 * A test that wants to look at the metrics passes its own in [AppOverrides.metrics], which takes the place of this.
 */
internal object OpenTelemetrySetup {
    private val instances: MutableMap<BookASpaceMetrics, OpenTelemetry> = Collections.synchronizedMap(WeakHashMap())

    /** The OpenTelemetry that [metrics] were made on, or null if they were not made here (a test's). */
    fun openTelemetryOf(metrics: BookASpaceMetrics): OpenTelemetry? = instances[metrics]

    /** The metrics, and what to close when the application stops. Nothing is exported unless an endpoint is set. */
    fun create(): Pair<BookASpaceMetrics, AutoCloseable> {
        val sdk =
            AutoConfiguredOpenTelemetrySdk.builder()
                .addPropertiesSupplier { mapOf("otel.service.name" to "BookASpace", "otel.logs.exporter" to "none") }
                .addPropertiesCustomizer { config ->
                    if (config.getString("otel.exporter.otlp.endpoint") == null) mapOf("otel.traces.exporter" to "none", "otel.metrics.exporter" to "none") else emptyMap()
                }
                .build()
                .openTelemetrySdk
        val metrics = BookASpaceMetrics(sdk)
        instances[metrics] = sdk
        return metrics to AutoCloseable { sdk.close() }
    }
}
