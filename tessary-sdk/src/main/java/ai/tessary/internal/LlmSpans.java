// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Whether a span is an LLM call, the way Tessary's ingest decides it, so the call site lands on exactly the spans
 * ingest treats as one. Reads the GenAI conventions first, then the OpenInference and OpenLLMetry ones. Not part of the
 * public API.
 */
public final class LlmSpans {

    private static final Set<String> LLM_OPERATIONS = Set.of("chat", "text_completion", "generate_content");

    private static final Set<String> OTHER_OPERATIONS = Set.of(
            "invoke_agent",
            "create_agent",
            "invoke_workflow",
            "execute_tool",
            "embeddings",
            "retrieval",
            "rerank",
            "guardrail",
            "plan",
            "reasoning",
            "handoff",
            // The Vercel AI SDK's decision operation wraps model calls that get their own chat spans.
            "decide");

    private static final Map<String, String> OPENINFERENCE_OPERATIONS = Map.of(
            "LLM", "chat",
            "AGENT", "invoke_agent",
            "TOOL", "execute_tool",
            "RETRIEVER", "retrieval",
            "RERANKER", "retrieval",
            "EMBEDDING", "embeddings",
            "CHAIN", "invoke_workflow");

    private static final Map<String, String> TRACELOOP_OPERATIONS = Map.of(
            "llm", "chat",
            "agent", "invoke_agent",
            "tool", "execute_tool",
            "workflow", "invoke_workflow",
            "task", "invoke_workflow");

    private static final AttributeKey<String> OPERATION = AttributeKey.stringKey("gen_ai.operation.name");
    private static final AttributeKey<String> REQUEST_MODEL = AttributeKey.stringKey("gen_ai.request.model");
    private static final AttributeKey<String> OPENINFERENCE_KIND = AttributeKey.stringKey("openinference.span.kind");
    private static final AttributeKey<String> OPENINFERENCE_MODEL = AttributeKey.stringKey("llm.model_name");
    private static final AttributeKey<String> TRACELOOP_KIND = AttributeKey.stringKey("traceloop.span.kind");
    private static final Set<String> OPENINFERENCE_MARKERS =
            Set.of("openinference.span.kind", "llm.model_name", "llm.input_messages", "llm.output_messages");

    private LlmSpans() {}

    public static boolean isLlmCall(Attributes attributes) {
        String operation;
        String model;
        if (hasOpenInferenceMarker(attributes)) {
            String kind = attributes.get(OPENINFERENCE_KIND);
            operation = kind == null
                    ? null
                    : OPENINFERENCE_OPERATIONS.get(kind.strip().toUpperCase(Locale.ROOT));
            model = attributes.get(OPENINFERENCE_MODEL);
        } else {
            operation = nonBlank(attributes.get(OPERATION));
            if (operation == null) {
                String kind = attributes.get(TRACELOOP_KIND);
                if (kind != null) {
                    operation = TRACELOOP_OPERATIONS.get(kind.strip().toLowerCase(Locale.ROOT));
                }
            }
            model = attributes.get(REQUEST_MODEL);
        }
        if (operation != null && LLM_OPERATIONS.contains(operation)) {
            return true;
        }
        if (operation != null && (OTHER_OPERATIONS.contains(operation) || operation.contains("memory"))) {
            return false;
        }
        return nonBlank(model) != null;
    }

    private static boolean hasOpenInferenceMarker(Attributes attributes) {
        boolean[] found = {false};
        attributes.forEach((key, value) -> {
            String name = key.getKey();
            if (OPENINFERENCE_MARKERS.contains(name)
                    || name.startsWith("llm.input_messages.")
                    || name.startsWith("llm.output_messages.")) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static @Nullable String nonBlank(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
