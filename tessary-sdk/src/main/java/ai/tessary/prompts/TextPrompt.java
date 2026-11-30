// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A text prompt: one template string. */
public final class TextPrompt implements Prompt {

    private final PromptMetadata metadata;
    private final String body;

    TextPrompt(PromptMetadata metadata, String body) {
        this.metadata = metadata;
        this.body = Objects.requireNonNull(body, "body");
    }

    /** A fallback built from your own text: version 0, never cached, never linked. */
    public static TextPrompt fallback(String name, String body) {
        return new TextPrompt(PromptMetadata.fallback(name), body);
    }

    /** The template, with {@code {{variables}}} as written. */
    public String body() {
        return body;
    }

    /** The template with each given variable replaced; a variable not given stays as written. */
    public String compile(Map<String, ? extends @Nullable Object> variables) {
        return Templates.render(body, variables);
    }

    /** The template unchanged, for a prompt without variables. */
    public String compile() {
        return compile(Map.of());
    }

    @Override
    public List<String> variables() {
        List<String> seen = new ArrayList<>();
        Templates.scan(body, seen);
        return List.copyOf(seen);
    }

    @Override
    public String name() {
        return metadata.name();
    }

    @Override
    public int version() {
        return metadata.version();
    }

    @Override
    public String type() {
        return "text";
    }

    @Override
    public Map<String, @Nullable Object> config() {
        return metadata.config();
    }

    @Override
    public List<String> labels() {
        return metadata.labels();
    }

    @Override
    public List<String> tags() {
        return metadata.tags();
    }

    @Override
    public @Nullable String commitMessage() {
        return metadata.commitMessage();
    }

    @Override
    public boolean isFallback() {
        return metadata.fallback();
    }

    @Override
    public boolean equals(@Nullable Object o) {
        return o instanceof TextPrompt other && metadata.equals(other.metadata) && body.equals(other.body);
    }

    @Override
    public int hashCode() {
        return Objects.hash(metadata, body);
    }

    @Override
    public String toString() {
        return "TextPrompt{name=" + name() + ", version=" + version() + (isFallback() ? ", fallback" : "") + "}";
    }
}
