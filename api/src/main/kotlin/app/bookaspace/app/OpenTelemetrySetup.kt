package app.bookaspace.app

import app.bookaspace.config.Configuration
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

    private val variables = listOf(
        "OTEL_SERVICE_NAME", "OTEL_RESOURCE_ATTRIBUTES", "OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_EXPORTER_OTLP_PROTOCOL", "OTEL_EXPORTER_OTLP_HEADERS",
        "OTEL_METRIC_EXPORT_INTERVAL",
    )

    /** The metrics, and what to close when the application stops. */
    fun create(config: Configuration): Pair<BookASpaceMetrics, AutoCloseable> {
        // What the configuration has under the names of the variables (the environment, and appsettings for a run on a laptop), as the properties autoconfigure reads
        val properties = HashMap<String, String>()
        properties["otel.service.name"] = "BookASpace"
        for (variable in variables) config[variable]?.takeIf { it.isNotBlank() }?.let { properties[variable.lowercase().replace('_', '.')] = it }
        if (properties["otel.exporter.otlp.endpoint"] == null) {
            properties["otel.traces.exporter"] = "none"
            properties["otel.metrics.exporter"] = "none"
        }
        properties["otel.logs.exporter"] = "none"

        val sdk = AutoConfiguredOpenTelemetrySdk.builder().addPropertiesSupplier { properties }.build().openTelemetrySdk
        val metrics = BookASpaceMetrics(sdk)
        instances[metrics] = sdk
        return metrics to AutoCloseable { sdk.close() }
    }
}
