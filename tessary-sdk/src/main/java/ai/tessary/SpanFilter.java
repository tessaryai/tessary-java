// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import io.opentelemetry.sdk.trace.ReadableSpan;
import java.util.List;
import java.util.Objects;

/**
 * Decides which spans reach Tessary. Called with each span as it ends; {@code false} keeps it out of Tessary's copy.
 * Your other exporters still receive every span. A filter that throws keeps the span out, and the error never reaches
 * your code.
 *
 * <p>Use it when the provider Tessary joins also carries spans Tessary has no use for, such as a web application's
 * HTTP and database spans:
 *
 * <pre>{@code
 * Tessary.builder().spanFilter(SpanFilter.instrumentationScopes("com.example.agents"))
 * }</pre>
 */
@FunctionalInterface
public interface SpanFilter {

    boolean shouldExport(ReadableSpan span);

    /**
     * Only spans from tracers named {@code name}, or under it: {@code "com.example"} matches the tracers
     * {@code com.example} and {@code com.example.agents}, not {@code com.examples}.
     */
    static SpanFilter instrumentationScopes(String... names) {
        List<String> scopes = List.of(names);
        if (scopes.isEmpty() || scopes.stream().anyMatch(name -> name.isBlank())) {
            throw new IllegalArgumentException("give at least one instrumentation scope name, none blank");
        }
        return span -> {
            String scope = span.getInstrumentationScopeInfo().getName();
            for (String name : scopes) {
                if (scope.equals(name) || scope.startsWith(name + ".")) {
                    return true;
                }
            }
            return false;
        };
    }

    /** Exports a span only when this filter and {@code other} both would. */
    default SpanFilter and(SpanFilter other) {
        Objects.requireNonNull(other, "other");
        return span -> shouldExport(span) && other.shouldExport(span);
    }
}
