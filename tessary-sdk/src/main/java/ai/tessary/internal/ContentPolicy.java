// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import ai.tessary.Redactor;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.AttributeType;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Decides what of a span's content reaches Tessary: the capture switch removes message content in the GenAI,
 * OpenInference and OpenLLMetry dialects, and the redactor rewrites or drops any value. Not part of the public API.
 */
public final class ContentPolicy {

    private static final Logger LOG = Logger.getLogger("ai.tessary");

    /** The OpenTelemetry Java instrumentations' switch, as a system property and as its environment variable. */
    public static final String CAPTURE_PROPERTY = "otel.instrumentation.genai.capture-message-content";

    public static final String CAPTURE_VARIABLE = "OTEL_INSTRUMENTATION_GENAI_CAPTURE_MESSAGE_CONTENT";

    private static final Set<String> CONTENT_KEYS = Set.of(
            // OpenTelemetry GenAI, current and earlier conventions
            "gen_ai.input.messages",
            "gen_ai.output.messages",
            "gen_ai.system_instructions",
            "gen_ai.tool.call.arguments",
            "gen_ai.tool.call.result",
            "gen_ai.prompt",
            "gen_ai.completion",
            "gen_ai.retrieval.query.text",
            "gen_ai.retrieval.documents",
            // OpenInference
            "input.value",
            "output.value",
            "llm.prompts",
            "llm.prompt_template.template",
            "llm.prompt_template.variables",
            "reranker.query",
            // OpenLLMetry
            "traceloop.entity.input",
            "traceloop.entity.output",
            // Errors often quote the prompt or a tool's input
            "exception.message",
            "exception.stacktrace");

    private static final List<String> CONTENT_PREFIXES = List.of(
            "gen_ai.prompt.", "gen_ai.completion.", "llm.input_messages", "llm.output_messages", "llm.prompts.");

    private static final List<String[]> CONTENT_INDEXED = List.of(
            new String[] {"retrieval.documents.", ".document.content"},
            new String[] {"embedding.embeddings.", ".embedding.text"},
            new String[] {"reranker.input_documents.", ".document.content"},
            new String[] {"reranker.output_documents.", ".document.content"});

    private static final Set<String> CONTENT_EVENTS = Set.of(
            "gen_ai.user.message",
            "gen_ai.system.message",
            "gen_ai.assistant.message",
            "gen_ai.tool.message",
            "gen_ai.choice",
            "gen_ai.content.prompt",
            "gen_ai.content.completion",
            "gen_ai.client.inference.operation.details");

    private final @Nullable Boolean captureContent;
    private final @Nullable Redactor redactor;
    // The policy whose value the JVM-wide switch holds, so only that policy ever clears it. Guarded by the class.
    private static @Nullable ContentPolicy propertyOwner;
    private static @Nullable String ownedValue;

    public ContentPolicy(@Nullable Boolean captureContent, @Nullable Redactor redactor) {
        this.captureContent = captureContent;
        this.redactor = redactor;
    }

    public static boolean isContent(String key) {
        if (CONTENT_KEYS.contains(key)) {
            return true;
        }
        for (String prefix : CONTENT_PREFIXES) {
            if (key.startsWith(prefix)) {
                return true;
            }
        }
        for (String[] indexed : CONTENT_INDEXED) {
            if (key.startsWith(indexed[0]) && key.endsWith(indexed[1])) {
                return true;
            }
        }
        return false;
    }

    public static boolean isContentEvent(String name) {
        return CONTENT_EVENTS.contains(name);
    }

    public @Nullable Boolean captureContent() {
        return captureContent;
    }

    /** Whether this policy changes spans at all, so an unchanged span is never copied. */
    public boolean changesSpans() {
        return Boolean.FALSE.equals(captureContent) || redactor != null;
    }

    private boolean stripContent() {
        return Boolean.FALSE.equals(captureContent);
    }

    /**
     * Whether instrumentations should record message content: this policy's switch when set, else the deployment's
     * {@code otel.instrumentation.genai.capture-message-content}, else off, as in the OpenTelemetry Java
     * instrumentations.
     */
    public boolean recordsContent() {
        if (captureContent != null) {
            return captureContent;
        }
        String value = System.getProperty(CAPTURE_PROPERTY);
        if (value == null) {
            value = System.getenv(CAPTURE_VARIABLE);
        }
        // Off unless turned on, as in the OpenTelemetry Java instrumentations.
        return value != null && value.strip().equalsIgnoreCase("true");
    }

    /**
     * Tells the OpenTelemetry Java instrumentations what to record through their standard switch. It is JVM-wide, so it
     * reaches the application's other backends too; a value the application or its deployment already set wins.
     * {@link #restoreSystemProperties()} undoes it.
     */
    public void configureSystemProperties() {
        if (captureContent == null) {
            return;
        }
        synchronized (ContentPolicy.class) {
            String current = System.getProperty(CAPTURE_PROPERTY);
            boolean setByTessary = current != null && propertyOwner != null && current.equals(ownedValue);
            if ((current != null && !setByTessary) || System.getenv(CAPTURE_VARIABLE) != null) {
                LOG.fine(() -> CAPTURE_PROPERTY + " is already set; tessary leaves it as it is");
                return;
            }
            // Unset, or set by an earlier Tessary: this policy takes it over, so closing the earlier one leaves it be.
            propertyOwner = this;
            ownedValue = captureContent.toString();
            System.setProperty(CAPTURE_PROPERTY, ownedValue);
        }
    }

