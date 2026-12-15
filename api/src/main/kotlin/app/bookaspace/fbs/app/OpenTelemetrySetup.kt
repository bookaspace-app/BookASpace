package app.bookaspace.fbs.app

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.telemetry.FbsMetrics

/**
 * Where the application's metrics come from, which is the Platform slice's to fill in: OTLP export to wherever `OTEL_EXPORTER_OTLP_ENDPOINT` points,
 * with the meter named `Fbs.WebApi` (see `Fbs.ServiceDefaults/Extensions.cs`). Until then the metrics are recorded nowhere.
 *
 * A test that wants to look at them passes its own in [AppOverrides.metrics], which takes the place of this.
 */
internal object OpenTelemetrySetup {
    /** The metrics, and what to close when the application stops. */
    fun create(@Suppress("UNUSED_PARAMETER") config: Configuration): Pair<FbsMetrics, AutoCloseable> = FbsMetrics.noop() to AutoCloseable { }
}
