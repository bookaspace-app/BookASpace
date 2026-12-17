package app.bookaspace.testing

import app.bookaspace.telemetry.BookASpaceMetrics
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.data.MetricData
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader

/**
 * Reads what an application counts and times, the way an exporter does, to be asked about in tests. It owns the
 * [BookASpaceMetrics] to give to the application ([metrics]), so what it reads is what that application recorded and no other's,
 * even with several in one JVM.
 *
 * ```
 * val recorder = MetricsRecorder()
 * val db = testDatabase.connect(recorder.metrics)          // or the application, built with recorder.metrics
 * recorder.mark()                                          // only what happens from here is asked about
 * ...
 * assertEquals(2.0, recorder.sum("bookaspace.db.transaction.retries", "reason" to "deadlock"))
 * ```
 *
 * What it keeps is everything since it was made or since the last [mark]: the C# `MetricsRecorder` was made at the start of a
 * test and so counted from there, and here the application may be shared by the tests of a class, so [mark] is the
 * start of the test. Counters give the sum of what was added. A histogram is kept as it is aggregated, with how many
 * times it was recorded and the sum, least and greatest of what was.
 */
class MetricsRecorder : AutoCloseable {
    /** What was recorded for one instrument with one set of tags. [count] is how many times, for histograms only (counters, 0). */
    data class Measurement(
        val instrument: String,
        val tags: Map<String, String>,
        val sum: Double,
        val count: Long,
        val min: Double,
        val max: Double,
    )

    private val reader = InMemoryMetricReader.createDelta()
    private val provider = SdkMeterProvider.builder().registerMetricReader(reader).build()
    private val measurements = mutableListOf<Measurement>()

    /** Give this to what is being measured. */
    val metrics: BookASpaceMetrics = BookASpaceMetrics(provider.get(BookASpaceMetrics.METER_NAME))

    /** Forgets what has been recorded, so that what is asked about is what happens after this. */
    @Synchronized
    fun mark() {
        drain()
        measurements.clear()
    }

    @Synchronized
    private fun drain(): List<MetricData> {
        val collected = reader.collectAllMetrics().filter { it.instrumentationScopeInfo.name == BookASpaceMetrics.METER_NAME }
        for (metric in collected) {
            when {
                metric.type.name.contains("SUM") ->
                    (metric.longSumData.points.map { it.attributes to it.value.toDouble() } + metric.doubleSumData.points.map { it.attributes to it.value })
                        .forEach { (attributes, value) -> measurements += Measurement(metric.name, attributes.toMap(), value, 0, value, value) }
                metric.type.name == "HISTOGRAM" ->
                    metric.histogramData.points.forEach {
                        measurements += Measurement(metric.name, it.attributes.toMap(), it.sum, it.count, it.min, it.max)
                    }
            }
        }
        return collected
    }

    private fun Attributes.toMap(): Map<String, String> = asMap().entries.associate { it.key.key to it.value.toString() }

    private fun matches(m: Measurement, instrument: String, tags: Array<out Pair<String, String>>): Boolean =
        m.instrument == instrument && tags.all { (key, value) -> m.tags[key] == value }

    /** What was recorded for [instrument], for those that have all of these [tags]. */
    @Synchronized
    fun of(instrument: String, vararg tags: Pair<String, String>): List<Measurement> {
        drain()
        return measurements.filter { matches(it, instrument, tags) }
    }

    /** What a counter went up by, or the total of what a histogram recorded, for those that have all of these tags. */
    fun sum(instrument: String, vararg tags: Pair<String, String>): Double = of(instrument, *tags).sumOf { it.sum }

    /** How many times something was timed, for a histogram, for those with all of these tags. */
    fun recorded(instrument: String, vararg tags: Pair<String, String>): Long = of(instrument, *tags).sumOf { it.count }

    /** The least and greatest value recorded for a histogram, or null if there is none. */
    fun range(instrument: String, vararg tags: Pair<String, String>): ClosedFloatingPointRange<Double>? {
        val found = of(instrument, *tags).filter { it.count > 0 }
        return if (found.isEmpty()) null else found.minOf { it.min }..found.maxOf { it.max }
    }

    /** The tag values that have been seen on counters and histograms, for checking that nothing a person typed is in them. */
    fun tagValues(instrument: String): Set<String> = of(instrument).flatMap { it.tags.values }.toSet()

    /** What the gauges say now, by the value of [tag], as an exporter would see them when it asks. */
    @Synchronized
    fun observe(instrument: String, tag: String): Map<String, Double> {
        val result = mutableMapOf<String, Double>()
        for (metric in drain().filter { it.name == instrument }) {
            metric.longGaugeData.points.forEach { result[it.attributes.asMap().entries.firstOrNull { e -> e.key.key == tag }?.value?.toString() ?: ""] = it.value.toDouble() }
            metric.doubleGaugeData.points.forEach { result[it.attributes.asMap().entries.firstOrNull { e -> e.key.key == tag }?.value?.toString() ?: ""] = it.value }
        }
        return result
    }

    /** What a gauge with no tags says now, or null if it has said nothing. */
    fun observe(instrument: String): Double? = observe(instrument, "").values.singleOrNull()

    override fun close() {
        provider.close()
    }
}
