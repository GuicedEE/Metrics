// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import static org.junit.jupiter.api.Assertions.*;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.guicedee.client.IGuiceContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Same-process destroy and re-initialise against two real Graphite servers (carbon and graphite-web) in disposable
 * containers. Generation A reports under one prefix to server A and generation B under another to server B. Each
 * server's own render API is the evidence: A must hold only A's series, B only B's, and the value each holds is the
 * one that generation counted.
 */
@Tag("integration")
class MetricsGraphiteContainerResetTest {
    private static final String IMAGE = "graphiteapp/graphite-statsd:latest";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final Map<String, String> original = new HashMap<>();

    @SuppressWarnings("resource")
    private static GenericContainer<?> graphite() {
        return new GenericContainer<>(IMAGE)
                .withExposedPorts(80, 2003)
                .waitingFor(Wait.forListeningPorts(80, 2003).withStartupTimeout(Duration.ofSeconds(90)));
    }

    @BeforeEach
    void isolate() {
        IGuiceContext.instance().destroy();
        set("GUICEDEE_DISCOVERY_MODE", "spi");
        set("HTTP_ENABLED", "false");
        set("HTTPS_ENABLED", "false");
        set("METRICS_ENABLED", "true");
        set("METRICS_JMX_ENABLED", "false");
        set("METRICS_GRAPHITE_ENABLED", "false");
        set("METRICS_PROMETHEUS_ENABLED", "false");
        set("METRICS_REGISTRY_NAME", "metrics-graphite-container");
    }

    @AfterEach
    void restore() {
        try {
            IGuiceContext.instance().destroy();
        } finally {
            SharedMetricRegistries.remove("metrics-graphite-container");
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    private void set(String key, String value) {
        if (!original.containsKey(key)) original.put(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static MetricRegistry start() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(MetricsGraphiteContainerResetTest.class);
        var injector = context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return injector.getInstance(MetricRegistry.class);
    }

    private void generation(GenericContainer<?> server, String prefix) {
        set("METRICS_GRAPHITE_ENABLED", "true");
        set("METRICS_GRAPHITE_HOST", server.getHost());
        set("METRICS_GRAPHITE_PORT", String.valueOf(server.getMappedPort(2003)));
        set("METRICS_GRAPHITE_PREFIX", prefix);
    }

    /** The datapoints carbon has stored for a target, or an empty list when the server has no such series. */
    private static String render(GenericContainer<?> server, String target) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://" + server.getHost() + ":" + server.getMappedPort(80)
                        + "/render?format=json&from=-30min&target=" + target))
                .timeout(Duration.ofSeconds(10))
                .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        return response.statusCode() == 200 ? response.body() : "[]";
    }

    /** Each report writes dozens of new series and carbon creates at most 50 new series a minute by default. */
    private static void liftCreateLimit(GenericContainer<?> server) throws Exception {
        var result = server.execInContainer(
                "sh",
                "-c",
                "sed -i 's/^MAX_CREATES_PER_MINUTE.*/MAX_CREATES_PER_MINUTE = inf/' /opt/graphite/conf/carbon.conf && sv restart carbon");
        assertEquals(0, result.getExitCode(), result.getStdout() + result.getStderr());
    }

    /** The mapped port opens before carbon accepts data, and a reporter flushes once at destroy, so prove readiness first. */
    private static void awaitReady(GenericContainer<?> server) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (System.nanoTime() < deadline) {
            try (var socket = new java.net.Socket(server.getHost(), server.getMappedPort(2003))) {
                socket.getOutputStream().write(("probe.ready 1 " + System.currentTimeMillis() / 1000 + "\n").getBytes());
                socket.getOutputStream().flush();
            } catch (java.io.IOException notYet) {
                // carbon is not accepting yet
            }
            if (!render(server, "probe.ready").equals("[]")) return;
            Thread.sleep(1000);
        }
        fail("Graphite did not become ready: " + server.getLogs());
    }

    /** Waits until the server has stored the series; carbon writes and graphite-web reads asynchronously. */
    private static String eventuallyRenders(GenericContainer<?> server, String target) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        String body = "[]";
        while (System.nanoTime() < deadline) {
            body = render(server, target);
            if (!body.equals("[]")) return body;
            Thread.sleep(1000);
        }
        return body;
    }

    @Test
    void eachGenerationReportsToItsOwnGraphiteServerUnderItsOwnPrefix() throws Exception {
        try (var serverA = graphite();
                var serverB = graphite()) {
            serverA.start();
            serverB.start();
            liftCreateLimit(serverA);
            liftCreateLimit(serverB);
            awaitReady(serverA);
            awaitReady(serverB);

            generation(serverA, "gena");
            var first = start();
            first.counter("ops").inc(4);
            IGuiceContext.instance().destroy(); // closing the reporter flushes a final report

            String a = eventuallyRenders(serverA, "gena.ops.count");
            assertTrue(a.contains("gena.ops.count") && a.contains("4.0"), "Server A stored A's counter: " + a);
            assertEquals("[]", render(serverB, "gena.*.*"), "Server B has no series from A");

            generation(serverB, "genb");
            var second = start();
            assertNotSame(first, second);
            second.counter("ops").inc(9);
            IGuiceContext.instance().destroy();

            String b = eventuallyRenders(serverB, "genb.ops.count");
            assertTrue(b.contains("genb.ops.count") && b.contains("9.0"), "Server B stored B's counter: " + b);
            assertEquals("[]", render(serverB, "gena.*.*"), "B never reports under A's prefix");
            assertEquals("[]", render(serverA, "genb.*.*"), "A's server is not used by generation B");
        }
    }
}
