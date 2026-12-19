// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations.mp;

import com.guicedee.metrics.implementations.MetricsPreStartup;
import org.eclipse.microprofile.metrics.*;
import org.eclipse.microprofile.metrics.Counter;
import org.eclipse.microprofile.metrics.Gauge;
import org.eclipse.microprofile.metrics.Histogram;
import org.eclipse.microprofile.metrics.Timer;

import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * MicroProfile {@link MetricRegistry} implementation backed by a Dropwizard {@link com.codahale.metrics.MetricRegistry}.
 */
public class MPMetricRegistry implements MetricRegistry {
    // Provider results over the same delegate share the IDs. Weak keys let retired registries
    // and removed metrics be collected without retaining their gauges or other state.
    private static final Map<com.codahale.metrics.MetricRegistry,
            Map<com.codahale.metrics.Metric, MetricID>> taggedIds = new WeakHashMap<>();

    private final com.codahale.metrics.MetricRegistry delegate;
    private final String scope;

    /**
     * Creates an MP metric registry wrapping the given Dropwizard registry.
     *
     * @param delegate the Dropwizard metric registry to delegate to
     * @param scope    the MicroProfile metric scope
     */
    public MPMetricRegistry(com.codahale.metrics.MetricRegistry delegate, String scope) {
        this.delegate = delegate;
        this.scope = scope;
    }

    private static MetricID metricId(String name, Tag... tags) {
        if (tags == null || tags.length == 0) {
            return new MetricID(name);
        }
        Tag[] metricTags = Arrays.stream(tags).filter(Objects::nonNull).toArray(Tag[]::new);
        return new MetricID(name, metricTags);
    }

    private void rememberTaggedId(MetricID id, com.codahale.metrics.Metric metric) {
        if (!id.getTags().isEmpty()) {
            synchronized (taggedIds) {
                taggedIds.computeIfAbsent(delegate, registry -> new WeakHashMap<>()).putIfAbsent(metric, id);
            }
        }
    }

    private MetricID registeredId(String qualifiedName, com.codahale.metrics.Metric metric) {
        MetricID id;
        synchronized (taggedIds) {
            var ids = taggedIds.get(delegate);
            id = ids == null ? null : ids.get(metric);
        }
        // A Dropwizard metric can also be registered separately under a different name.
        if (id != null && qualifiedName.equals(getQualifiedName(id))) {
            return id;
        }
        return new MetricID(qualifiedName);
    }

    /**
     * Builds a qualified metric name from a {@link MetricID}.
     *
     * @param metricID the metric ID containing name and tags
     * @return the qualified metric name
     */
    private String getQualifiedName(MetricID metricID) {
        String name = metricID.getName();
        Map<String, String> tags = metricID.getTags();
        if (tags == null || tags.isEmpty()) {
            return name;
        }
        StringBuilder sb = new StringBuilder(name);
        new TreeMap<>(tags).forEach((k, v) -> sb.append(";").append(k).append("=").append(v));
        return sb.toString();
    }

    private <T extends Number> Gauge<T> registerGauge(MetricID id, com.codahale.metrics.Gauge<T> gauge) {
        String qualifiedName = getQualifiedName(id);
        delegate.register(qualifiedName, gauge);
        MetricsPreStartup.trackGauge(delegate, qualifiedName, gauge);
        rememberTaggedId(id, gauge);
        return new MPGauge<>(gauge);
    }

    @Override
    public Counter counter(String name) {
        return counter(new MetricID(name));
    }

    @Override
    public Counter counter(String name, Tag... tags) {
        return counter(metricId(name, tags));
    }

    @Override
    public Counter counter(MetricID metricID) {
        String qualifiedName = getQualifiedName(metricID);
        var metric = MetricsPreStartup.getOrRegister(delegate, qualifiedName,
                supplier -> delegate.counter(qualifiedName, supplier), com.codahale.metrics.Counter::new);
        rememberTaggedId(metricID, metric);
        return new MPCounter(metric);
    }

    @Override
    public Counter counter(Metadata metadata) {
        return counter(metadata.getName());
    }

    @Override
    public Counter counter(Metadata metadata, Tag... tags) {
        return counter(metadata.getName(), tags);
    }

    @Override
    public <T, R extends Number> Gauge<R> gauge(String name, T object, Function<T, R> func, Tag... tags) {
        return gauge(metricId(name, tags), object, func);
    }

    @Override
    public <T, R extends Number> Gauge<R> gauge(MetricID metricID, T object, Function<T, R> func) {
        return registerGauge(metricID, () -> func.apply(object));
    }

