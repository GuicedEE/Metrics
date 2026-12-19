// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.guicedee.client.IGuiceContext;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class MetricsRestartTest {
    @Test
    void resetsOwnedCountersAndPreservesCallerRegistry() throws Exception {
        Map<String, String> original = new HashMap<>();
        var callerRegistry = new MetricRegistry();
        var context = IGuiceContext.instance();
        String caller = "metrics-reset-caller";
        String owned = "metrics-reset-owned";
        try {
            SharedMetricRegistries.add(caller, callerRegistry);
            callerRegistry.counter("caller").inc(2);
            set(original, "GUICEDEE_DISCOVERY_MODE", "spi");
            set(original, "HTTP_ENABLED", "false");
            set(original, "METRICS_ENABLED", "true");
            set(original, "METRICS_JMX_ENABLED", "false");
            set(original, "METRICS_GRAPHITE_ENABLED", "false");
            set(original, "METRICS_PROMETHEUS_ENABLED", "false");
            set(original, "METRICS_REGISTRY_NAME", owned);
            var first = start(context);
            first.counter("owned").inc();
            context.destroy();
            assertFalse(SharedMetricRegistries.names().contains(owned));

            set(original, "METRICS_ENABLED", "false");
            var second = start(context);
            assertNotSame(first, second);
            assertEquals(0, second.counter("owned").getCount());
            context.destroy();
            assertFalse(SharedMetricRegistries.names().contains(owned));

            System.setProperty("METRICS_REGISTRY_NAME", caller);
            assertSame(callerRegistry, start(context));
            context.destroy();
            assertSame(callerRegistry, SharedMetricRegistries.getOrCreate(caller));
            assertEquals(2, callerRegistry.counter("caller").getCount());
        } finally {
            context.destroy();
            SharedMetricRegistries.remove(caller);
            SharedMetricRegistries.remove(owned);
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    private static void set(Map<String, String> original, String key, String value) {
        if (!original.containsKey(key)) original.put(key, System.setProperty(key, value));
        else System.setProperty(key, value);
    }

    private static MetricRegistry start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(MetricsRestartTest.class);
        var injector = context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return injector.getInstance(MetricRegistry.class);
    }
}
