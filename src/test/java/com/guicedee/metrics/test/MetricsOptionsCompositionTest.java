// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.guicedee.metrics.Match;
import com.guicedee.metrics.MetricsOptions;
import com.guicedee.metrics.implementations.MetricsPreStartup;
import com.guicedee.metrics.implementations.MetricsVertxConfigurator;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.eventbus.EventBusOptions;
import io.vertx.ext.dropwizard.DropwizardMetricsOptions;
import io.vertx.ext.dropwizard.MatchType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MetricsOptionsCompositionTest {
    @MetricsOptions(enabled = false, registryName = "composition-registry", jmxEnabled = false,
            jmxDomain = "composition.domain", baseName = "composition",
            monitoredEventBusHandlers = @Match("orders.created"),
            monitoredHttpServerUris = @Match(value = "/orders/.*", type = Match.MatchType.REGEX, alias = "orders"),
            monitoredHttpServerRoutes = @Match("/orders/:id"),
            monitoredHttpClientEndpoints = @Match(value = "inventory:8080", alias = "inventory"))
    private static class ConfiguredMatches {
    }

    @Test
    void retainsVertxAnnotationDefaults() throws NoSuchMethodException {
        for (String option : new String[]{"registryName", "jmxDomain", "baseName"}) {
            assertEquals("vertx", MetricsOptions.class.getMethod(option).getDefaultValue(), option);
        }
    }

    @Test
    void preservesPoolsAndBothEventBusAddresses() {
        var runtime = new VertxOptions()
                .setEventLoopPoolSize(2)
                .setWorkerPoolSize(7)
                .setEventBusOptions(new EventBusOptions()
                        .setHost("127.0.0.1")
                        .setPort(15801)
                        .setClusterPublicHost("127.0.0.2")
                        .setClusterPublicPort(15802));
        assertSame(runtime, new MetricsVertxConfigurator().options(runtime));
        assertEquals(2, runtime.getEventLoopPoolSize());
        assertEquals(7, runtime.getWorkerPoolSize());
        assertEquals("127.0.0.1", runtime.getEventBusOptions().getHost());
        assertEquals("127.0.0.2", runtime.getEventBusOptions().getClusterPublicHost());
        assertEquals(15801, runtime.getEventBusOptions().getPort());
        assertEquals(15802, runtime.getEventBusOptions().getClusterPublicPort());
        assertNotNull(runtime.getMetricsOptions());
    }

    @Test
    void mapsAllMatchCategoriesAndRetainsFallbackDefaults() throws ReflectiveOperationException {
        var field = MetricsPreStartup.class.getDeclaredField("options");
        field.setAccessible(true);
        var original = MetricsPreStartup.getOptions();
        try {
            var configurator = new MetricsVertxConfigurator();
            var builder = Vertx.builder();
            assertSame(builder, configurator.builder(builder));

            field.set(null, null);
            var defaults = assertInstanceOf(DropwizardMetricsOptions.class,
                    configurator.options(new VertxOptions()).getMetricsOptions());
            assertTrue(defaults.isEnabled());
            assertTrue(defaults.isJmxEnabled());
            assertEquals("vertx", defaults.getRegistryName());

            field.set(null, ConfiguredMatches.class.getAnnotation(MetricsOptions.class));
            var options = assertInstanceOf(DropwizardMetricsOptions.class,
                    configurator.options(new VertxOptions()).getMetricsOptions());
            assertFalse(options.isEnabled());
            assertFalse(options.isJmxEnabled());
            assertEquals("composition-registry", options.getRegistryName());
            assertEquals("composition.domain", options.getJmxDomain());
            assertEquals("composition", options.getBaseName());

            var eventBus = options.getMonitoredEventBusHandlers().getFirst();
            assertEquals("orders.created", eventBus.getValue());
            assertEquals(MatchType.EQUALS, eventBus.getType());
            assertNull(eventBus.getAlias());
            var uri = options.getMonitoredHttpServerUris().getFirst();
            assertEquals("/orders/.*", uri.getValue());
            assertEquals(MatchType.REGEX, uri.getType());
            assertEquals("orders", uri.getAlias());
            assertEquals("/orders/:id", options.getMonitoredHttpServerRoutes().getFirst().getValue());
            var endpoint = options.getMonitoredHttpClientEndpoint().getFirst();
            assertEquals("inventory:8080", endpoint.getValue());
            assertEquals("inventory", endpoint.getAlias());
        } finally {
            field.set(null, original);
        }
    }
}
