// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A new prompt, or a new version of an existing one, for {@link PromptClient#create(CreatePromptRequest)}. */
public final class CreatePromptRequest {

    private final String name;
    private final String type;
    private final Object body;
    private final @Nullable Map<String, @Nullable Object> config;
    private final @Nullable List<String> labels;
    private final @Nullable List<String> tags;
    private final @Nullable String commitMessage;

    private CreatePromptRequest(Builder b) {
        this.name = b.name;
        this.type = b.type;
        this.body = b.body;
        this.config = b.config;
        this.labels = b.labels;
        this.tags = b.tags;
        this.commitMessage = b.commitMessage;
    }

    /** A text prompt. */
    public static Builder text(String name, String body) {
        return new Builder(name, "text", Objects.requireNonNull(body, "body"));
    }

    /** A chat prompt of messages and placeholders. */
    public static Builder chat(String name, List<? extends ChatItem> body) {
        List<ChatItem> items = List.copyOf(Objects.requireNonNull(body, "body"));
        return new Builder(name, "chat", items);
    }

    String name() {
        return name;
    }

    Map<String, @Nullable Object> toWire() {
        Map<String, @Nullable Object> wire = new LinkedHashMap<>();
        wire.put("name", name);
        wire.put("type", type);
        wire.put("body", type.equals("text") ? body : WireFormat.chatToWire(castItems(body)));
        if (config != null) {
            wire.put("config", config);
        }
        if (labels != null) {
            wire.put("labels", labels);
        }
        if (tags != null) {
            wire.put("tags", tags);
        }
        if (commitMessage != null) {
            wire.put("commit_message", commitMessage);
        }
        return wire;
    }

    @SuppressWarnings("unchecked")
    private static List<ChatItem> castItems(Object body) {
        return (List<ChatItem>) body;
    }

    public static final class Builder {
        private final String name;
        private final String type;
        private final Object body;
        private @Nullable Map<String, @Nullable Object> config;
        private @Nullable List<String> labels;
        private @Nullable List<String> tags;
        private @Nullable String commitMessage;

        private Builder(String name, String type, Object body) {
            this.name = PromptClient.checkName(name);
            this.type = type;
            this.body = body;
        }

        /** Model configuration stored with the version, such as {@code model} and {@code temperature}. */
        public Builder config(Map<String, ? extends @Nullable Object> config) {
            this.config = new LinkedHashMap<>(Objects.requireNonNull(config, "config"));
            return this;
        }

        /** Labels to move onto the new version, such as {@code staging}. */
        public Builder labels(List<String> labels) {
            this.labels = new ArrayList<>(Objects.requireNonNull(labels, "labels"));
            return this;
        }

        public Builder tags(List<String> tags) {
            this.tags = new ArrayList<>(Objects.requireNonNull(tags, "tags"));
            return this;
        }

        public Builder commitMessage(String commitMessage) {
            this.commitMessage = Objects.requireNonNull(commitMessage, "commitMessage");
            return this;
        }

        public CreatePromptRequest build() {
            return new CreatePromptRequest(this);
        }
    }
}
