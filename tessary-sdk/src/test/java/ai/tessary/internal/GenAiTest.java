// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GenAiTest {

    @ParameterizedTest
    @CsvSource({
        "OPEN_AI, openai",
        "openai, openai",
        "AZURE_OPEN_AI, azure.ai.openai",
        "ANTHROPIC, anthropic",
        "AMAZON_BEDROCK, aws.bedrock",
        "bedrock-converse, aws.bedrock",
        "GOOGLE_AI_GEMINI, gcp.gemini",
        "vertex_ai, gcp.vertex_ai",
        "GOOGLE_VERTEX_AI_ANTHROPIC, gcp.vertex_ai",
        "MISTRAL_AI, mistral_ai",
        "OLLAMA, ollama",
        "WATSONX, ibm.watsonx.ai",
        "COHERE, cohere",
        "deepseek, deepseek",
        "groq, groq",
        "perplexity, perplexity",
        "MICROSOFT_FOUNDRY, azure.ai.inference",
        "GITHUB_MODELS, github_models",
        "'Some Vendor', some_vendor",
    })
    void providerNamesUseTheConventionsValues(String framework, String expected) {
        assertThat(GenAi.providerName(framework)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "TOOL_EXECUTION, tool_call",
        "tool_calls, tool_call",
        "tool_use, tool_call",
        "function_call, tool_call",
        "max_tokens, length",
        "end_turn, stop",
        "stop_sequence, stop",
        "STOP, stop",
        "CONTENT_FILTER, content_filter",
    })
    void finishReasonsUseTheConventionsSpelling(String framework, String expected) {
        assertThat(GenAi.finishReason(framework)).isEqualTo(expected);
    }

    @Test
    void messagesHaveRolesAndTypedParts() {
        GenAiMessages messages = GenAiMessages.create();
        assertThat(messages.isEmpty()).isTrue();
        messages.message("assistant")
                .reasoning("think")
                .reasoning(null)
                .text("")
                .text("hi")
                .toolCall(null, "t", null)
                .toolCall("c1", "t", "{\"a\":1}")
                .finishReason(null)
                .finishReason("stop");
        messages.message("tool").toolCallResponse(null, "r").toolCallResponse("c1", null);

        assertThat(Json.parse(messages.toJson()))
                .isEqualTo(List.of(
                        Map.of(
                                "role", "assistant",
                                "parts",
                                        List.of(
                                                Map.of("type", "reasoning", "content", "think"),
                                                Map.of("type", "text", "content", "hi"),
                                                Map.of("type", "tool_call", "name", "t"),
                                                Map.of(
                                                        "type",
                                                        "tool_call",
                                                        "id",
                                                        "c1",
                                                        "name",
                                                        "t",
                                                        "arguments",
                                                        Map.of("a", 1L))),
                                "finish_reason", "stop"),
                        Map.of(
                                "role",
                                "tool",
                                "parts",
                                List.of(
                                        Map.of("type", "tool_call_response", "response", "r"),
                                        java.util.Collections.unmodifiableMap(
                                                new java.util.LinkedHashMap<String, Object>() {
                                                    {
                                                        put("type", "tool_call_response");
                                                        put("id", "c1");
                                                        put("response", null);
                                                    }
                                                })))));
        assertThat(GenAiMessages.systemInstructions(List.of("a", "b")))
                .isEqualTo("[{\"type\":\"text\",\"content\":\"a\"},{\"type\":\"text\",\"content\":\"b\"}]");
        assertThat(GenAiMessages.arguments(null)).isNull();
        assertThat(GenAiMessages.arguments("not json")).isEqualTo("not json");
    }
}