    @Override
    public <T, R extends Number> Gauge<R> gauge(Metadata metadata, T object, Function<T, R> func, Tag... tags) {
        return gauge(metadata.getName(), object, func, tags);
    }

    @Override
    public <T extends Number> Gauge<T> gauge(String name, Supplier<T> supplier, Tag... tags) {
        return gauge(metricId(name, tags), supplier);
    }

    @Override
    public <T extends Number> Gauge<T> gauge(MetricID metricID, Supplier<T> supplier) {
        return registerGauge(metricID, supplier::get);
    }

    @Override
    public <T extends Number> Gauge<T> gauge(Metadata metadata, Supplier<T> supplier, Tag... tags) {
        return gauge(metadata.getName(), supplier, tags);
    }

    @Override
    public Histogram histogram(String name) {
        return histogram(new MetricID(name));
    }

    @Override
    public Histogram histogram(String name, Tag... tags) {
        return histogram(metricId(name, tags));
    }

    @Override
    public Histogram histogram(MetricID metricID) {
        String qualifiedName = getQualifiedName(metricID);
        var metric = MetricsPreStartup.getOrRegister(delegate, qualifiedName,
                supplier -> delegate.histogram(qualifiedName, supplier),
                () -> new com.codahale.metrics.Histogram(new com.codahale.metrics.ExponentiallyDecayingReservoir()));
        rememberTaggedId(metricID, metric);
        return new MPHistogram(metric);
    }

    @Override
    public Histogram histogram(Metadata metadata) {
        return histogram(metadata.getName());
    }

    @Override
    public Histogram histogram(Metadata metadata, Tag... tags) {
        return histogram(metadata.getName(), tags);
    }

    @Override
    public Timer timer(String name) {
        return timer(new MetricID(name));
    }

    @Override
    public Timer timer(String name, Tag... tags) {
        return timer(metricId(name, tags));
    }

    @Override
    public Timer timer(MetricID metricID) {
        String qualifiedName = getQualifiedName(metricID);
        var metric = MetricsPreStartup.getOrRegister(delegate, qualifiedName,
                supplier -> delegate.timer(qualifiedName, supplier), com.codahale.metrics.Timer::new);
        rememberTaggedId(metricID, metric);
        return new MPTimer(metric);
    }

    @Override
    public Timer timer(Metadata metadata) {
        return timer(metadata.getName());
    }

    @Override
    public Timer timer(Metadata metadata, Tag... tags) {
        return timer(metadata.getName(), tags);
    }

    @Override
    public Metric getMetric(MetricID metricID) {
        com.codahale.metrics.Metric metric = delegate.getMetrics().get(getQualifiedName(metricID));
        return wrap(metric);
    }

    /**
     * Wraps a Dropwizard metric into its MicroProfile equivalent.
     *
     * @param metric the Dropwizard metric to wrap
     * @return the wrapped MicroProfile metric, or {@code null} if unknown
     */
    private Metric wrap(com.codahale.metrics.Metric metric) {
        if (metric instanceof com.codahale.metrics.Counter) return new MPCounter((com.codahale.metrics.Counter) metric);
        if (metric instanceof com.codahale.metrics.Histogram)
            return new MPHistogram((com.codahale.metrics.Histogram) metric);
        if (metric instanceof com.codahale.metrics.Timer) return new MPTimer((com.codahale.metrics.Timer) metric);
        if (metric instanceof com.codahale.metrics.Gauge<?> gauge) return wrapGauge(gauge);
        return null;
    }

    private static Gauge<Number> wrapGauge(com.codahale.metrics.Gauge<?> gauge) {
        return new MPGauge<>(() -> (Number) gauge.getValue());
    }

    @Override
    public <T extends Metric> T getMetric(MetricID metricID, Class<T> clazz) {
        return clazz.cast(getMetric(metricID));
    }

    @Override
    public Counter getCounter(MetricID metricID) {
        return (Counter) getMetric(metricID);
    }

    @Override
    public Gauge<?> getGauge(MetricID metricID) {
        return (Gauge<?>) getMetric(metricID);
    }

    @Override
    public Histogram getHistogram(MetricID metricID) {
        return (Histogram) getMetric(metricID);
    }

    @Override
    public Timer getTimer(MetricID metricID) {
        return (Timer) getMetric(metricID);
    }

    @Override
    public Metadata getMetadata(String name) {
        return new MetadataBuilder().withName(name).build();
    }

    @Override
    public boolean remove(String name) {
        Objects.requireNonNull(name);
        boolean removed = false;
        for (var entry : delegate.getMetrics().entrySet()) {
            if (name.equals(registeredId(entry.getKey(), entry.getValue()).getName())) {
                removed |= delegate.remove(entry.getKey());
            }
        }
        return removed;
    }