    public void restoreSystemProperties() {
        synchronized (ContentPolicy.class) {
            if (propertyOwner != this) {
                return;
            }
            // Only a value this policy still owns is cleared; one the application changed since stays.
            if (ownedValue != null && ownedValue.equals(System.getProperty(CAPTURE_PROPERTY))) {
                System.clearProperty(CAPTURE_PROPERTY);
            }
            propertyOwner = null;
            ownedValue = null;
        }
    }

    /** The attributes Tessary receives; returns {@code attributes} itself when nothing changes. */
    public Attributes attributes(Attributes attributes) {
        if (!changesSpans() || attributes.isEmpty()) {
            return attributes;
        }
        AttributesBuilder kept = Attributes.builder();
        boolean[] changed = {false};
        attributes.forEach((key, value) -> {
            if (stripContent() && isContent(key.getKey())) {
                changed[0] = true;
                return;
            }
            Object shaped = value;
            if (redactor != null) {
                try {
                    shaped = redactor.redact(key.getKey(), value);
                    if (shaped != null && !shaped.equals(value)) {
                        changed[0] = true;
                    }
                } catch (Throwable e) {
                    // Any failure, an Error included (a regex overflowing the stack), drops the value: never sent
                    // unredacted, and never thrown into the application's span.end().
                    LOG.log(
                            Level.WARNING,
                            e,
                            () -> "tessary redactor threw on " + key.getKey() + "; the value was dropped");
                    changed[0] = true;
                    return;
                }
                if (shaped == null) {
                    changed[0] = true;
                    return;
                }
            }
            Object result = shaped;
            if (!put(kept, key, result)) {
                LOG.warning(
                        () -> "tessary redactor returned a " + result.getClass().getName() + " for " + key.getKey()
                                + ", which is not an attribute type; the value was dropped");
                changed[0] = true;
            }
        });
        return changed[0] ? kept.build() : attributes;
    }

    /**
     * With capture off the status keeps its code and loses its description, which often repeats an error message that
     * quotes the prompt or a tool's input. Returns {@code status} itself when nothing changes.
     */
    public StatusData status(StatusData status) {
        if (stripContent() && !status.getDescription().isEmpty()) {
            return status.getStatusCode() == StatusCode.ERROR
                    ? StatusData.error()
                    : StatusData.create(status.getStatusCode(), "");
        }
        return status;
    }

    /** Returns {@code events} itself when nothing changes. */
    public List<EventData> events(List<EventData> events) {
        if (!changesSpans() || events.isEmpty()) {
            return events;
        }
        List<EventData> shaped = new ArrayList<>(events.size());
        boolean changed = false;
        for (EventData event : events) {
            if (stripContent() && isContentEvent(event.getName())) {
                changed = true;
                continue;
            }
            Attributes kept = attributes(event.getAttributes());
            if (kept != event.getAttributes()) {
                changed = true;
                shaped.add(EventData.create(
                        event.getEpochNanos(),
                        event.getName(),
                        kept,
                        // Removed attributes were not dropped by limits; keep dropped_attributes_count true.
                        Math.max(
                                kept.size(),
                                event.getTotalAttributeCount()
                                        - (event.getAttributes().size() - kept.size()))));
            } else {
                shaped.add(event);
            }
        }
        return changed ? List.copyOf(shaped) : events;
    }

    @SuppressWarnings("unchecked")
    private static boolean put(AttributesBuilder builder, AttributeKey<?> original, Object value) {
        String name = original.getKey();
        if (value instanceof String s) {
            builder.put(AttributeKey.stringKey(name), s);
        } else if (value instanceof Boolean b) {
            builder.put(AttributeKey.booleanKey(name), b);
        } else if (value instanceof Long
                || value instanceof Integer
                || value instanceof Short
                || value instanceof Byte) {
            builder.put(AttributeKey.longKey(name), ((Number) value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            builder.put(AttributeKey.doubleKey(name), ((Number) value).doubleValue());
        } else if (value instanceof List<?> list) {
            return putList(builder, name, list, original.getType());
        } else {
            return false;
        }
        return true;
    }

    private static boolean putList(AttributesBuilder builder, String name, List<?> list, AttributeType hint) {
        if (list.isEmpty()) {
            switch (hint) {
                case BOOLEAN_ARRAY -> builder.put(AttributeKey.booleanArrayKey(name), List.of());
                case LONG_ARRAY -> builder.put(AttributeKey.longArrayKey(name), List.of());
                case DOUBLE_ARRAY -> builder.put(AttributeKey.doubleArrayKey(name), List.of());
                default -> builder.put(AttributeKey.stringArrayKey(name), List.of());
            }
            return true;
        }
        Object first = list.get(0);
        if (first instanceof String && all(list, String.class)) {
            builder.put(AttributeKey.stringArrayKey(name), cast(list));
        } else if (first instanceof Boolean && all(list, Boolean.class)) {
            builder.put(AttributeKey.booleanArrayKey(name), cast(list));
        } else if (first instanceof Long && all(list, Long.class)) {
            builder.put(AttributeKey.longArrayKey(name), cast(list));
        } else if (first instanceof Double && all(list, Double.class)) {
            builder.put(AttributeKey.doubleArrayKey(name), cast(list));
        } else {
            return false;
        }
        return true;
    }

    private static boolean all(List<?> list, Class<?> type) {
        for (Object item : list) {
            if (!type.isInstance(item)) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> cast(List<?> list) {
        return (List<T>) list;
    }
}
