// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations;

import com.guicedee.client.utils.Discovery;
import com.guicedee.client.services.lifecycle.IGuicePreStartup;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.codahale.metrics.graphite.GraphiteReporter;
import com.guicedee.metrics.Match;
import com.guicedee.metrics.MetricsOptions;
import io.vertx.core.Future;
import lombok.Getter;

import com.codahale.metrics.Metric;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Pre-startup hook that discovers {@link MetricsOptions} from the classpath
 * and makes the resolved options available to other metrics components.
 */
public class MetricsPreStartup implements IGuicePreStartup<MetricsPreStartup>, IGuicePreDestroy<MetricsPreStartup> {

    private static final String DEFAULT_VERTX_NAME = "vertx";

    @Getter
    private static volatile MetricsOptions options;
    private static final Map<String, MetricRegistry> ownedRegistries = new LinkedHashMap<>();
    private static final Set<MetricRegistry> callerRegistries = Collections.newSetFromMap(new IdentityHashMap<>());
    private static GraphiteReporter reporter;
    private static final List<TrackedMetric> trackedMetrics = new ArrayList<>();

    private record TrackedMetric(MetricRegistry registry, String name, Metric metric) {}

    public static synchronized MetricRegistry registry() {
        String name = options == null ? DEFAULT_VERTX_NAME : options.registryName();
        if (name == null || name.isEmpty()) name = DEFAULT_VERTX_NAME;
        var owned = ownedRegistries.get(name);
        if (owned != null) return owned;
        var created = new MetricRegistry();
        var existing = SharedMetricRegistries.add(name, created);
        if (existing != null) {
            callerRegistries.add(existing);
            return existing;
        }
        ownedRegistries.put(name, created);
        return created;
    }

    static synchronized void reportWith(GraphiteReporter started) {
        // A second start without a destroy must not leave the first reporter thread running.
        if (reporter != null && reporter != started) reporter.close();
        reporter = started;
    }

    /**
     * Records a gauge registered through the MicroProfile facade so destroy can unregister it. Gauges hold
     * generation-owned objects and cannot be re-registered by name, so a registry that outlives the generation
     * (a caller-supplied one) would otherwise keep the old gauge and reject the next generation's registration.
     * Internal use by {@code MPMetricRegistry}.
     *
     * @param registry the Dropwizard registry the gauge was registered on
     * @param name     the registered name
     * @param gauge    the registered gauge
     */
    public static synchronized void trackGauge(MetricRegistry registry, String name, Metric gauge) {
        trackMetric(registry, name, gauge);
    }

    /**
     * Uses Dropwizard's metric factory to identify metrics first installed through the MicroProfile facade.
     * The caller's shared registry survives destroy, so the installed instance is tracked for removal.
     */
    public static synchronized <T extends Metric> T getOrRegister(
            MetricRegistry registry, String name, Function<MetricRegistry.MetricSupplier<T>, T> lookup,
            Supplier<T> factory) {
        // A facade obtained earlier can still write to its caller registry after the configured name changes.
        if (!callerRegistries.contains(registry)) {
            return lookup.apply(factory::get);
        }

        class Creation implements MetricRegistry.MetricSupplier<T> {
            private T candidate;

            @Override
            public T newMetric() {
                candidate = factory.get();
                return candidate;
            }
        }

        var creation = new Creation();
        T metric = lookup.apply(creation);
        if (creation.candidate != null && metric == creation.candidate) {
            trackMetric(registry, name, metric);
        }
        return metric;
    }

    private static void trackMetric(MetricRegistry registry, String name, Metric metric) {
        trackedMetrics.removeIf(tracked -> tracked.registry().getMetrics().get(tracked.name()) != tracked.metric());
        trackedMetrics.add(new TrackedMetric(registry, name, metric));
    }

    @Override
    public void onDestroy() {
        reset();
    }

    private static synchronized void reset() {
        try {
            for (var tracked : trackedMetrics) {
                if (tracked.registry().getMetrics().get(tracked.name()) == tracked.metric()) {
                    tracked.registry().remove(tracked.name());
                }
            }
            trackedMetrics.clear();
            if (reporter != null) reporter.close();
        } finally {
            ownedRegistries.forEach((name, registry) -> {
                if (SharedMetricRegistries.names().contains(name)
                        && SharedMetricRegistries.getOrCreate(name) == registry) {
                    SharedMetricRegistries.remove(name);
                }
            });
            reporter = null;
            callerRegistries.clear();
            ownedRegistries.clear();
            options = null;
        }
    }

    @Override
    public Integer shutdownSortOrder() {
        return Integer.MAX_VALUE - 250;
    }

