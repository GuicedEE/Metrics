// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.codahale.metrics.Gauge;
import com.codahale.metrics.MetricRegistry;
import com.guicedee.metrics.implementations.mp.MPMetricRegistry;
import org.eclipse.microprofile.metrics.MetricID;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MPGaugeLookupTest {
    @Test
    void filtersAndReadsLiveDropwizardGaugesThroughMicroProfile() {
        var delegate = new MetricRegistry();
        var value = new AtomicInteger(10);
        delegate.register("selected", (Gauge<Integer>) value::incrementAndGet);
        delegate.register("excluded", (Gauge<Long>) () -> 50L);
        var registry = new MPMetricRegistry(delegate, "application");
        var id = new MetricID("selected");

        var filtered = registry.getGauges((candidate, metric) -> id.equals(candidate));
        assertEquals(List.of(id), List.copyOf(filtered.keySet()));
        assertEquals(10, value.get(), "Listing gauges must not sample them");
        assertEquals(11, filtered.get(id).getValue());
        assertEquals(12, registry.getGauge(id).getValue());
        assertEquals(2, registry.getGauges().size());
    }
}
