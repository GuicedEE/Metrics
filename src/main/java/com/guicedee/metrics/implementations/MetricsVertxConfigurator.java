// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations;

import com.guicedee.metrics.Match;
import com.guicedee.metrics.MetricsOptions;
import com.guicedee.vertx.spi.VertxConfigurator;
import io.vertx.core.VertxBuilder;
import io.vertx.ext.dropwizard.DropwizardMetricsOptions;

import io.vertx.core.VertxOptions;

public class MetricsVertxConfigurator implements VertxConfigurator {
    @Override
    public VertxBuilder builder(VertxBuilder builder) {
        return builder;
    }

    @Override
    public VertxOptions options(VertxOptions runtime) {
        MetricsOptions options = MetricsPreStartup.getOptions();
        DropwizardMetricsOptions dwOptions = new DropwizardMetricsOptions();
        if (options != null) {
            dwOptions
                    .setEnabled(options.enabled())
                    .setRegistryName(options.registryName())
                    .setJmxEnabled(options.jmxEnabled())
                    .setJmxDomain(options.jmxDomain())
                    .setBaseName(options.baseName());

            matches("METRICS_MONITORED_EVENT_BUS_HANDLERS", options.monitoredEventBusHandlers(),
                    dwOptions::addMonitoredEventBusHandler);
            matches("METRICS_MONITORED_HTTP_SERVER_URIS", options.monitoredHttpServerUris(),
                    dwOptions::addMonitoredHttpServerUri);
            matches("METRICS_MONITORED_HTTP_SERVER_ROUTES", options.monitoredHttpServerRoutes(),
                    dwOptions::addMonitoredHttpServerRoute);
            matches("METRICS_MONITORED_HTTP_CLIENT_ENDPOINTS", options.monitoredHttpClientEndpoints(),
                    dwOptions::addMonitoredHttpClientEndpoint);
        } else {
            dwOptions.setEnabled(true).setRegistryName("vertx").setJmxEnabled(true);
        }
        return runtime.setMetricsOptions(dwOptions);
    }

    private static void matches(String key, Match[] declared,
            java.util.function.Consumer<io.vertx.ext.dropwizard.Match> add) {
        String override = com.guicedee.client.Environment.getSystemPropertyOrEnvironment(key);
        if (override != null) {
            if (override.isBlank()) return;
            var array = new io.vertx.core.json.JsonArray(override);
            for (int i = 0; i < array.size(); i++) {
                var json = array.getJsonObject(i);
                add.accept(match(json.getString("value"), json.getString("type", "EQUALS"), json.getString("alias")));
            }
            return;
        }
        for (int i = 0; i < declared.length; i++) {
            add.accept(resolveMatch(key, i, declared[i]));
        }
    }

    public static io.vertx.ext.dropwizard.Match resolveMatch(String key, int index, Match declared) {
        String prefix = key + "_" + index + "_";
        return match(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(prefix + "VALUE", declared.value()),
                com.guicedee.client.Environment.getSystemPropertyOrEnvironment(prefix + "TYPE", declared.type().name()),
                com.guicedee.client.Environment.getSystemPropertyOrEnvironment(prefix + "ALIAS", declared.alias()));
    }

    private static io.vertx.ext.dropwizard.Match match(String value, String type, String alias) {
        var match = new io.vertx.ext.dropwizard.Match();
        match.setValue(java.util.Objects.requireNonNull(value, "Match requires a value"));
        match.setType(io.vertx.ext.dropwizard.MatchType.valueOf(type.toUpperCase(java.util.Locale.ROOT)));
        if (alias != null && !alias.isEmpty()) match.setAlias(alias);
        return match;
    }
}
