package app.bookaspace.app

import app.bookaspace.telemetry.BookASpaceMetrics
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import io.opentelemetry.instrumentation.runtimetelemetry.RuntimeTelemetry
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk
import java.util.Collections
import java.util.WeakHashMap

/**
 * Where the application's metrics come from: OpenTelemetry's SDK, set up by its autoconfiguration from the standard `OTEL_*` variables (the endpoint, protocol,
 * headers, service name, resource attributes and export interval), with the meter named `BookASpace` ([BookASpaceMetrics.METER_NAME]). Nothing is exported unless
 * `OTEL_EXPORTER_OTLP_ENDPOINT` is set. The rest comes from OpenTelemetry's instrumentation libraries, by the names of its semantic conventions, which is what a hosted
 * service such as New Relic draws its pages from: requests from the Ktor server plugin (installed in [module]), requests to Telegram and Google from the Ktor client
 * plugin ([HttpClients]), statements from the JDBC one ([app.bookaspace.data.Database]), and the JVM (memory, garbage collection, threads, CPU) from the one started here.
 *
 * A test that wants to look at the metrics passes its own in [AppOverrides.metrics], which takes the place of this.
 */
internal object OpenTelemetrySetup {
    private val instances: MutableMap<BookASpaceMetrics, OpenTelemetry> = Collections.synchronizedMap(WeakHashMap())

    /** The OpenTelemetry that [metrics] were made on, or null if they were not made here (a test's). */
    fun openTelemetryOf(metrics: BookASpaceMetrics): OpenTelemetry? = instances[metrics]

    /** The metrics, and what to close when the application stops. Nothing is exported unless an endpoint is set. [properties] are defaults, which the environment comes before. */
    fun create(properties: Map<String, String> = emptyMap()): Pair<BookASpaceMetrics, AutoCloseable> {
        val sdk =
            AutoConfiguredOpenTelemetrySdk.builder()
                .addPropertiesSupplier { mapOf("otel.service.name" to "BookASpace", "otel.logs.exporter" to "none") + properties }
                .addPropertiesCustomizer { config ->
                    buildMap {
                        // HTTP exemplars retain raw URLs even after span sanitization.
                        put("otel.metrics.exemplar.filter", "always_off")
                        val endpoint = config.getString("otel.exporter.otlp.endpoint")
                        if (endpoint?.trimEnd('/') in setOf("https://otlp.nr-data.net", "https://otlp.eu01.nr-data.net")) {
                            fun default(key: String, value: String) {
                                if (config.getString(key) == null) put(key, value)
                            }
                            default("otel.exporter.otlp.protocol", "http/protobuf")
                            default("otel.exporter.otlp.compression", "gzip")
                            default("otel.exporter.otlp.metrics.temporality.preference", "delta")
                            default("otel.exporter.otlp.metrics.default.histogram.aggregation", "base2_exponential_bucket_histogram")
                            default("otel.attribute.value.length.limit", "4095")
                        }
                        for (signal in listOf("traces", "metrics", "logs")) {
                            if (endpoint.isNullOrBlank() && config.getString("otel.exporter.otlp.$signal.endpoint").isNullOrBlank()) {
                                put("otel.$signal.exporter", "none")
                            }
                        }
                    }
                }
                .addSpanExporterCustomizer { exporter, _ -> UrlTrimmingSpanExporter(exporter) }
                .build()
                .openTelemetrySdk
        OpenTelemetryAppender.install(sdk)
        val metrics = BookASpaceMetrics(sdk)
        instances[metrics] = sdk
        val runtime = RuntimeTelemetry.create(sdk)
        return metrics to AutoCloseable {
            // The SDK first: closing it sends what is left, which the JVM's gauges have to be there for
            sdk.close()
            runtime.close()
        }
    }
}
