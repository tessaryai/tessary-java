// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A chat prompt: messages and placeholders. */
public final class ChatPrompt implements Prompt {

    private final PromptMetadata metadata;
    private final List<ChatItem> body;

    ChatPrompt(PromptMetadata metadata, List<ChatItem> body) {
        this.metadata = metadata;
        this.body = List.copyOf(body);
    }

    /** A fallback built from your own messages: version 0, never cached, never linked. */
    public static ChatPrompt fallback(String name, List<? extends ChatItem> body) {
        return new ChatPrompt(PromptMetadata.fallback(name), List.copyOf(body));
    }

    /** The messages and placeholders, with {@code {{variables}}} as written. */
    public List<ChatItem> body() {
        return body;
    }

    /**
     * Every message with each given variable replaced. A placeholder whose variable is a {@code List<ChatMessage>} is
     * replaced by those messages, compiled too; any other placeholder stays in the result.
     */
    public List<ChatItem> compile(Map<String, ? extends @Nullable Object> variables) {
        List<ChatItem> out = new ArrayList<>(body.size());
        for (ChatItem item : body) {
            if (item instanceof ChatMessage message) {
                out.add(render(message, variables));
            } else {
                Placeholder placeholder = (Placeholder) item;
                Object fill = variables.get(placeholder.name());
                if (fill instanceof List<?> messages) {
                    for (Object entry : messages) {
                        if (!(entry instanceof ChatMessage message)) {
                            throw new IllegalArgumentException("The value for placeholder '" + placeholder.name()
                                    + "' must be a List<ChatMessage>");
                        }
                        out.add(render(message, variables));
                    }
                } else {
                    out.add(placeholder);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * {@link #compile(Map)} for a caller that needs plain messages.
     *
     * @throws IllegalArgumentException when a placeholder is left unfilled
     */
    public List<ChatMessage> compileMessages(Map<String, ? extends @Nullable Object> variables) {
        List<ChatMessage> out = new ArrayList<>();
        for (ChatItem item : compile(variables)) {
            if (item instanceof Placeholder placeholder) {
                throw new IllegalArgumentException(
                        "Placeholder '" + placeholder.name() + "' has no List<ChatMessage> value");
            }
            out.add((ChatMessage) item);
        }
        return List.copyOf(out);
    }

    private static ChatMessage render(ChatMessage message, Map<String, ? extends @Nullable Object> variables) {
        return new ChatMessage(message.role(), Templates.render(message.content(), variables));
    }

    @Override
    public List<String> variables() {
        List<String> seen = new ArrayList<>();
        for (ChatItem item : body) {
            if (item instanceof ChatMessage message) {
                Templates.scan(message.content(), seen);
            }
        }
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
        return "chat";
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
        return o instanceof ChatPrompt other && metadata.equals(other.metadata) && body.equals(other.body);
    }

    @Override
    public int hashCode() {
        return Objects.hash(metadata, body);
    }

    @Override
    public String toString() {
        return "ChatPrompt{name=" + name() + ", version=" + version() + (isFallback() ? ", fallback" : "") + "}";
    }
}
