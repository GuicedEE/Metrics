// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.google.inject.Injector;
import com.guicedee.client.IGuiceContext;
import com.guicedee.metrics.implementations.MetricsPreStartup;
import com.guicedee.metrics.implementations.mp.MPMetricRegistryProvider;
import org.eclipse.microprofile.metrics.MetricID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for the metrics lifecycle reset (GuicedEE/GuicedTelemetry#5).
 *
 * <p>Complements {@link MetricsRestartTest} with the gauge registry on owned and caller registries, an enabled to
 * enabled replacement, and the Graphite reporter against a loopback socket. No external endpoint is contacted.</p>
 */
class MetricsLifecycleResetTest {
    private final Map<String, String> original = new HashMap<>();
    private final List<String> registries = new java.util.ArrayList<>();

    @BeforeEach
    void isolate() {
        // A preceding integration test may have started a different registry.
        IGuiceContext.instance().destroy();
        set("GUICEDEE_DISCOVERY_MODE", "spi");
        set("HTTP_ENABLED", "false");
        set("HTTPS_ENABLED", "false");
        set("METRICS_ENABLED", "true");
        set("METRICS_JMX_ENABLED", "false");
        set("METRICS_GRAPHITE_ENABLED", "false");
        set("METRICS_PROMETHEUS_ENABLED", "false");
    }

    @AfterEach
    void restore() {
        try {
            IGuiceContext.instance().destroy();
        } finally {
            registries.forEach(SharedMetricRegistries::remove);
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

    private String registryName(String name) {
        registries.add(name);
        set("METRICS_REGISTRY_NAME", name);
        return name;
    }

    private static Injector start() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(MetricsLifecycleResetTest.class);
        var injector = context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return injector;
    }

    @Test
    void startupPublishesOptionsAndDestroyClearsThem() throws Exception {
        String name = registryName("metrics-lifecycle-options");
        start();
        assertEquals(name, MetricsPreStartup.getOptions().registryName());
        IGuiceContext.instance().destroy();
        assertNull(MetricsPreStartup.getOptions());
    }

    private static long reporterThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(thread -> thread.getName().contains("graphite-reporter"))
                .count();
    }

    @Test
    void enabledGenerationsGetFreshRegistryAndGaugesWithoutCollision() throws Exception {
        String name = registryName("metrics-lifecycle-owned");
        var injectorA = start();
        var first = injectorA.getInstance(MetricRegistry.class);
        var mpFirst = injectorA.getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        first.counter("ops").inc(3);
        var gaugeA = mpFirst.gauge("live", () -> 11);
        assertEquals(11, gaugeA.getValue());
        assertSame(first, SharedMetricRegistries.getOrCreate(name));
        IGuiceContext.instance().destroy();
        assertFalse(SharedMetricRegistries.names().contains(name));

        // Same settings again: the identical gauge name registers cleanly on a fresh registry.
        var injectorB = start();
        var second = injectorB.getInstance(MetricRegistry.class);
        assertNotSame(first, second);
        assertEquals(0, second.counter("ops").getCount());
        assertFalse(second.getGauges().containsKey("live"));
        var gaugeB = injectorB.getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class)
                .gauge("live", () -> 22);
        assertEquals(22, gaugeB.getValue());
        assertTrue(second.getGauges().containsKey("live"));
    }

    @Test
    void gaugeRegisteredOnCallerRegistryIsRemovedAtDestroyAndCallerMetricsSurvive() throws Exception {
        var caller = new MetricRegistry();
        String name = registryName("metrics-lifecycle-caller");
        SharedMetricRegistries.add(name, caller);
        caller.counter("caller-counter").inc(5);

        var mpFirst = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        mpFirst.gauge("generation.gauge", () -> 1);
        assertTrue(caller.getGauges().containsKey("generation.gauge"));
        IGuiceContext.instance().destroy();

        assertSame(caller, SharedMetricRegistries.getOrCreate(name), "caller registry is not removed");
        assertEquals(5, caller.counter("caller-counter").getCount(), "caller metrics are untouched");
        assertFalse(caller.getGauges().containsKey("generation.gauge"), "generation gauge unregistered");

        var mpSecond = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        assertEquals(2, mpSecond.gauge("generation.gauge", () -> 2).getValue(),
                "B can register the same gauge without 'already exists'");
        assertEquals(2, caller.getGauges().get("generation.gauge").getValue());
    }

    @Test
    void metricsCreatedThroughMicroProfileAreClearedFromCallerRegistryBetweenGenerations() throws Exception {
        var caller = new MetricRegistry();
        String name = registryName("metrics-lifecycle-caller-state");
        SharedMetricRegistries.add(name, caller);
        var existing = caller.counter("caller-counter");
        existing.inc(5);

        var first = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        assertEquals(5, first.counter("caller-counter").getCount());
        first.counter("generation.counter").inc();
        var histogram = first.histogram("generation.histogram");
        var timer = first.timer("generation.timer");
        caller.histogram("generation.histogram").update(4);
        caller.timer("generation.timer").update(1, TimeUnit.MILLISECONDS);
        assertEquals(1, histogram.getCount());
        assertEquals(1, timer.getCount());

        first.counter("replacement").inc();
        assertTrue(first.remove("replacement"));
        var replacement = caller.counter("replacement");
        replacement.inc(9);
        IGuiceContext.instance().destroy();

        assertSame(caller, SharedMetricRegistries.getOrCreate(name));
        assertSame(existing, caller.getCounters().get("caller-counter"));
        assertSame(replacement, caller.getCounters().get("replacement"));
        assertEquals(5, existing.getCount());
        assertEquals(9, replacement.getCount());
        assertFalse(caller.getNames().contains("generation.counter"));
        assertFalse(caller.getNames().contains("generation.histogram"));
        assertFalse(caller.getNames().contains("generation.timer"));

        var second = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        assertEquals(0, second.counter("generation.counter").getCount());
        assertEquals(0, second.histogram("generation.histogram").getCount());
        assertEquals(0, second.timer("generation.timer").getCount());
    }

    @Test
    void taggedCountersAndTimersUseTheSameIdsInEitherTagOrderAcrossRestarts() throws Exception {
        registryName("metrics-lifecycle-tag-order");
        var method = new org.eclipse.microprofile.metrics.Tag("method", "GET");
        var outcome = new org.eclipse.microprofile.metrics.Tag("outcome", "success");
        var counterId = new org.eclipse.microprofile.metrics.MetricID("requests", method, outcome);
        var timerId = new org.eclipse.microprofile.metrics.MetricID("latency", method, outcome);

        var first = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        first.counter("requests", outcome, method).inc();
        var firstCounter = first.getCounter(counterId);
        assertNotNull(firstCounter);
        assertEquals(1, firstCounter.getCount());
        first.timer("latency", outcome, method);
        assertNotNull(first.getTimer(timerId));

        IGuiceContext.instance().destroy();
        var second = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        assertNull(second.getCounter(counterId));
        assertNull(second.getTimer(timerId));

        second.counter(counterId).inc(2);
        assertEquals(2, second.counter("requests", outcome, method).getCount());
        second.timer(timerId);
        assertTrue(second.remove(new org.eclipse.microprofile.metrics.MetricID("latency", outcome, method)));
        assertNull(second.getTimer(timerId));
    }

    @Test
    void restartClearsMetricsAddedThroughAnEarlierProviderResultAfterSelectingAnotherCallerRegistry() throws Exception {
        String firstName = registryName("metrics-lifecycle-first-caller");
        var firstCaller = new MetricRegistry();
        SharedMetricRegistries.add(firstName, firstCaller);
        var firstCallerCounter = firstCaller.counter("caller.counter");
        firstCallerCounter.inc(5);
        start();

        var provider = new MPMetricRegistryProvider();
        var first = provider.get();
        String secondName = registryName("metrics-lifecycle-second-caller");
        var secondCaller = new MetricRegistry();
        SharedMetricRegistries.add(secondName, secondCaller);
        var secondCallerCounter = secondCaller.counter("caller.counter");
        secondCallerCounter.inc(7);
        var second = provider.get();

        var counterId = new MetricID("generation.counter");
        var histogramId = new MetricID("generation.histogram");
        var timerId = new MetricID("generation.timer");
        first.counter(counterId).inc();
        first.histogram(histogramId);
        first.timer(timerId);
        second.counter(counterId).inc(2);
        assertEquals(1, first.getCounter(counterId).getCount());
        assertEquals(2, second.getCounter(counterId).getCount());
        assertNotNull(first.getHistogram(histogramId));
        assertNotNull(first.getTimer(timerId));
        assertNull(second.getHistogram(histogramId));
        assertNull(second.getTimer(timerId));

        IGuiceContext.instance().destroy();
        assertSame(firstCaller, SharedMetricRegistries.getOrCreate(firstName));
        assertSame(secondCaller, SharedMetricRegistries.getOrCreate(secondName));
        assertSame(firstCallerCounter, firstCaller.getCounters().get("caller.counter"));
        assertSame(secondCallerCounter, secondCaller.getCounters().get("caller.counter"));
        assertEquals(5, firstCallerCounter.getCount());
        assertEquals(7, secondCallerCounter.getCount());
        assertNull(first.getCounter(counterId));
        assertNull(first.getHistogram(histogramId));
        assertNull(first.getTimer(timerId));
        assertNull(second.getCounter(counterId));

        set("METRICS_REGISTRY_NAME", firstName);
        var restarted = start().getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class);
        assertNull(restarted.getCounter(counterId));
        assertNull(restarted.getHistogram(histogramId));
        assertNull(restarted.getTimer(timerId));
        assertEquals(0, restarted.counter(counterId).getCount());
        assertEquals(0, restarted.histogram(histogramId).getCount());
        assertEquals(0, restarted.timer(timerId).getCount());
    }

    @Test
    void restartReleasesBothOwnedRegistriesAfterTheProviderSelectsAnotherName() throws Exception {
        String firstName = registryName("metrics-lifecycle-first-owned");
        var firstRegistry = start().getInstance(MetricRegistry.class);
        var provider = new MPMetricRegistryProvider();
        var counterId = new MetricID("generation.counter");
        provider.get().counter(counterId).inc();

        String secondName = registryName("metrics-lifecycle-second-owned");
        var second = provider.get();
        second.counter(counterId).inc(2);
        var secondRegistry = SharedMetricRegistries.getOrCreate(secondName);
        assertNotSame(firstRegistry, secondRegistry);
        assertEquals(1, firstRegistry.getCounters().get(counterId.getName()).getCount());
        assertEquals(2, secondRegistry.getCounters().get(counterId.getName()).getCount());

        IGuiceContext.instance().destroy();
        assertFalse(SharedMetricRegistries.names().contains(firstName));
        assertFalse(SharedMetricRegistries.names().contains(secondName));

        set("METRICS_REGISTRY_NAME", firstName);
        var restarted = start();
        assertNotSame(firstRegistry, restarted.getInstance(MetricRegistry.class));
        assertNull(restarted.getInstance(org.eclipse.microprofile.metrics.MetricRegistry.class).getCounter(counterId));
    }

    @Test
    void removalByNameClearsTaggedVariantsAcrossProviderResultsAndRestart() throws Exception {
        String registryName = registryName("metrics-lifecycle-remove-family");
        var caller = new MetricRegistry();
        SharedMetricRegistries.add(registryName, caller);
        String name = "suite.requests";
        var callerId = new MetricID(name + ";native=value");
        var callerCounter = caller.counter(callerId.getName());
        callerCounter.inc(7);
        start();

        var provider = new MPMetricRegistryProvider();
        var first = provider.get();
        var siblingId = new MetricID(name + ".total", new org.eclipse.microprofile.metrics.Tag("variant", "0"));
        first.counter(siblingId).inc(3);
        var variants = new java.util.ArrayList<MetricID>();
        variants.add(new MetricID(name));
        for (int i = 1; i < 18; i++) {
            variants.add(new MetricID(name, new org.eclipse.microprofile.metrics.Tag("variant", Integer.toString(i))));
        }
        variants.forEach(id -> first.counter(id).inc());

        var next = provider.get();
        var fixtureIds = new java.util.HashSet<>(variants);
        fixtureIds.add(callerId);
        fixtureIds.add(siblingId);
        assertEquals(fixtureIds, next.getCounters((id, metric) -> fixtureIds.contains(id)).keySet());
        var exactId = variants.get(1);
        assertTrue(next.remove(exactId));
        assertNull(first.getCounter(exactId));
        assertEquals(1, first.getCounter(variants.get(2)).getCount());
        first.counter(exactId).inc();

        assertTrue(next.remove(name));
        assertFalse(next.remove(name));
        assertEquals(java.util.Set.of(callerId, siblingId),
                first.getCounters((id, metric) -> fixtureIds.contains(id)).keySet());
        variants.forEach(id -> assertNull(first.getCounter(id), id.toString()));
        assertEquals(3, first.getCounter(siblingId).getCount());
        assertSame(callerCounter, caller.getCounters().get(callerId.getName()));

        first.counter(exactId).inc(4);
        IGuiceContext.instance().destroy();
        start();
        var restarted = provider.get();
        assertSame(caller, SharedMetricRegistries.getOrCreate(registryName));
        variants.forEach(id -> assertNull(restarted.getCounter(id), id.toString()));
        assertNull(restarted.getCounter(siblingId));
        assertEquals(7, restarted.getCounter(callerId).getCount());
        assertEquals(0, restarted.counter(exactId).getCount());
        assertTrue(restarted.remove(name));
        assertNull(restarted.getCounter(exactId));
    }

    @Test
    void graphiteReporterIsReplacedAndStoppedPerGenerationAgainstLoopbackSockets() throws Exception {
        assertEquals(0, reporterThreads(), "no stale reporter before the test");
        try (var stubA = new GraphiteStub(); var stubB = new GraphiteStub()) {
            registryName("metrics-lifecycle-graphite");
            set("METRICS_GRAPHITE_ENABLED", "true");
            set("METRICS_GRAPHITE_HOST", "127.0.0.1");
            set("METRICS_GRAPHITE_PORT", String.valueOf(stubA.port()));
            set("METRICS_GRAPHITE_PREFIX", "gen-a");
            var first = start().getInstance(MetricRegistry.class);
            first.counter("ops").inc(4);
            assertEquals(1, reporterThreads(), "one reporter for generation A");
            IGuiceContext.instance().destroy();
            assertEquals(0, reporterThreads(), "reporter closed at destroy");
            String lines = stubA.awaitText("gen-a.ops", 5);
            assertNotNull(lines, "closing the reporter flushes a final report to A's loopback endpoint");

            set("METRICS_GRAPHITE_PORT", String.valueOf(stubB.port()));
            set("METRICS_GRAPHITE_PREFIX", "gen-b");
            var second = start().getInstance(MetricRegistry.class);
            assertNotSame(first, second);
            second.counter("ops").inc(9);
            assertEquals(1, reporterThreads(), "exactly one reporter for generation B");
            IGuiceContext.instance().destroy();
            assertEquals(0, reporterThreads());
            String bLines = stubB.awaitText("gen-b.ops", 5);
            assertNotNull(bLines);
            assertTrue(bLines.contains("gen-b.ops.count 9"), bLines);
            assertFalse(bLines.contains("gen-a"), "B never reports under A's prefix");
            assertFalse(stubA.text().contains("gen-b"), "A's endpoint is not used by B");
        }
    }

    /** Minimal plaintext Graphite receiver bound to loopback. */
    private static final class GraphiteStub implements AutoCloseable {
        private final ServerSocket server;
        private final List<String> received = new CopyOnWriteArrayList<>();
        private final AtomicInteger connections = new AtomicInteger();

        GraphiteStub() throws Exception {
            server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(() -> {
                try {
                    while (!server.isClosed()) {
                        Socket socket = server.accept();
                        connections.incrementAndGet();
                        Thread.ofVirtual().start(() -> read(socket));
                    }
                } catch (Exception closed) {
                    // stub shut down
                }
            });
        }

        private void read(Socket socket) {
            try (socket) {
                var buffer = new ByteArrayOutputStream();
                socket.getInputStream().transferTo(buffer);
                received.add(buffer.toString(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // connection closed by the reporter
            }
        }

        int port() {
            return server.getLocalPort();
        }

        String text() {
            return String.join("", received);
        }

        String awaitText(String needle, int seconds) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                if (text().contains(needle)) return text();
                Thread.sleep(25);
            }
            return null;
        }

        @Override
        public void close() throws Exception {
            server.close();
        }
    }
}
