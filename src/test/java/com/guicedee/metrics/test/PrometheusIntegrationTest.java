// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.codahale.metrics.Gauge;
import com.codahale.metrics.MetricRegistry;
import com.guicedee.client.IGuiceContext;
import com.guicedee.metrics.MetricsOptions;
import com.guicedee.metrics.implementations.PrometheusMetricsHandler;
import io.vertx.core.Vertx;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;

@MetricsOptions(prometheus = @MetricsOptions.PrometheusOptions(enabled = true, endpoint = "/metrics", port = 9090))
public class PrometheusIntegrationTest {

    @Test
    void rendersOneTypeDeclarationPerSummaryFamily() {
        var registry = new MetricRegistry();
        registry.histogram("response.size").update(7);
        registry.timer("request.latency").update(1, TimeUnit.MILLISECONDS);

        var lines = PrometheusMetricsHandler.render(registry).lines().toList();
        assertSummary(lines, "response_size", "7.0");
        assertSummary(lines, "request_latency", "1000000.0");
        Assertions.assertTrue(lines.contains("# TYPE request_latency_m1_rate gauge"));
    }

    private static void assertSummary(List<String> lines, String name, String value) {
        String type = "# TYPE " + name + " summary";
        Assertions.assertEquals(1L, lines.stream().filter(type::equals).count());
        var expected = List.of(
                type,
                name + "{quantile=\"0.5\"} " + value,
                name + "{quantile=\"0.75\"} " + value,
                name + "{quantile=\"0.95\"} " + value,
                name + "{quantile=\"0.98\"} " + value,
                name + "{quantile=\"0.99\"} " + value,
                name + "{quantile=\"0.999\"} " + value,
                name + "_count 1");
        int start = lines.indexOf(type);
        Assertions.assertEquals(expected, lines.subList(start, start + expected.size()));
        Assertions.assertFalse(lines.stream().anyMatch(line -> line.startsWith("# TYPE " + name + "_count ")));
    }

    @Test
    void rendersValidNamesAndSpecialGaugeValues() {
        var registry = new MetricRegistry();
        registry.register("2xx.ratio", (Gauge<Double>) () -> Double.POSITIVE_INFINITY);
        registry.register("queue.minimum", (Gauge<Float>) () -> Float.NEGATIVE_INFINITY);
        registry.register("queue.average", (Gauge<Double>) () -> Double.NaN);
        registry.register("queue.label", (Gauge<String>) () -> "idle");
        registry.register("volumé", (Gauge<Integer>) () -> 5);
        registry.counter("requests").inc(Long.MAX_VALUE);

        Assertions.assertEquals(List.of(
                "# TYPE _2xx_ratio gauge", "_2xx_ratio +Inf",
                "# TYPE queue_average gauge", "queue_average NaN",
                "# TYPE queue_minimum gauge", "queue_minimum -Inf",
                "# TYPE volum_ gauge", "volum_ 5",
                "# TYPE requests counter", "requests 9223372036854775807"),
                PrometheusMetricsHandler.render(registry).lines().toList());
    }

    @Test
    public void testPrometheusConfiguration() {
        IGuiceContext.registerModule(PrometheusIntegrationTest.class);
        IGuiceContext.instance().inject();
        MetricRegistry registry = IGuiceContext.get(MetricRegistry.class);
        Assertions.assertNotNull(registry);

        // Verify that the configurator is registered via ServiceLoader using reflection to avoid compile-time
        // dependency issues
        try {
            Class<?> configuratorClass = Class.forName("com.guicedee.vertx.web.spi.VertxRouterConfigurator");
            ServiceLoader<?> loaders = ServiceLoader.load(configuratorClass);
            boolean found = false;
            for (Object loader : loaders) {
                if (loader.getClass()
                        .getName()
                        .equals("com.guicedee.metrics.implementations.PrometheusMetricsConfigurator")) {
                    found = true;
                    break;
                }
            }
            Assertions.assertTrue(found, "PrometheusMetricsConfigurator not found in ServiceLoader");
        } catch (ClassNotFoundException e) {
            System.out.println("[DEBUG_LOG] VertxRouterConfigurator not on classpath, skipping ServiceLoader check");
        }
    }

    @Test
    void rendersEmptyRegistryAndIdleMeter() {
        var registry = new MetricRegistry();
        Assertions.assertEquals("", PrometheusMetricsHandler.render(registry));

        registry.meter("events.processed");
        registry.counter("").inc();
        Assertions.assertEquals(List.of(
                "# TYPE _ counter", "_ 1",
                "# TYPE events_processed_count counter", "events_processed_count 0",
                "# TYPE events_processed_m1_rate gauge", "events_processed_m1_rate 0.0",
                "# TYPE events_processed_m5_rate gauge", "events_processed_m5_rate 0.0",
                "# TYPE events_processed_m15_rate gauge", "events_processed_m15_rate 0.0",
                "# TYPE events_processed_mean_rate gauge", "events_processed_mean_rate 0.0"),
                PrometheusMetricsHandler.render(registry).lines().toList());
    }

    @Test
    void servesRegistryMetricsWithPrometheusContentType() throws Exception {
        IGuiceContext.registerModule(PrometheusIntegrationTest.class);
        var context = IGuiceContext.instance();
        var injector = context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        var registry = injector.getInstance(MetricRegistry.class);
        var vertx = injector.getInstance(Vertx.class);
        var router = Router.router(vertx);
        router.get("/metrics").handler(new PrometheusMetricsHandler());

        String name = "prometheus.coverage.probe";
        registry.counter(name).inc(4);
        try {
            var server = vertx.createHttpServer().requestHandler(router).listen(0, "127.0.0.1")
                    .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            try (var client = HttpClient.newHttpClient()) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.actualPort() + "/metrics"))
                        .timeout(Duration.ofSeconds(10))
                        .build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                Assertions.assertEquals(200, response.statusCode());
                Assertions.assertEquals("text/plain; version=0.0.4; charset=utf-8",
                        response.headers().firstValue("Content-Type").orElseThrow());
                var lines = response.body().lines().toList();
                Assertions.assertTrue(lines.contains("# TYPE prometheus_coverage_probe counter"));
                Assertions.assertTrue(lines.contains("prometheus_coverage_probe 4"));
            } finally {
                server.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
        } finally {
            registry.remove(name);
        }
    }
}
