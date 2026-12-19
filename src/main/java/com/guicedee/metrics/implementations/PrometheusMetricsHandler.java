// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations;

import com.codahale.metrics.*;
import com.guicedee.client.IGuiceContext;
import io.vertx.core.Handler;
import io.vertx.ext.web.RoutingContext;

import java.util.Map;

/**
 * Vert.x route handler that renders Dropwizard metrics in Prometheus text format.
 */
public class PrometheusMetricsHandler implements Handler<RoutingContext> {
    private static final String GAUGE_TYPE = "gauge";
    private static final String COUNT_SUFFIX = "_count";

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(RoutingContext event) {
        MetricRegistry registry = IGuiceContext.get(MetricRegistry.class);
        event.response()
                .putHeader("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
                .end(render(registry));
    }

    /** Renders the registry in Prometheus text exposition format. */
    public static String render(MetricRegistry registry) {
        StringBuilder sb = new StringBuilder();

        // Gauges
        for (var entry : registry.getGauges().entrySet()) {
            String name = sanitizeName(entry.getKey());
            Object value = entry.getValue().getValue();
            if (value instanceof Number number) {
                appendMetric(sb, name, GAUGE_TYPE, number);
            }
        }

        // Counters
        for (Map.Entry<String, Counter> entry : registry.getCounters().entrySet()) {
            String name = sanitizeName(entry.getKey());
            appendMetric(sb, name, "counter", entry.getValue().getCount());
        }

        // Histograms
        for (Map.Entry<String, Histogram> entry : registry.getHistograms().entrySet()) {
            String name = sanitizeName(entry.getKey());
            Histogram histogram = entry.getValue();
            appendSummary(sb, name, histogram.getSnapshot(), histogram.getCount());
        }

        // Meters
        for (Map.Entry<String, Meter> entry : registry.getMeters().entrySet()) {
            String name = sanitizeName(entry.getKey());
            Meter meter = entry.getValue();
            appendMetric(sb, name + COUNT_SUFFIX, "counter", meter.getCount());
            appendMetric(sb, name + "_m1_rate", GAUGE_TYPE, meter.getOneMinuteRate());
            appendMetric(sb, name + "_m5_rate", GAUGE_TYPE, meter.getFiveMinuteRate());
            appendMetric(sb, name + "_m15_rate", GAUGE_TYPE, meter.getFifteenMinuteRate());
            appendMetric(sb, name + "_mean_rate", GAUGE_TYPE, meter.getMeanRate());
        }

        // Timers
        for (Map.Entry<String, Timer> entry : registry.getTimers().entrySet()) {
            String name = sanitizeName(entry.getKey());
            Timer timer = entry.getValue();
            appendSummary(sb, name, timer.getSnapshot(), timer.getCount());
            appendMetric(sb, name + "_m1_rate", GAUGE_TYPE, timer.getOneMinuteRate());
            appendMetric(sb, name + "_m5_rate", GAUGE_TYPE, timer.getFiveMinuteRate());
            appendMetric(sb, name + "_m15_rate", GAUGE_TYPE, timer.getFifteenMinuteRate());
            appendMetric(sb, name + "_mean_rate", GAUGE_TYPE, timer.getMeanRate());
        }

        return sb.toString();
    }

    /**
     * Sanitizes a metric name into a Prometheus-compatible format.
     *
     * @param name the original metric name
     * @return the sanitized name
     */
    private static String sanitizeName(String name) {
        String sanitized = name.replaceAll("\\W", "_");
        if (sanitized.isEmpty() || Character.isDigit(sanitized.charAt(0))) {
            return "_" + sanitized;
        }
        return sanitized;
    }

    private static void appendSummary(StringBuilder sb, String name, Snapshot snapshot, long count) {
        appendType(sb, name, "summary");
        appendQuantile(sb, name, "0.5", snapshot.getMedian());
        appendQuantile(sb, name, "0.75", snapshot.get75thPercentile());
        appendQuantile(sb, name, "0.95", snapshot.get95thPercentile());
        appendQuantile(sb, name, "0.98", snapshot.get98thPercentile());
        appendQuantile(sb, name, "0.99", snapshot.get99thPercentile());
        appendQuantile(sb, name, "0.999", snapshot.get999thPercentile());
        appendSample(sb, name + COUNT_SUFFIX, count);
    }

    private static void appendQuantile(StringBuilder sb, String name, String quantile, double value) {
        appendSample(sb, name + "{quantile=\"" + quantile + "\"}", value);
    }

    private static void appendMetric(StringBuilder sb, String name, String type, Number value) {
        appendType(sb, name, type);
        appendSample(sb, name, value);
    }

    private static void appendType(StringBuilder sb, String name, String type) {
        sb.append("# TYPE ").append(name).append(' ').append(type).append('\n');
    }

    private static void appendSample(StringBuilder sb, String name, Number value) {
        sb.append(name).append(' ');
        if (value instanceof Double || value instanceof Float) {
            double floatingPoint = value.doubleValue();
            if (Double.isInfinite(floatingPoint)) {
                sb.append(floatingPoint > 0 ? "+Inf" : "-Inf").append('\n');
                return;
            }
        }
        sb.append(value).append('\n');
    }
}
