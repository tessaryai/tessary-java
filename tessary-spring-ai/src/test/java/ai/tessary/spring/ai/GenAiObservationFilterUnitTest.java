// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import static org.assertj.core.api.Assertions.assertThat;

import ai.tessary.internal.Json;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationContext;
import org.springframework.ai.tool.observation.ToolCallingObservationContext;

class GenAiObservationFilterUnitTest {

    private final GenAiObservationFilter filter = new GenAiObservationFilter(() -> true);

    private static String value(Observation.Context context, String key) {
        KeyValue high = context.getHighCardinalityKeyValue(key);
        if (high != null) {
            return high.getValue();
        }
        KeyValue low = context.getLowCardinalityKeyValue(key);
        return low == null ? null : low.getValue();
    }

    @Test
    void aMultiTurnPromptKeepsEveryRoleInTheConventionsShape() {
        Prompt prompt = new Prompt(List.of(
                new SystemMessage("Be brief."),
                new UserMessage("Where is A-17?"),
                AssistantMessage.builder()
                        .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "lookup", "not json")))
                        .build(),
                ToolResponseMessage.builder()
                        .responses(List.of(new ToolResponseMessage.ToolResponse("c1", "lookup", "shipped")))
                        .build()));
        ChatModelObservationContext context = ChatModelObservationContext.builder()
                .prompt(prompt)
                .provider("anthropic")
                .build();
        context.setResponse(new ChatResponse(List.of(new Generation(new AssistantMessage("Shipped.")))));

        filter.map(context);

        assertThat(value(context, "gen_ai.provider.name")).isEqualTo("anthropic");
        assertThat(Json.parse(value(context, "gen_ai.input.messages")))
                .isEqualTo(List.of(
                        Map.of("role", "user", "parts", List.of(Map.of("type", "text", "content", "Where is A-17?"))),
                        Map.of(
                                "role",
                                "assistant",
                                "parts",
                                List.of(Map.of(
                                        "type", "tool_call", "id", "c1", "name", "lookup", "arguments", "not json"))),
                        Map.of(
                                "role",
                                "tool",
                                "parts",
                                List.of(Map.of("type", "tool_call_response", "id", "c1", "response", "shipped")))));
        // No finish reason in the metadata: the output message carries none.
        assertThat(Json.parse(value(context, "gen_ai.output.messages")))
                .isEqualTo(List.of(
                        Map.of("role", "assistant", "parts", List.of(Map.of("type", "text", "content", "Shipped.")))));
    }

    @Test
    void aCallWithoutAResponseOrSystemMessageAddsOnlyTheInput() {
        ChatModelObservationContext context = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi"))
                .provider("open_ai")
                .build();
        filter.map(context);
        assertThat(value(context, "gen_ai.provider.name")).isEqualTo("openai");
        assertThat(value(context, "gen_ai.system_instructions")).isNull();
        assertThat(value(context, "gen_ai.output.messages")).isNull();
        assertThat(value(context, "gen_ai.input.messages")).contains("hi");
    }

    @Test
    void aProducersOwnValueIsNeverOverwritten() {
        ChatModelObservationContext context = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi"))
                .provider("openai")
                .build();
        context.addLowCardinalityKeyValue(KeyValue.of("gen_ai.provider.name", "custom"));
        filter.map(context);
        assertThat(value(context, "gen_ai.provider.name")).isEqualTo("custom");
    }

    @Test
    void embeddingsGetTheProviderName() {
        EmbeddingModelObservationContext context = EmbeddingModelObservationContext.builder()
                .embeddingRequest(new EmbeddingRequest(List.of("text"), null))
                .provider("mistral_ai")
                .build();
        filter.map(context);
        assertThat(value(context, "gen_ai.provider.name")).isEqualTo("mistral_ai");
    }

    @Test
    void aToolCallWithoutResultsOrIdAddsWhatItHas() {
        ToolCallingObservationContext context = ToolCallingObservationContext.builder()
                .toolDefinition(new org.springframework.ai.tool.definition.DefaultToolDefinition("t", "Does t", "{}"))
                .toolCallArguments("{}")
                .build();
        filter.map(context);
        assertThat(value(context, "gen_ai.tool.name")).isEqualTo("t");
        assertThat(value(context, "gen_ai.tool.description")).isEqualTo("Does t");
        assertThat(value(context, "gen_ai.tool.call.result")).isNull();
        assertThat(value(context, "gen_ai.conversation.id")).isNull();
    }
}
