// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.test;

import com.guicedee.metrics.*;
import com.guicedee.metrics.implementations.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScopedDefaultsTest {
    @MetricMethod(name = "before", tags = {"kind=first"})
    private void sample() {}

    @MetricsOptions(monitoredHttpServerUris = {@Match(value = "/before")})
    static class App {}

    @Test
    void scopesNamesTagsAndIndexedMatchers() throws Exception {
        String key = "METRICS_METHOD_COM_GUICEDEE_METRICS_TEST_SCOPEDDEFAULTSTEST_SAMPLE_";
        String uri = "METRICS_MONITORED_HTTP_SERVER_URIS";
        var method = getClass().getDeclaredMethod("sample");
        var metric = method.getAnnotation(MetricMethod.class);
        var match = App.class.getAnnotation(MetricsOptions.class).monitoredHttpServerUris()[0];
        var saved = (java.util.Properties) System.getProperties().clone();
        try {
            System.setProperty(key + "NAME", "after");
            System.setProperty(key + "TAGS", "kind=second,zone=east");
            System.setProperty(uri + "_0_VALUE", "/after");
            System.setProperty(uri + "_0_TYPE", "regex");
            System.setProperty(uri + "_0_ALIAS", "orders");
            assertEquals("after", MetricMethodInterceptor.metricName(method, metric, new Object[0]));
            assertEquals("second", MetricMethodInterceptor.metricTags(method, metric.tags())[0].getTagValue());
            var resolved = MetricsVertxConfigurator.resolveMatch(uri, 0, match);
            assertEquals("/after", resolved.getValue());
            assertEquals("orders", resolved.getAlias());
            assertEquals(io.vertx.ext.dropwizard.MatchType.REGEX, resolved.getType());
            assertEquals("/before", MetricsVertxConfigurator.resolveMatch(uri, 1, match).getValue());
        } finally {
            System.setProperties(saved);
        }
    }
}
