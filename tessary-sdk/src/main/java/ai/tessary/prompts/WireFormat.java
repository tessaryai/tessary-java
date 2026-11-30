// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The {@code /v1/prompts} JSON shapes: snake_case objects inside a {@code data} envelope. */
final class WireFormat {

    private WireFormat() {}

    /**
     * A prompt from a PublicPrompt object. A body without a usable name, version, type or body is a transport error, so
     * a fetch falls back instead of failing in the caller.
     */
    static Prompt prompt(Map<String, @Nullable Object> data) {
        Object name = data.get("name");
        Object version = data.get("version");
        Object type = data.get("type");
        Object body = data.get("body");
        if (!(name instanceof String n)
                || !(version instanceof Long v)
                || v < 0
                || v > Integer.MAX_VALUE
                || !("text".equals(type) || "chat".equals(type))) {
            throw unusable();
        }
        PromptMetadata metadata = new PromptMetadata(
                n,
                v.intValue(),
                stringMap(data.get("config")),
                strings(data.get("labels")),
                strings(data.get("tags")),
                data.get("commit_message") instanceof String m ? m : null,
                false);
        if ("text".equals(type)) {
            if (!(body instanceof String text)) {
                throw unusable();
            }
            return new TextPrompt(metadata, text);
        }
        if (!(body instanceof List<?> items)) {
            throw unusable();
        }
        List<ChatItem> chat = new ArrayList<>(items.size());
        for (Object item : items) {
            ChatItem parsed = chatItem(item);
            if (parsed == null) {
                throw unusable();
            }
            chat.add(parsed);
        }
        return new ChatPrompt(metadata, chat);
    }

    private static @Nullable ChatItem chatItem(@Nullable Object item) {
        if (!(item instanceof Map<?, ?> map)) {
            return null;
        }
        if ("placeholder".equals(map.get("type"))) {
            return map.get("name") instanceof String name && !name.isEmpty() ? new Placeholder(name) : null;
        }
        if (map.get("role") instanceof String role && map.get("content") instanceof String content) {
            return new ChatMessage(role, content);
        }
        return null;
    }

    static List<Map<String, String>> chatToWire(List<ChatItem> items) {
        List<Map<String, String>> wire = new ArrayList<>(items.size());
        for (ChatItem item : items) {
            Map<String, String> entry = new LinkedHashMap<>();
            if (item instanceof ChatMessage message) {
                entry.put("role", message.role());
                entry.put("content", message.content());
            } else {
                entry.put("type", "placeholder");
                entry.put("name", ((Placeholder) item).name());
            }
            wire.add(entry);
        }
        return wire;
    }

    static PromptPage page(Map<String, @Nullable Object> data) {
        if (!(data.get("items") instanceof List<?> items)) {
            throw unusable();
        }
        List<PromptSummary> summaries = new ArrayList<>(items.size());
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> map) || !(map.get("name") instanceof String name)) {
                throw unusable();
            }
            List<Integer> versions = new ArrayList<>();
            if (map.get("versions") instanceof List<?> raw) {
                for (Object v : raw) {
                    if (v instanceof Long l) {
                        versions.add(l.intValue());
                    }
                }
            }
            summaries.add(new PromptSummary(
                    name,
                    map.get("type") instanceof String t ? t : "text",
                    List.copyOf(versions),
                    strings(map.get("labels")),
                    strings(map.get("tags")),
                    instant(map.get("updated_at")),
                    stringMap(map.get("latest_config"))));
        }
        return new PromptPage(
                List.copyOf(summaries),
                (int) number(data.get("page"), 1),
                (int) number(data.get("limit"), summaries.size()),
                number(data.get("total"), summaries.size()));
    }

    private static long number(@Nullable Object value, long otherwise) {
        return value instanceof Long l ? l : otherwise;
    }

    private static Instant instant(@Nullable Object value) {
        if (value instanceof String s) {
            try {
                return OffsetDateTime.parse(s).toInstant();
            } catch (DateTimeParseException e) {
                try {
                    return Instant.parse(s);
                } catch (DateTimeParseException ignored) {
                    // falls through
                }
            }
        }
        return Instant.EPOCH;
    }

    private static List<String> strings(@Nullable Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String s) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, @Nullable Object> stringMap(@Nullable Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, @Nullable Object> out = new LinkedHashMap<>();
        map.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static PromptTransportException unusable() {
        return new PromptTransportException("The server answered 2xx without a usable name, version, type or body");
    }
}