    @Override
    public boolean remove(MetricID metricID) {
        String qualifiedName = getQualifiedName(metricID);
        var metric = delegate.getMetrics().get(qualifiedName);
        return metric != null && metricID.equals(registeredId(qualifiedName, metric))
                && delegate.remove(qualifiedName);
    }

    @Override
    public void removeMatching(MetricFilter filter) {
        delegate.removeMatching((name, metric) -> filter.matches(registeredId(name, metric), wrap(metric)));
    }

    @Override
    public SortedSet<String> getNames() {
        return getMetricIDs().stream().map(MetricID::getName).collect(Collectors.toCollection(TreeSet::new));
    }

    @Override
    public SortedSet<MetricID> getMetricIDs() {
        return delegate.getMetrics().entrySet().stream()
                .map(entry -> registeredId(entry.getKey(), entry.getValue()))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Override
    public SortedMap<MetricID, Gauge> getGauges() {
        return getGauges(MetricFilter.ALL);
    }

    @Override
    public SortedMap<MetricID, Gauge> getGauges(MetricFilter filter) {
        return delegate.getGauges().entrySet().stream()
                .map(entry -> Map.entry(registeredId(entry.getKey(), entry.getValue()), wrapGauge(entry.getValue())))
                .filter(entry -> filter.matches(entry.getKey(), entry.getValue()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (existing, replacement) -> replacement, TreeMap::new));
    }

    @Override
    public SortedMap<MetricID, Counter> getCounters() {
        return getCounters(MetricFilter.ALL);
    }

    @Override
    public SortedMap<MetricID, Counter> getCounters(MetricFilter filter) {
        SortedMap<MetricID, Counter> map = new TreeMap<>();
        delegate.getCounters().forEach((name, dwCounter) -> {
            MetricID id = registeredId(name, dwCounter);
            MPCounter counter = new MPCounter(dwCounter);
            if (filter.matches(id, counter)) {
                map.put(id, counter);
            }
        });
        return map;
    }

    @Override
    public SortedMap<MetricID, Histogram> getHistograms() {
        return getHistograms(MetricFilter.ALL);
    }

    @Override
    public SortedMap<MetricID, Histogram> getHistograms(MetricFilter filter) {
        SortedMap<MetricID, Histogram> map = new TreeMap<>();
        delegate.getHistograms().forEach((name, dwHistogram) -> {
            MetricID id = registeredId(name, dwHistogram);
            MPHistogram histogram = new MPHistogram(dwHistogram);
            if (filter.matches(id, histogram)) {
                map.put(id, histogram);
            }
        });
        return map;
    }

    @Override
    public SortedMap<MetricID, Timer> getTimers() {
        return getTimers(MetricFilter.ALL);
    }

    @Override
    public SortedMap<MetricID, Timer> getTimers(MetricFilter filter) {
        SortedMap<MetricID, Timer> map = new TreeMap<>();
        delegate.getTimers().forEach((name, dwTimer) -> {
            MetricID id = registeredId(name, dwTimer);
            MPTimer timer = new MPTimer(dwTimer);
            if (filter.matches(id, timer)) {
                map.put(id, timer);
            }
        });
        return map;
    }

    @Override
    public SortedMap<MetricID, Metric> getMetrics(MetricFilter filter) {
        SortedMap<MetricID, Metric> map = new TreeMap<>();
        delegate.getMetrics().forEach((name, dwMetric) -> {
            MetricID id = registeredId(name, dwMetric);
            Metric mpMetric = wrap(dwMetric);
            if (filter.matches(id, mpMetric)) {
                map.put(id, mpMetric);
            }
        });
        return map;
    }

    @Override
    public <T extends Metric> SortedMap<MetricID, T> getMetrics(Class<T> clazz, MetricFilter filter) {
        SortedMap<MetricID, T> map = new TreeMap<>();
        getMetrics(filter).forEach((id, metric) -> {
            if (clazz.isInstance(metric)) {
                map.put(id, clazz.cast(metric));
            }
        });
        return map;
    }

    @Override
    public Map<MetricID, Metric> getMetrics() {
        return getMetrics(MetricFilter.ALL);
    }

    @Override
    public Map<String, Metadata> getMetadata() {
        Map<String, Metadata> map = new HashMap<>();
        getNames().forEach(name -> map.put(name, getMetadata(name)));
        return map;
    }

    @Override
    public String getScope() {
        return scope;
    }
}
