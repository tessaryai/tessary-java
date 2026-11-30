// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import static org.assertj.core.api.Assertions.assertThat;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.ToolExecution;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The listener and tool hooks called directly, for the shapes an AI Service run never produces. */
class EdgeCasesTest {

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final TessaryLangChain4j tessary = TessaryLangChain4j.create(
            OpenTelemetrySdk.builder()
                    .setTracerProvider(SdkTracerProvider.builder()
                            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                            .build())
                    .build(),
            () -> true);

    private static ChatRequest request() {
        return ChatRequest.builder()
                .messages(UserMessage.from(
                        TextContent.from("look at this"), ImageContent.from("https://example.invalid/a.png")))
                .build();
    }

    @Test
    void aBareResponseFromAnUnknownProviderStillEndsItsSpan() {
        Map<Object, Object> attributes = new HashMap<>();
        tessary.chatModelListener()
                .onRequest(ChatModelRequestContext.builder()
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OTHER)
                        .attributes(attributes)
                        .build());
        tessary.chatModelListener()
                .onResponse(ChatModelResponseContext.builder()
                        .chatResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from("ok"))
                                .build())
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OTHER)
                        .attributes(attributes)
                        .build());

        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(span.getName()).isEqualTo("chat");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.provider.name")))
                .isNull();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.response.id")))
                .isNull();
        // Only the text part: an image has no text to record.
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.input.messages")))
                .isEqualTo("[{\"role\":\"user\",\"parts\":[{\"type\":\"text\",\"content\":\"look at this\"}]}]");
    }

    @Test
    void anErrorWithoutAMessageIsDescribedByItsType() {
        Map<Object, Object> attributes = new HashMap<>();
        tessary.chatModelListener()
                .onRequest(ChatModelRequestContext.builder()
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OPEN_AI)
                        .attributes(attributes)
                        .build());
        tessary.chatModelListener()
                .onError(ChatModelErrorContext.builder()
                        .error(new IllegalStateException())
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OPEN_AI)
                        .attributes(attributes)
                        .build());
        // Bug: the status said "null".
        assertThat(exporter.getFinishedSpanItems().get(0).getStatus().getDescription())
                .isEqualTo("IllegalStateException");
    }

    @Test
    void aResponseOrErrorWithoutAStartedSpanIsIgnored() {
        tessary.chatModelListener()
                .onResponse(ChatModelResponseContext.builder()
                        .chatResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from("ok"))
                                .build())
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OPEN_AI)
                        .attributes(new HashMap<>())
                        .build());
        tessary.chatModelListener()
                .onError(ChatModelErrorContext.builder()
                        .error(new IllegalStateException("x"))
                        .chatRequest(request())
                        .modelProvider(ModelProvider.OPEN_AI)
                        .attributes(new HashMap<>())
                        .build());
        assertThat(exporter.getFinishedSpanItems()).isEmpty();
    }

    @Test
    void toolSpansWhoseAfterHookNeverComesAreBoundedAndEndedAsAbandoned() {
        dev.langchain4j.invocation.InvocationContext invocation =
                dev.langchain4j.invocation.InvocationContext.builder().build();
        for (int i = 0; i <= ToolTracing.MAX_OPEN; i++) {
            tessary.beforeToolExecution()
                    .accept(dev.langchain4j.service.tool.BeforeToolExecution.builder()
                            .request(ToolExecutionRequest.builder()
                                    .name("t" + i)
                                    .arguments("{}")
                                    .build())
                            .invocationContext(invocation)
                            .build());
        }
        // Bug: a tool that throws an Error never reaches the after hook, and its span is held forever.
        assertThat(tessary.tools().openSpans()).isEqualTo(ToolTracing.MAX_OPEN);
        SpanData abandoned = exporter.getFinishedSpanItems().get(0);
        assertThat(abandoned.getName()).isEqualTo("execute_tool t0");
        assertThat(abandoned.getAttributes().get(AttributeKey.stringKey("error.type")))
                .isEqualTo("abandoned");
    }

    @Test
    void anApplicationHookThatVetoesATool() {
        java.util.function.Consumer<dev.langchain4j.service.tool.BeforeToolExecution> veto = before -> {
            throw new IllegalStateException("not allowed");
        };
        dev.langchain4j.service.tool.BeforeToolExecution before =
                dev.langchain4j.service.tool.BeforeToolExecution.builder()
                        .request(ToolExecutionRequest.builder()
                                .name("refund")
                                .arguments("{}")
                                .build())
                        .invocationContext(dev.langchain4j.invocation.InvocationContext.builder()
                                .build())
                        .build();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> tessary.beforeToolExecution(veto).accept(before))
                .isInstanceOf(IllegalStateException.class);
        // Bug: Tessary's hook ran first and opened a span that no after hook would ever end.
        assertThat(tessary.tools().openSpans()).isZero();
    }

    @Test
    void anAfterHookAloneRebuildsTheToolSpanFromItsTiming() {
        LocalDateTime start = LocalDateTime.now().minusSeconds(2);
        tessary.afterToolExecution()
                .accept(ToolExecution.builder()
                        .request(ToolExecutionRequest.builder()
                                .name("refund")
                                .arguments("{}")
                                .build())
                        .result(dev.langchain4j.service.tool.ToolExecutionResult.builder()
                                .resultText("done")
                                .build())
                        .startTime(start)
                        .finishTime(start.plusSeconds(2))
                        .invocationContext(dev.langchain4j.invocation.InvocationContext.builder()
                                .chatMemoryId("conv-9")
                                .build())
                        .build());

        SpanData span = exporter.getFinishedSpanItems().get(0);
        assertThat(span.getName()).isEqualTo("execute_tool refund");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.tool.call.id")))
                .isNull();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.tool.call.result")))
                .isEqualTo("done");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.conversation.id")))
                .isEqualTo("conv-9");
        assertThat((span.getEndEpochNanos() - span.getStartEpochNanos()) / 1_000_000_000)
                .isGreaterThanOrEqualTo(1);
        assertThat(tessary.aiServiceListeners())
                .extracting(l -> l.getEventClass().getSimpleName())
                .containsExactly(
                        "AiServiceStartedEvent",
                        "AiServiceCompletedEvent",
                        "AiServiceErrorEvent",
                        "AiServiceCancelledEvent");
        assertThat(List.of(tessary.beforeToolExecution(), tessary.afterToolExecution()))
                .doesNotContainNull();
    }
}