    /**
     * Scans for {@link MetricsOptions} annotations and initializes the configuration.
     *
     * @return a list of futures representing startup completion
     */
    @Override
    public List<Future<Boolean>> onStartup() {
        configure();
        return List.of(Future.succeededFuture(true));
    }

    private static synchronized void configure() {
        var process = Discovery.processConfigurationModule();
        MetricsOptions annotation = process.isPresent()
                ? Discovery.processAnnotation(MetricsOptions.class, process.orElseThrow())
                        .orElseThrow(() ->
                                new IllegalStateException("No metrics configuration declared in the process module"))
                : Discovery.annotations(MetricsOptions.class).stream()
                        .findFirst()
                        .orElse(null);
        options = new MetricsOptions() {
            @Override
            public Class<? extends java.lang.annotation.Annotation> annotationType() {
                return MetricsOptions.class;
            }

            @Override
            public boolean enabled() {
                return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                        "METRICS_ENABLED", String.valueOf((annotation == null ? true : annotation.enabled()))));
            }

            @Override
            public String registryName() {
                return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                        "METRICS_REGISTRY_NAME", (annotation == null ? DEFAULT_VERTX_NAME : annotation.registryName()));
            }

            @Override
            public boolean jmxEnabled() {
                return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                        "METRICS_JMX_ENABLED", String.valueOf((annotation == null ? true : annotation.jmxEnabled()))));
            }

            @Override
            public String jmxDomain() {
                return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                        "METRICS_JMX_DOMAIN", (annotation == null ? DEFAULT_VERTX_NAME : annotation.jmxDomain()));
            }

            @Override
            public String baseName() {
                return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                        "METRICS_BASE_NAME", (annotation == null ? DEFAULT_VERTX_NAME : annotation.baseName()));
            }

            @Override
            public Match[] monitoredEventBusHandlers() {
                return (annotation == null ? new Match[0] : annotation.monitoredEventBusHandlers());
            }

            @Override
            public Match[] monitoredHttpServerUris() {
                return (annotation == null ? new Match[0] : annotation.monitoredHttpServerUris());
            }

            @Override
            public Match[] monitoredHttpServerRoutes() {
                return (annotation == null ? new Match[0] : annotation.monitoredHttpServerRoutes());
            }

            @Override
            public Match[] monitoredHttpClientEndpoints() {
                return (annotation == null ? new Match[0] : annotation.monitoredHttpClientEndpoints());
            }

            @Override
            public GraphiteOptions graphite() {
                GraphiteOptions graphite = (annotation == null ? null : annotation.graphite());
                return new GraphiteOptions() {
                    @Override
                    public Class<? extends java.lang.annotation.Annotation> annotationType() {
                        return GraphiteOptions.class;
                    }

                    @Override
                    public boolean enabled() {
                        return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_GRAPHITE_ENABLED",
                                String.valueOf((graphite == null ? false : graphite.enabled()))));
                    }

                    @Override
                    public String host() {
                        return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_GRAPHITE_HOST", (graphite == null ? "localhost" : graphite.host()));
                    }

                    @Override
                    public int port() {
                        return Integer.parseInt(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_GRAPHITE_PORT", String.valueOf((graphite == null ? 2003 : graphite.port()))));
                    }

                    @Override
                    public String prefix() {
                        return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_GRAPHITE_PREFIX", (graphite == null ? "" : graphite.prefix()));
                    }
                };
            }

            @Override
            public PrometheusOptions prometheus() {
                PrometheusOptions prometheus = (annotation == null ? null : annotation.prometheus());
                return new PrometheusOptions() {
                    @Override
                    public Class<? extends java.lang.annotation.Annotation> annotationType() {
                        return PrometheusOptions.class;
                    }

                    @Override
                    public boolean enabled() {
                        return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_PROMETHEUS_ENABLED",
                                String.valueOf((prometheus == null ? false : prometheus.enabled()))));
                    }

                    @Override
                    public String endpoint() {
                        return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_PROMETHEUS_ENDPOINT",
                                (prometheus == null ? "/metrics" : prometheus.endpoint()));
                    }

                    @Override
                    public int port() {
                        return Integer.parseInt(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                                "METRICS_PROMETHEUS_PORT",
                                String.valueOf((prometheus == null ? -1 : prometheus.port()))));
                    }
                };
            }
        };
    }

    /**
     * Returns the sort order for this pre-startup hook.
     *
     * @return the sort order value
     */
    @Override
    public Integer sortOrder() {
        // Resolve metrics before Hazelcast (+37) and Vert.x (+38) compose runtime options.
        return Integer.MIN_VALUE + 36;
    }
}
