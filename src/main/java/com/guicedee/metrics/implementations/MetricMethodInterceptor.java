// SPDX-License-Identifier: Apache-2.0
package com.guicedee.metrics.implementations;

import com.google.inject.Inject;
import com.google.inject.Provider;
import com.guicedee.client.Environment;
import com.guicedee.metrics.MetricMethod;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.eclipse.microprofile.metrics.MetricRegistry;
import org.eclipse.microprofile.metrics.Tag;

import java.lang.reflect.Method;

/**
 * Guice method interceptor for {@link MetricMethod}-annotated methods.
 *
 * <p>Increments a counter each time the annotated method is invoked. If the
 * method returns a numeric type, the current counter value is returned instead.</p>
 */
public class MetricMethodInterceptor implements MethodInterceptor {

    @Inject
    private Provider<MetricRegistry> registryProvider;

    /**
     * {@inheritDoc}
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Method method = invocation.getMethod();
        MetricMethod annotation = method.getAnnotation(MetricMethod.class);
        if (annotation == null) {
            annotation = method.getDeclaringClass().getAnnotation(MetricMethod.class);
        }

        String name = metricName(method, annotation, invocation.getArguments());
        MetricRegistry registry = registryProvider.get();
        if (registry == null) {
            return invocation.proceed();
        }

        var counter = registry.counter(name, metricTags(method, annotation.tags()));
        counter.inc();

        Object result = invocation.proceed();
        Class<?> returnType = method.getReturnType();
        if (returnType.equals(long.class) || returnType.equals(Long.class)) {
            return counter.getCount();
        }
        if (returnType.equals(int.class) || returnType.equals(Integer.class)) {
            return (int) counter.getCount();
        }
        if (returnType.equals(double.class)
                || returnType.equals(Double.class)) {
            return (double) counter.getCount();
        }
        if (returnType.equals(float.class) || returnType.equals(Float.class)) {
            return (float) counter.getCount();
        }

        return result;
    }

    private static String key(Method method, String suffix) {
        return "METRICS_METHOD_" + (method.getDeclaringClass().getName() + "_" + method.getName())
                .replaceAll("[^A-Za-z0-9]", "_").toUpperCase(java.util.Locale.ROOT) + "_" + suffix;
    }

    public static String metricName(Method method, MetricMethod annotation, Object[] arguments) {
        String name = Environment.getSystemPropertyOrEnvironment(key(method, "NAME"), annotation.name());
        for (Object argument : arguments) {
            if (argument instanceof String suffix) {
                if (!suffix.isEmpty()) {
                    return name.isEmpty() ? suffix : name + "." + suffix;
                }
                break;
            }
        }
        return name.isEmpty() ? method.getDeclaringClass().getName() + "." + method.getName() : name;
    }

    public static Tag[] metricTags(Method method, String[] configuredTags) {
        String override = Environment.getSystemPropertyOrEnvironment(key(method, "TAGS"));
        if (override != null) configuredTags = override.isBlank() ? new String[0] : override.split(",");
        Tag[] tags = new Tag[configuredTags.length];
        for (int i = 0; i < configuredTags.length; i++) {
            String tag = override == null ? Environment.resolveAnnotationValue(configuredTags[i]) : configuredTags[i].trim();
            int separator = tag.indexOf('=');
            tags[i] = separator > 0
                    ? new Tag(tag.substring(0, separator), tag.substring(separator + 1))
                    : new Tag(tag, "");
        }
        return tags;
    }
}
