// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import ai.tessary.internal.GenAi;
import ai.tessary.internal.GenAiMessages;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * One {@code chat {model}} span per chat-model call, in the OpenTelemetry GenAI conventions. The span is parented on the
 * context current when the request starts and travels in the listener's attributes, never in thread-local scope, so
 * streaming calls that finish on another thread end the right span.
 */
final class TessaryChatModelListener implements ChatModelListener {

    private static final Logger LOG = Logger.getLogger("ai.tessary");
    private static final Object SPAN_KEY = new Object();

    private final Tracer tracer;
    private final BooleanSupplier recordsContent;
    private final Conversations conversations;

    TessaryChatModelListener(Tracer tracer, BooleanSupplier recordsContent, Conversations conversations) {
        this.tracer = tracer;
        this.recordsContent = recordsContent;
        this.conversations = conversations;
    }

    @Override
    public void onRequest(ChatModelRequestContext context) {
        try {
            ChatRequest request = context.chatRequest();
            String model = request.modelName();
            SpanBuilder builder = tracer.spanBuilder(model == null ? "chat" : "chat " + model)
                    .setSpanKind(SpanKind.CLIENT)
                    .setParent(Context.current())
                    .setAttribute(GenAi.OPERATION_NAME, "chat");
            ModelProvider provider = context.modelProvider();
            if (provider != null && provider != ModelProvider.OTHER) {
                builder.setAttribute(GenAi.PROVIDER_NAME, GenAi.providerName(provider.name()));
            }
            if (model != null) {
                builder.setAttribute(GenAi.REQUEST_MODEL, model);
            }
            Span span = builder.startSpan();
            // Stored at once, so a failure below still leaves the span for onResponse or onError to end.
            context.attributes().put(SPAN_KEY, span);
            requestParameters(span, request);
            String conversation = conversations.get(context.invocationId());
            if (conversation != null) {
                span.setAttribute(GenAi.CONVERSATION_ID, conversation);
            }
            if (recordsContent.getAsBoolean()) {
                input(span, request.messages());
            }
        } catch (RuntimeException e) {
            LOG.fine(() -> "tessary could not start a LangChain4j chat span: " + e);
        }
    }

    @Override
    public void onResponse(ChatModelResponseContext context) {
        if (!(context.attributes().remove(SPAN_KEY) instanceof Span span)) {
            return;
        }
        try {
            ChatResponse response = context.chatResponse();
            if (response.id() != null) {
                span.setAttribute(GenAi.RESPONSE_ID, response.id());
            }
            if (response.modelName() != null) {
                span.setAttribute(GenAi.RESPONSE_MODEL, response.modelName());
            }
            String finish = response.finishReason() == null
                    ? null
                    : GenAi.finishReason(response.finishReason().name());
            if (finish != null) {
                span.setAttribute(GenAi.RESPONSE_FINISH_REASONS, List.of(finish));
            }
            TokenUsage usage = response.tokenUsage();
            if (usage != null) {
                if (usage.inputTokenCount() != null) {
                    span.setAttribute(
                            GenAi.USAGE_INPUT_TOKENS, usage.inputTokenCount().longValue());
                }
                if (usage.outputTokenCount() != null) {
                    span.setAttribute(
                            GenAi.USAGE_OUTPUT_TOKENS, usage.outputTokenCount().longValue());
                }
            }
            if (recordsContent.getAsBoolean()) {
                GenAiMessages output = GenAiMessages.create();
                GenAiMessages.Message message = output.message("assistant").finishReason(finish);
                Messages.assistant(message, response.aiMessage());
                span.setAttribute(GenAi.OUTPUT_MESSAGES, output.toJson());
            }
        } catch (RuntimeException e) {
            LOG.fine(() -> "tessary could not complete a LangChain4j chat span: " + e);
        } finally {
            span.end();
        }
    }

    @Override
    public void onError(ChatModelErrorContext context) {
        if (!(context.attributes().remove(SPAN_KEY) instanceof Span span)) {
            return;
        }
        Throwable error = context.error();
        span.setAttribute(GenAi.ERROR_TYPE, error.getClass().getName());
        span.setStatus(
                StatusCode.ERROR,
                error.getMessage() != null
                        ? error.getMessage()
                        : error.getClass().getSimpleName());
        span.recordException(error);
        span.end();
    }

    private static void requestParameters(Span span, ChatRequest request) {
        if (request.temperature() != null) {
            span.setAttribute(GenAi.REQUEST_TEMPERATURE, request.temperature());
        }
        if (request.topP() != null) {
            span.setAttribute(GenAi.REQUEST_TOP_P, request.topP());
        }
        if (request.topK() != null) {
            span.setAttribute(GenAi.REQUEST_TOP_K, request.topK().doubleValue());
        }
        if (request.maxOutputTokens() != null) {
            span.setAttribute(
                    GenAi.REQUEST_MAX_TOKENS, request.maxOutputTokens().longValue());
        }
        if (request.frequencyPenalty() != null) {
            span.setAttribute(GenAi.REQUEST_FREQUENCY_PENALTY, request.frequencyPenalty());
        }
        if (request.presencePenalty() != null) {
            span.setAttribute(GenAi.REQUEST_PRESENCE_PENALTY, request.presencePenalty());
        }
        List<String> stop = request.stopSequences();
        if (stop != null && !stop.isEmpty()) {
            span.setAttribute(GenAi.REQUEST_STOP_SEQUENCES, List.copyOf(stop));
        }
    }

    private static void input(Span span, @Nullable List<ChatMessage> messages) {
        if (messages == null) {
            return;
        }
        GenAiMessages input = GenAiMessages.create();
        List<String> system = new ArrayList<>();
        for (ChatMessage message : messages) {
            Messages.add(input, system, message);
        }
        if (!system.isEmpty()) {
            span.setAttribute(GenAi.SYSTEM_INSTRUCTIONS, GenAiMessages.systemInstructions(system));
        }
        if (!input.isEmpty()) {
            span.setAttribute(GenAi.INPUT_MESSAGES, input.toJson());
        }
    }
}
