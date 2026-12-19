// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.enumerations;

import lombok.Getter;

/**
 * HTTP Client metrics.
 * Base name: vertx.http.clients
 * Includes HTTP Server metrics plus these.
 */
@Getter
public enum HttpClientMetrics {
    // Inherited/Shared with HTTP Server
    OPEN_NETSOCKETS("open-netsockets"),
    OPEN_NETSOCKETS_REMOTE("open-netsockets.%s"),
    CONNECTIONS("connections"),
    EXCEPTIONS("exceptions"),
    BYTES_READ("bytes-read"),
    BYTES_WRITTEN("bytes-written"),
    REQUESTS("requests"),
    METHOD_REQUESTS("%s-requests"),
    METHOD_REQUESTS_PATH("%s-requests.%s"),
    RESPONSES_1XX("responses-1xx"),
    RESPONSES_2XX("responses-2xx"),
    RESPONSES_3XX("responses-3xx"),
    RESPONSES_4XX("responses-4xx"),
    RESPONSES_5XX("responses-5xx"),
    OPEN_WEBSOCKETS("open-websockets"),
    OPEN_WEBSOCKETS_REMOTE("open-websockets.%s"),

    // Endpoint specific
    ENDPOINT_OPEN_NETSOCKETS("endpoint.%s.open-netsockets"),
    ENDPOINT_USAGE("endpoint.%s.usage"),
    ENDPOINT_IN_USE("endpoint.%s.in-use"),
    ENDPOINT_TTFB("endpoint.%s.ttfb");

    private final String metricName;

    /**
     * Creates an HTTP client metric with the given name.
     *
     * @param metricName the metric name pattern
     */
    HttpClientMetrics(String metricName) {
        this.metricName = metricName;
    }

    /**
     * Formats the metric name with the given arguments.
     *
     * @param args the format arguments
     * @return the formatted metric name
     */
    public String format(Object... args) {
        return String.format(metricName, args);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String toString() {
        return metricName;
    }
}
