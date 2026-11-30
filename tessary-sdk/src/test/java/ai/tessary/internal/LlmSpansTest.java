// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.Attributes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LlmSpansTest {

    @ParameterizedTest
    @CsvSource({
        "gen_ai.operation.name, chat, true",
        "gen_ai.operation.name, text_completion, true",
        "gen_ai.operation.name, generate_content, true",
        "gen_ai.operation.name, invoke_agent, false",
        "gen_ai.operation.name, execute_tool, false",
        "gen_ai.operation.name, embeddings, false",
        "gen_ai.operation.name, search_memory, false",
        "gen_ai.operation.name, decide, false",
        "openinference.span.kind, LLM, true",
        "openinference.span.kind, agent, false",
        "traceloop.span.kind, llm, true",
        "traceloop.span.kind, tool, false",
    })
    void kindsTheWayIngestDoes(String key, String value, boolean llm) {
        assertThat(LlmSpans.isLlmCall(Attributes.builder().put(key, value).build()))
                .isEqualTo(llm);
    }

    @Test
    void aModelWithoutAnOperationIsAnLlmCall() {
        assertThat(LlmSpans.isLlmCall(
                        Attributes.builder().put("gen_ai.request.model", "m").build()))
                .isTrue();
        assertThat(LlmSpans.isLlmCall(
                        Attributes.builder().put("gen_ai.request.model", " ").build()))
                .isFalse();
        assertThat(LlmSpans.isLlmCall(Attributes.builder()
                        .put("llm.input_messages.0.message.role", "user")
                        .put("llm.model_name", "m")
                        .build()))
                .isTrue();
        assertThat(LlmSpans.isLlmCall(Attributes.empty())).isFalse();
    }

    @Test
    void anUnknownOperationFallsBackToTheModel() {
        assertThat(LlmSpans.isLlmCall(Attributes.builder()
                        .put("gen_ai.operation.name", "custom")
                        .put("gen_ai.request.model", "m")
                        .build()))
                .isTrue();
        assertThat(LlmSpans.isLlmCall(Attributes.builder()
                        .put("traceloop.span.kind", "unknown")
                        .build()))
                .isFalse();
    }
}
