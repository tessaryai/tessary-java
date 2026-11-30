// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.tessary.Tessary;
import ai.tessary.internal.Json;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class TessaryLangChain4jTest {

    interface Assistant {
        @SystemMessage("You handle refunds.")
        String chat(@MemoryId String conversation, @UserMessage String message);
    }

    interface Anonymous {
        String chat(String message);
    }

    static class OrderTools {
        @Tool("Finds an order")
        String lookupOrder(@P("the order id") String order) {
            if (order.equals("BAD")) {
                throw new IllegalStateException("no such order");
            }
            return "shipped";
        }
    }

    /** Answers from a script, the way a provider model does, so LangChain4j calls its listeners for real. */
    static final class ScriptedModel implements ChatModel {
        final Deque<ChatResponse> script = new ArrayDeque<>();
        final List<ChatModelListener> listeners;
        RuntimeException failure;

        ScriptedModel(ChatModelListener listener) {
            this.listeners = List.of(listener);
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (failure != null) {
                throw failure;
            }
            return script.removeFirst();
        }

        @Override
        public List<ChatModelListener> listeners() {
            return listeners;
        }

        @Override
        public ModelProvider provider() {
            return ModelProvider.OPEN_AI;
        }
    }

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                    .build())
            .build();
    private final AtomicBoolean content = new AtomicBoolean(true);
    private final TessaryLangChain4j tessary = TessaryLangChain4j.create(sdk, content::get);

    private static ChatResponse toolCall(String order) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                        .id("call_1")
                        .name("lookupOrder")
                        .arguments("{\"order\":\"" + order + "\"}")
                        .build()))
                .id("resp_1")
                .modelName("gpt-test-2026")
                .finishReason(FinishReason.TOOL_EXECUTION)
                .tokenUsage(new TokenUsage(12, 3))
                .build();
    }

    private static ChatResponse answer(String text) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(text))
                .id("resp_2")
                .modelName("gpt-test-2026")
                .finishReason(FinishReason.STOP)
                .tokenUsage(new TokenUsage(20, 5))
                .build();
    }

    private static String attribute(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private List<SpanData> named(String prefix) {
        return exporter.getFinishedSpanItems().stream()
                .filter(s -> s.getName().startsWith(prefix))
                .toList();
    }

    private Assistant assistant(ScriptedModel model) {
        return tessary.instrument(AiServices.builder(Assistant.class))
                .chatModel(model)
                .chatMemoryProvider(id -> MessageWindowChatMemory.withMaxMessages(20))
                .tools(new OrderTools())
                .build();
    }

    @Test
    void anAiServiceRunMakesChatAndToolSpansInTheConventionsWithItsConversation() {
        ScriptedModel model = new ScriptedModel(tessary.chatModelListener());
        model.script.add(toolCall("A-17"));
        model.script.add(answer("It shipped."));

        assertThat(assistant(model).chat("conv-7", "Where is A-17?")).isEqualTo("It shipped.");

        List<SpanData> chats = named("chat");
        assertThat(chats).hasSize(2);
        SpanData first = chats.get(0);
        assertThat(attribute(first, "gen_ai.operation.name")).isEqualTo("chat");
        assertThat(attribute(first, "gen_ai.provider.name")).isEqualTo("openai");
        assertThat(attribute(first, "gen_ai.response.id")).isEqualTo("resp_1");
        assertThat(attribute(first, "gen_ai.response.model")).isEqualTo("gpt-test-2026");
        assertThat(first.getAttributes().get(AttributeKey.stringArrayKey("gen_ai.response.finish_reasons")))
                .containsExactly("tool_call");
        assertThat(first.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens")))
                .isEqualTo(12L);
        assertThat(first.getAttributes().get(AttributeKey.longKey("gen_ai.usage.output_tokens")))
                .isEqualTo(3L);
        // Bug: model calls cannot be grouped by conversation because the listener never sees the memory id.
        assertThat(attribute(first, "gen_ai.conversation.id")).isEqualTo("conv-7");
        assertThat(Json.parse(attribute(first, "gen_ai.system_instructions")))
                .isEqualTo(List.of(Map.of("type", "text", "content", "You handle refunds.")));
        assertThat(Json.parse(attribute(first, "gen_ai.input.messages")))
                .isEqualTo(List.of(
                        Map.of("role", "user", "parts", List.of(Map.of("type", "text", "content", "Where is A-17?")))));
        assertThat(Json.parse(attribute(first, "gen_ai.output.messages")))
                .isEqualTo(List.of(Map.of(
                        "role", "assistant",
                        "parts",
                                List.of(Map.of(
                                        "type",
                                        "tool_call",
                                        "id",
                                        "call_1",
                                        "name",
                                        "lookupOrder",
                                        "arguments",
                                        Map.of("order", "A-17"))),
                        "finish_reason", "tool_call")));

        // The second call carries the tool round trip as input.
        assertThat(attribute(chats.get(1), "gen_ai.input.messages"))
                .contains("\"role\":\"tool\"")
                .contains("\"type\":\"tool_call_response\"")
                .contains("shipped");

        SpanData tool = named("execute_tool").get(0);
        assertThat(tool.getName()).isEqualTo("execute_tool lookupOrder");
        assertThat(attribute(tool, "gen_ai.tool.call.id")).isEqualTo("call_1");
        assertThat(attribute(tool, "gen_ai.tool.call.arguments")).isEqualTo("{\"order\":\"A-17\"}");
        assertThat(attribute(tool, "gen_ai.tool.call.result")).isEqualTo("shipped");
        assertThat(attribute(tool, "gen_ai.conversation.id")).isEqualTo("conv-7");
        assertThat(tool.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);

        // Bug: finished invocations pile up in memory for the life of the process.
        assertThat(tessary.conversations().size()).isZero();
        assertThat(tessary.tools().openSpans()).isZero();
    }

    @Test
    void theApplicationsOwnToolHooksStillRunAndToolSpansStillEnd() {
        ScriptedModel model = new ScriptedModel(tessary.chatModelListener());
        model.script.add(toolCall("A-17"));
        model.script.add(answer("It shipped."));
        List<String> calls = new java.util.ArrayList<>();
        Assistant assistant = tessary.instrument(
                        AiServices.builder(Assistant.class),
                        before -> calls.add("before " + before.request().name()),
                        after -> calls.add("after " + after.request().name()))
                .chatModel(model)
                .chatMemoryProvider(id -> MessageWindowChatMemory.withMaxMessages(20))
                .tools(new OrderTools())
                .build();

        assistant.chat("conv-1", "Where is A-17?");

        // Bug: instrument() replaced the application's hooks, or the application's replaced Tessary's.
        assertThat(calls).containsExactly("before lookupOrder", "after lookupOrder");
        assertThat(named("execute_tool")).hasSize(1);
        assertThat(tessary.tools().openSpans()).isZero();
    }

    @Test
    void aFailedToolIsAnErrorSpanAndCaptureOffRecordsNoContent() {
        content.set(false);
        ScriptedModel model = new ScriptedModel(tessary.chatModelListener());
        model.script.add(toolCall("BAD"));
        model.script.add(answer("Sorry."));

        assistant(model).chat("conv-8", "Where is BAD?");

        SpanData tool = named("execute_tool").get(0);
        assertThat(tool.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(attribute(tool, "error.type")).isEqualTo("tool_error");
        assertThat(attribute(tool, "gen_ai.tool.call.arguments")).isNull();
        assertThat(attribute(tool, "gen_ai.tool.call.result")).isNull();
        assertThat(named("chat")).allSatisfy(s -> {
            assertThat(attribute(s, "gen_ai.input.messages")).isNull();
            assertThat(attribute(s, "gen_ai.output.messages")).isNull();
            assertThat(attribute(s, "gen_ai.system_instructions")).isNull();
        });
    }

    @Test
    void withoutAMemoryIdThereIsNoConversation() {
        ScriptedModel model = new ScriptedModel(tessary.chatModelListener());
        model.script.add(answer("Hi."));
        tessary.instrument(AiServices.builder(Anonymous.class))
                .chatModel(model)
                .build()
                .chat("hello");
        assertThat(attribute(named("chat").get(0), "gen_ai.conversation.id")).isNull();
    }

    @Test
    void aModelErrorEndsTheSpanAsAnError() {
        ScriptedModel model = new ScriptedModel(tessary.chatModelListener());
        model.failure = new IllegalArgumentException("rate limited");
        assertThatThrownBy(() -> model.chat("hi")).isInstanceOf(IllegalArgumentException.class);

        SpanData chat = named("chat").get(0);
        assertThat(chat.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(attribute(chat, "error.type")).isEqualTo("java.lang.IllegalArgumentException");
        assertThat(chat.getEvents()).extracting(e -> e.getName()).containsExactly("exception");
    }

    @Test
    void aStreamingCallThatFinishesOnAnotherThreadEndsTheRightSpanUnderTheCallersParent() throws Exception {
        StreamingChatModel streaming = new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                CompletableFuture.runAsync(() -> handler.onCompleteResponse(answer("Streamed.")));
            }

            @Override
            public List<ChatModelListener> listeners() {
                return List.of(tessary.chatModelListener());
            }
        };
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        Span parent = sdk.getTracer("test").spanBuilder("request").startSpan();
        try (Scope ignored = parent.makeCurrent()) {
            streaming.chat(
                    ChatRequest.builder()
                            .messages(dev.langchain4j.data.message.UserMessage.from("hi"))
                            .modelName("gpt-stream")
                            .temperature(0.2)
                            .topP(0.9)
                            .topK(40)
                            .maxOutputTokens(100)
                            .frequencyPenalty(0.1)
                            .presencePenalty(0.3)
                            .stopSequences(List.of("END"))
                            .build(),
                    new StreamingChatResponseHandler() {
                        @Override
                        public void onPartialResponse(String partial) {}

                        @Override
                        public void onCompleteResponse(ChatResponse response) {
                            done.complete(response);
                        }

                        @Override
                        public void onError(Throwable error) {
                            done.completeExceptionally(error);
                        }
                    });
        } finally {
            parent.end();
        }
        done.get(5, TimeUnit.SECONDS);
        SpanData chat = named("chat").get(0);
        assertThat(chat.getName()).isEqualTo("chat gpt-stream");
        assertThat(chat.getParentSpanId()).isEqualTo(parent.getSpanContext().getSpanId());
        assertThat(chat.getAttributes().get(AttributeKey.doubleKey("gen_ai.request.temperature")))
                .isEqualTo(0.2);
        assertThat(chat.getAttributes().get(AttributeKey.doubleKey("gen_ai.request.top_k")))
                .isEqualTo(40.0);
        assertThat(chat.getAttributes().get(AttributeKey.longKey("gen_ai.request.max_tokens")))
                .isEqualTo(100L);
        assertThat(chat.getAttributes().get(AttributeKey.stringArrayKey("gen_ai.request.stop_sequences")))
                .containsExactly("END");
        assertThat(attribute(chat, "gen_ai.output.messages")).contains("Streamed.");
    }

    @Test
    void createFromTessaryUsesItsSdkOrTheRegisteredGlobalOneAndRefusesANoOp() {
        try (Tessary built = Tessary.builder()
                .endpoint("http://127.0.0.1:9")
                .token("tsy_w_test")
                .buildWithSdk()) {
            assertThat(TessaryLangChain4j.create(built).chatModelListener()).isNotNull();
        }
        io.opentelemetry.api.GlobalOpenTelemetry.resetForTest();
        try (Tessary processorOnly = Tessary.builder()
                .endpoint("http://127.0.0.1:9")
                .token("tsy_w_test")
                .build()) {
            // Bug: under Spring Boot no global is registered, and every LangChain4j span vanished into a no-op.
            assertThatThrownBy(() -> TessaryLangChain4j.create(processorOnly))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("create(openTelemetry, tessary)");
            assertThat(TessaryLangChain4j.create(sdk, processorOnly).aiServiceListeners())
                    .hasSize(4);
            io.opentelemetry.api.GlobalOpenTelemetry.set(sdk);
            assertThat(TessaryLangChain4j.create(processorOnly).chatModelListener())
                    .isNotNull();
        } finally {
            io.opentelemetry.api.GlobalOpenTelemetry.resetForTest();
        }
    }

    @Test
    void conversationsAreBoundedAndIgnoreTheDefaultMemory() {
        Conversations conversations = new Conversations();
        conversations.started(java.util.UUID.randomUUID(), "default");
        conversations.started(java.util.UUID.randomUUID(), " ");
        conversations.started(null, "x");
        conversations.started(java.util.UUID.randomUUID(), null);
        assertThat(conversations.size()).isZero();
        for (int i = 0; i < 10_005; i++) {
            conversations.started(java.util.UUID.randomUUID(), "c" + i);
        }
        assertThat(conversations.size()).isEqualTo(10_000);
        conversations.finished(null);
        assertThat(conversations.get(null)).isNull();
    }
}
