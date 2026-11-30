// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Builds message content in the OpenTelemetry GenAI conventions' shape, for {@code gen_ai.input.messages},
 * {@code gen_ai.output.messages} and {@code gen_ai.system_instructions}: each message is a role and a list of typed
 * parts. The framework integrations share it, so every framework's content reads the same. Not part of the public API.
 */
public final class GenAiMessages {

    private final List<Map<String, @Nullable Object>> messages = new ArrayList<>();

    public static GenAiMessages create() {
        return new GenAiMessages();
    }

    /** Starts a message; add its parts with the returned builder. */
    public Message message(String role) {
        Message message = new Message(role);
        messages.add(message.wire);
        return message;
    }

    public boolean isEmpty() {
        return messages.isEmpty();
    }

    /** The messages as a JSON array. */
    public String toJson() {
        return Json.write(messages);
    }

    /** {@code gen_ai.system_instructions}: a JSON array of text parts. */
    public static String systemInstructions(List<String> texts) {
        List<Map<String, Object>> parts = new ArrayList<>(texts.size());
        for (String text : texts) {
            parts.add(textPart(text));
        }
        return Json.write(parts);
    }

    /** Tool arguments as JSON when they parse, else the string as sent. */
    public static @Nullable Object arguments(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Json.parse(raw);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    private static Map<String, Object> textPart(String text) {
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("type", "text");
        part.put("content", text);
        return part;
    }

    /** One message under construction. */
    public static final class Message {
        private final Map<String, @Nullable Object> wire = new LinkedHashMap<>();
        private final List<Map<String, @Nullable Object>> parts = new ArrayList<>();

        private Message(String role) {
            wire.put("role", role);
            wire.put("parts", parts);
        }

        public Message text(@Nullable String text) {
            if (text != null && !text.isEmpty()) {
                parts.add(new LinkedHashMap<>(textPart(text)));
            }
            return this;
        }

        public Message reasoning(@Nullable String text) {
            if (text != null && !text.isEmpty()) {
                Map<String, @Nullable Object> part = new LinkedHashMap<>();
                part.put("type", "reasoning");
                part.put("content", text);
                parts.add(part);
            }
            return this;
        }

        public Message toolCall(@Nullable String id, String name, @Nullable String arguments) {
            Map<String, @Nullable Object> part = new LinkedHashMap<>();
            part.put("type", "tool_call");
            if (id != null) {
                part.put("id", id);
            }
            part.put("name", name);
            Object parsed = arguments(arguments);
            if (parsed != null) {
                part.put("arguments", parsed);
            }
            parts.add(part);
            return this;
        }

        public Message toolCallResponse(@Nullable String id, @Nullable String response) {
            Map<String, @Nullable Object> part = new LinkedHashMap<>();
            part.put("type", "tool_call_response");
            if (id != null) {
                part.put("id", id);
            }
            part.put("response", response);
            parts.add(part);
            return this;
        }

        /** Output messages only: why the model stopped, such as {@code stop} or {@code tool_call}. */
        public Message finishReason(@Nullable String reason) {
            if (reason != null) {
                wire.put("finish_reason", reason);
            }
            return this;
        }
    }
}
