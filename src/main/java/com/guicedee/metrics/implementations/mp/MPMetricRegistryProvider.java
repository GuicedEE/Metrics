// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations.mp;

import com.guicedee.metrics.implementations.MetricsPreStartup;
import com.google.inject.Singleton;
import org.eclipse.microprofile.metrics.MetricRegistry;
import com.google.inject.Provider;

/**
 * Guice provider that creates a MicroProfile {@link MetricRegistry} backed by a
 * Dropwizard shared registry.
 */
@Singleton
public class MPMetricRegistryProvider implements Provider<MetricRegistry> {

    /**
     * {@inheritDoc}
     */
    @Override
    public MetricRegistry get() {
        return new MPMetricRegistry(MetricsPreStartup.registry(), MetricRegistry.APPLICATION_SCOPE);
    }
}
