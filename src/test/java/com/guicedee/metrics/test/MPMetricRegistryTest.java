// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.guicedee.metrics.implementations.mp.MPMetricRegistry;
import org.eclipse.microprofile.metrics.Counter;
import org.eclipse.microprofile.metrics.Metadata;
import org.eclipse.microprofile.metrics.MetricFilter;
import org.eclipse.microprofile.metrics.MetricID;
import org.eclipse.microprofile.metrics.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MPMetricRegistryTest {
    @Test
    void listsAndFiltersLiveMetricsByTypeAndTag() {
        var delegate = new com.codahale.metrics.MetricRegistry();
        var registry = new MPMetricRegistry(delegate, "application");
        var region = new Tag("region", "west");
        var tier = new Tag("tier", "edge");
        var requests = Metadata.builder().withName("requests").build();
        var size = Metadata.builder().withName("size").build();
        var latency = Metadata.builder().withName("latency").build();
        var pending = Metadata.builder().withName("pending").build();
        var requestId = new MetricID("requests", region, tier);
        var sizeId = new MetricID("size", region);
        var latencyId = new MetricID("latency", region);
        var pendingId = new MetricID("pending", region);

        registry.counter(requests).inc();
        registry.counter(requests, tier, null, region).inc(3);
        registry.histogram(size).update(2);
        registry.histogram(size, region).update(7);
        registry.timer(latency).update(Duration.ofMillis(2));
        registry.timer(latency, region).update(Duration.ofMillis(5));
        registry.gauge(pending, "four", String::length, region);
        registry.gauge(Metadata.builder().withName("available").build(), () -> 6, (Tag[]) null);

        var lookup = new MPMetricRegistry(delegate, "application");
        assertEquals("application", lookup.getScope());
        assertEquals(3, delegate.getCounters().get("requests;region=west;tier=edge").getCount());
        assertEquals(Set.of("requests", "size", "latency", "pending", "available"), lookup.getNames());
        assertEquals(8, lookup.getMetricIDs().size());
        assertEquals(lookup.getNames(), lookup.getMetadata().keySet());
        assertEquals("requests", lookup.getMetadata("requests").getName());
        assertEquals(lookup.getMetricIDs(), lookup.getMetrics().keySet());

        MetricFilter west = (id, metric) -> "west".equals(id.getTags().get("region"));
        assertEquals(Set.of(requestId, sizeId, latencyId, pendingId), lookup.getMetrics(west).keySet());
        assertEquals(Set.of(requestId), lookup.getMetrics(Counter.class, west).keySet());
        assertEquals(3, lookup.getMetric(requestId, Counter.class).getCount());
        assertEquals(2, lookup.getCounters().size());
        assertEquals(2, lookup.getHistograms().size());
        assertEquals(2, lookup.getTimers().size());
        assertEquals(Set.of(sizeId), lookup.getHistograms(west).keySet());
        assertEquals(7, lookup.getHistograms(west).get(sizeId).getSnapshot().getMax());
        assertEquals(Set.of(latencyId), lookup.getTimers(west).keySet());
        assertEquals(1, lookup.getTimers(west).get(latencyId).getCount());
        assertEquals(4, lookup.getGauge(pendingId).getValue());
        assertEquals(6, lookup.getGauge(new MetricID("available")).getValue());
        assertThrows(ClassCastException.class, () -> lookup.getMetric(sizeId, Counter.class));
        assertNull(lookup.getMetric(new MetricID("missing"), Counter.class));
    }

    @Test
    void removesTaggedMetricsWithoutTreatingLiteralNamesOrAliasesAsTagged() {
        var delegate = new com.codahale.metrics.MetricRegistry();
        var registry = new MPMetricRegistry(delegate, "application");
        var west = new Tag("region", "west");
        var east = new Tag("region", "east");
        var westId = new MetricID("events", west);
        var eastId = new MetricID("events", east);
        var alias = new MetricID("events.alias");
        var literalId = new MetricID("external;region=west");
        registry.counter(westId).inc(3);
        registry.counter(eastId).inc();
        registry.counter("events").inc();
        delegate.register(alias.getName(), delegate.getCounters().get("events;region=west"));
        delegate.counter(literalId.getName());

        assertEquals(Set.of(westId, eastId, alias, literalId, new MetricID("events")), registry.getMetricIDs());
        assertFalse(registry.remove(new MetricID("events;region=west")));
        assertTrue(registry.remove(westId));
        assertFalse(registry.remove(westId));
        assertEquals(3, registry.getCounter(alias).getCount());

        registry.removeMatching((id, metric) -> eastId.equals(id) && metric instanceof Counter);
        assertNull(registry.getCounter(eastId));
        assertTrue(registry.remove("events"));
        assertFalse(registry.remove("events"));
        assertEquals(Set.of(alias, literalId), registry.getMetricIDs());
    }
}
