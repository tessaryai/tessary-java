// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import ai.tessary.TessaryContext;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One version of a managed prompt, or a fallback built from your own text when {@link #isFallback()} is true. A
 * {@link TextPrompt} or a {@link ChatPrompt}. Immutable.
 */
public sealed interface Prompt permits TextPrompt, ChatPrompt {

    String name();

    /** The version number; {@code 0} for a fallback. */
    int version();

    /** {@code text} or {@code chat}. */
    String type();

    /** The model configuration stored with the version, such as {@code model} or {@code temperature}. */
    Map<String, @Nullable Object> config();

    /** The labels on this version, including {@code latest} on the highest one. */
    List<String> labels();

    List<String> tags();

    @Nullable
    String commitMessage();

    /** Whether this is the fallback you supplied rather than a version the server sent. */
    boolean isFallback();

    /** The {@code {{variable}}} names in first-seen order, each once. */
    List<String> variables();

    /** The span attributes that link a call to this version; empty for a fallback. */
    default Map<String, String> spanAttributes() {
        if (isFallback()) {
            return Map.of();
        }
        return Map.of("tessary.prompt.name", name(), "tessary.prompt.version", Integer.toString(version()));
    }

    /**
     * Links every span started in the returned scope to this version, on Tessary's copy. A fallback links nothing, even
     * inside another prompt's scope.
     *
     * <pre>{@code
     * try (Scope ignored = prompt.linked()) {
     *     reply = model.chat(prompt.compile(Map.of("store", "Acme")));
     * }
     * }</pre>
     */
    default Scope linked() {
        return TessaryContext.builder().prompt(this).makeCurrent();
    }

    /** Sets the link attributes on {@code span} and returns it, for code that sets attributes itself. */
    default Span link(Span span) {
        spanAttributes().forEach((key, value) -> span.setAttribute(AttributeKey.stringKey(key), value));
        return span;
    }

    /** {@link #link(Span)} on the current span. */
    default Span link() {
        return link(Span.current());
    }
}
