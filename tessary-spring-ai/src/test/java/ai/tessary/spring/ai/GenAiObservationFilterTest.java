// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import static org.assertj.core.api.Assertions.assertThat;

import ai.tessary.internal.Json;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.observation.DefaultToolCallingObservationConvention;
import org.springframework.ai.tool.observation.ToolCallingObservationContext;
import org.springframework.ai.tool.observation.ToolCallingObservationDocumentation;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * A Spring Boot app with Spring AI's ChatClient over a model that observes its calls the way Spring AI's provider models
 * do, so the spans carry exactly what Spring AI and the filter put on them.
 */
class GenAiObservationFilterTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class App {
        @Bean
        InMemorySpanExporter spans() {
            return InMemorySpanExporter.create();
        }
    }

    /** Observes like OpenAiChatModel: a chat-model observation around the call, a tool observation inside it. */
    record ObservedModel(ObservationRegistry registry) implements ChatModel {
        @Override
        public ChatResponse call(Prompt prompt) {
            ChatModelObservationContext context = ChatModelObservationContext.builder()
                    .prompt(prompt)
                    .provider("openai")
                    .build();
            return ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
                    .observation(null, new DefaultChatModelObservationConvention(), () -> context, registry)
                    .observe(() -> {
                        ToolCallingObservationContext tool = ToolCallingObservationContext.builder()
                                .toolDefinition(new DefaultToolDefinition("lookup_order", "Finds an order", "{}"))
                                .toolCallId("call_1")
                                .toolCallArguments("{\"order\":\"A-17\"}")
                                .toolCallResult("{\"status\":\"shipped\"}")
                                .build();
                        ToolCallingObservationDocumentation.TOOL_CALL
                                .observation(null, new DefaultToolCallingObservationConvention(), () -> tool, registry)
                                .observe(() -> {});
                        AssistantMessage reply = AssistantMessage.builder()
                                .content("It shipped yesterday.")
                                .toolCalls(List.of(new AssistantMessage.ToolCall(
                                        "call_1", "function", "lookup_order", "{\"order\":\"A-17\"}")))
                                .build();
                        ChatResponse response = new ChatResponse(List.of(new Generation(
                                reply,
                                ChatGenerationMetadata.builder()
                                        .finishReason("STOP")
                                        .build())));
                        context.setResponse(response);
                        return response;
                    });
        }
    }

    private ConfigurableApplicationContext context;

    @AfterEach
    void close() {
        if (context != null) {
            context.close();
        }
        System.clearProperty("otel.instrumentation.genai.capture-message-content");
    }

    private Map<String, SpanData> run(String... properties) {
        context = new SpringApplicationBuilder(App.class)
                .web(WebApplicationType.NONE)
                .properties("tessary.endpoint=http://127.0.0.1:9", "tessary.token=tsy_w_test")
                .properties("management.otlp.metrics.export.enabled=false", "spring.main.banner-mode=off")
                .properties("management.tracing.sampling.probability=1.0")
                .properties(properties)
                .run();
        ObservationRegistry registry = context.getBean(ObservationRegistry.class);
        ChatClient.create(new ObservedModel(registry), registry)
                .prompt()
                .system("You handle refunds.")
                .user("Where is order A-17?")
                .advisors(a -> a.param(GenAiObservationFilter.CONVERSATION_ID_KEY, "conv-42"))
                .call()
                .content();
        context.getBean(SdkTracerProvider.class).forceFlush().join(5, TimeUnit.SECONDS);
        return context.getBean(InMemorySpanExporter.class).getFinishedSpanItems().stream()
                .collect(Collectors.toMap(SpanData::getName, Function.identity(), (a, b) -> a));
    }

    private static String attribute(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    @Test
    void chatModelSpansCarryTheConventionsContentProviderAndConversation() {
        Map<String, SpanData> spans = run("tessary.capture-content=true");
        SpanData chat = spans.values().stream()
                .filter(s -> "chat".equals(attribute(s, "gen_ai.operation.name")))
                .findFirst()
                .orElseThrow();

        assertThat(attribute(chat, "gen_ai.provider.name")).isEqualTo("openai");
        // Bug: the conversation id stays on the ChatClient span, so a model call cannot be grouped by conversation.
        assertThat(attribute(chat, "gen_ai.conversation.id")).isEqualTo("conv-42");
        assertThat(Json.parse(attribute(chat, "gen_ai.system_instructions")))
                .isEqualTo(List.of(Map.of("type", "text", "content", "You handle refunds.")));
        assertThat(Json.parse(attribute(chat, "gen_ai.input.messages")))
                .isEqualTo(List.of(Map.of(
                        "role", "user", "parts", List.of(Map.of("type", "text", "content", "Where is order A-17?")))));
        assertThat(Json.parse(attribute(chat, "gen_ai.output.messages")))
                .isEqualTo(List.of(Map.of(
                        "role", "assistant",
                        "parts",
                                List.of(
                                        Map.of("type", "text", "content", "It shipped yesterday."),
                                        Map.of(
                                                "type", "tool_call",
                                                "id", "call_1",
                                                "name", "lookup_order",
                                                "arguments", Map.of("order", "A-17"))),
                        "finish_reason", "stop")));

        SpanData tool = spans.get("execute_tool lookup_order");
        assertThat(attribute(tool, "gen_ai.tool.name")).isEqualTo("lookup_order");
        assertThat(attribute(tool, "gen_ai.tool.call.id")).isEqualTo("call_1");
        assertThat(attribute(tool, "gen_ai.tool.type")).isEqualTo("function");
        assertThat(attribute(tool, "gen_ai.tool.description")).isEqualTo("Finds an order");
        assertThat(attribute(tool, "gen_ai.tool.call.arguments")).isEqualTo("{\"order\":\"A-17\"}");
        assertThat(attribute(tool, "gen_ai.tool.call.result")).isEqualTo("{\"status\":\"shipped\"}");
        assertThat(attribute(tool, "gen_ai.conversation.id")).isEqualTo("conv-42");

        SpanData chatClient = spans.values().stream()
                .filter(s -> "chat_client".equals(attribute(s, "spring.ai.kind")))
                .findFirst()
                .orElseThrow();
        assertThat(attribute(chatClient, "gen_ai.conversation.id")).isEqualTo("conv-42");
    }

    @Test
    void withCaptureUnsetNoContentIsAdded() {
        // Bug: adding the module puts every prompt on spans that all of the application's backends receive.
        Map<String, SpanData> spans = run();
        assertThat(spans.values())
                .allSatisfy(
                        s -> assertThat(attribute(s, "gen_ai.input.messages")).isNull());
        assertThat(attribute(spans.get("execute_tool lookup_order"), "gen_ai.tool.name"))
                .isEqualTo("lookup_order");
    }

    @Test
    void withCaptureOffNoContentIsAddedButTheRestIs() {
        Map<String, SpanData> spans = run("tessary.capture-content=false");
        assertThat(spans.values()).allSatisfy(s -> {
            assertThat(attribute(s, "gen_ai.input.messages")).isNull();
            assertThat(attribute(s, "gen_ai.output.messages")).isNull();
            assertThat(attribute(s, "gen_ai.tool.call.arguments")).isNull();
        });
        assertThat(attribute(spans.get("execute_tool lookup_order"), "gen_ai.tool.name"))
                .isEqualTo("lookup_order");
    }

    @Test
    void theFilterCanBeTurnedOffAndNeverBreaksTheCall() {
        Map<String, SpanData> spans = run("tessary.spring-ai.enabled=false");
        assertThat(spans.values())
                .allSatisfy(
                        s -> assertThat(attribute(s, "gen_ai.provider.name")).isNull());

        // A context the filter cannot read is passed through untouched.
        Observation.Context broken = ChatModelObservationContext.builder()
                .prompt(new Prompt("x"))
                .provider("openai")
                .build();
        GenAiObservationFilter throwing = new GenAiObservationFilter(() -> {
            throw new IllegalStateException("broken switch");
        });
        assertThat(throwing.map(broken)).isSameAs(broken);
        Observation.Context plain = new Observation.Context();
        assertThat(new GenAiObservationFilter(() -> true).map(plain)).isSameAs(plain);
    }
}
