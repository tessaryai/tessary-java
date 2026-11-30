// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import ai.tessary.Tessary;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.observability.api.event.AiServiceCancelledEvent;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.event.AiServiceEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * OpenTelemetry GenAI spans for LangChain4j.
 *
 * <pre>{@code
 * TessaryLangChain4j tessaryLc4j = TessaryLangChain4j.create(tessary);
 * ChatModel model = OpenAiChatModel.builder()
 *         .apiKey(key)
 *         .modelName("gpt-5")
 *         .listeners(List.of(tessaryLc4j.chatModelListener()))
 *         .build();
 * Assistant assistant = tessaryLc4j.instrument(AiServices.builder(Assistant.class))
 *         .chatModel(model)
 *         .tools(new OrderTools())
 *         .build();
 * }</pre>
 *
 * <p>The chat-model listener makes a {@code chat} span per model call; {@link #instrument(AiServices)} adds an
 * {@code execute_tool} span per tool call and gives every span of an invocation its {@code @MemoryId} as
 * {@code gen_ai.conversation.id}. Message content is recorded when {@link Tessary#recordsContent()} says so, which is
 * off unless turned on: it lands on spans every backend of the application receives.
 *
 * <p>The spans are not made current, so work done inside a tool does not nest under its {@code execute_tool} span.
 *
 * <p>In a Spring Boot application, build it from Spring's {@code OpenTelemetry} bean and expose the listener as a
 * {@code ChatModelListener} bean; the LangChain4j model auto-configuration picks it up:
 *
 * <pre>{@code
 * @Bean TessaryLangChain4j tessaryLangChain4j(OpenTelemetry openTelemetry, Tessary tessary) {
 *     return TessaryLangChain4j.create(openTelemetry, tessary);
 * }
 * @Bean ChatModelListener tessaryChatModelListener(TessaryLangChain4j tessaryLangChain4j) {
 *     return tessaryLangChain4j.chatModelListener();
 * }
 * }</pre>
 *
 * <p>Keep every tessary-* artifact on one version, through {@code tessary-bom}.
 */
public final class TessaryLangChain4j {

    static final String INSTRUMENTATION_SCOPE = "ai.tessary.langchain4j";

    private final Conversations conversations = new Conversations();
    private final TessaryChatModelListener chatModelListener;
    private final ToolTracing tools;
    private final List<AiServiceListener<?>> aiServiceListeners;

    private TessaryLangChain4j(OpenTelemetry openTelemetry, BooleanSupplier recordsContent) {
        Tracer tracer = openTelemetry.getTracer(INSTRUMENTATION_SCOPE);
        this.chatModelListener = new TessaryChatModelListener(tracer, recordsContent, conversations);
        this.tools = new ToolTracing(tracer, recordsContent);
        this.aiServiceListeners = List.of(
                listener(
                        AiServiceStartedEvent.class,
                        e -> conversations.started(
                                e.invocationContext().invocationId(),
                                e.invocationContext().chatMemoryId())),
                listener(AiServiceCompletedEvent.class, this::finished),
                listener(AiServiceErrorEvent.class, this::finished),
                listener(AiServiceCancelledEvent.class, this::finished));
    }

    /**
     * Spans through the SDK Tessary built, or else the registered global OpenTelemetry (as the OpenTelemetry Java agent
     * sets up); content as {@link Tessary#recordsContent()} decides.
     *
     * @throws IllegalStateException when Tessary built no SDK and no global one is registered, as in a Spring Boot
     *     application: there, use {@link #create(OpenTelemetry, Tessary)} with Spring's {@code OpenTelemetry} bean
     */
    public static TessaryLangChain4j create(Tessary tessary) {
        Objects.requireNonNull(tessary, "tessary");
        OpenTelemetry openTelemetry;
        try {
            openTelemetry = tessary.openTelemetry();
        } catch (IllegalStateException builtWithoutSdk) {
            if (!GlobalOpenTelemetry.isSet()) {
                // A no-op tracer would drop every span without a word.
                throw new IllegalStateException(
                        "This Tessary built no OpenTelemetry SDK and none is registered globally, so LangChain4j spans "
                                + "would go nowhere. Pass the application's OpenTelemetry: "
                                + "TessaryLangChain4j.create(openTelemetry, tessary) (in Spring Boot, the "
                                + "OpenTelemetry bean)");
            }
            openTelemetry = GlobalOpenTelemetry.get();
        }
        return new TessaryLangChain4j(openTelemetry, tessary::recordsContent);
    }

    /**
     * Spans through {@code openTelemetry}, the SDK Tessary's processor is part of (in Spring Boot, the
     * {@code OpenTelemetry} bean); content as {@link Tessary#recordsContent()} decides.
     */
    public static TessaryLangChain4j create(OpenTelemetry openTelemetry, Tessary tessary) {
        Objects.requireNonNull(tessary, "tessary");
        return create(openTelemetry, tessary::recordsContent);
    }

    /** Spans through {@code openTelemetry}; message content recorded when {@code recordsContent} returns true. */
    public static TessaryLangChain4j create(OpenTelemetry openTelemetry, BooleanSupplier recordsContent) {
        return new TessaryLangChain4j(
                Objects.requireNonNull(openTelemetry, "openTelemetry"),
                Objects.requireNonNull(recordsContent, "recordsContent"));
    }

    /** Register on each chat model: {@code .listeners(List.of(chatModelListener()))}. */
    public ChatModelListener chatModelListener() {
        return chatModelListener;
    }

    /**
     * Adds tool spans and conversation ids to an AI Service builder, and returns it.
     *
     * <p>LangChain4j keeps one before-tool and one after-tool hook per builder, so this sets both. If the application
     * has hooks of its own, pass them to {@link #instrument(AiServices, Consumer, Consumer)} instead: setting a hook
     * after this call replaces Tessary's, and every tool span is then left open.
     */
    public <T> AiServices<T> instrument(AiServices<T> services) {
        return services.registerListeners(aiServiceListeners)
                .beforeToolExecution(beforeToolExecution())
                .afterToolExecution(afterToolExecution());
    }

    /**
     * {@link #instrument(AiServices)} that also runs the application's own tool hooks. Both of yours run before
     * Tessary's: the before hook so that a veto opens no span, the after hook so that Tessary's span covers it.
     */
    public <T> AiServices<T> instrument(
            AiServices<T> services, Consumer<BeforeToolExecution> before, Consumer<ToolExecution> after) {
        return services.registerListeners(aiServiceListeners)
                .beforeToolExecution(beforeToolExecution(before))
                .afterToolExecution(afterToolExecution(after));
    }

    /** For builders configured by hand: the listeners {@link #instrument(AiServices)} registers. */
    public List<AiServiceListener<?>> aiServiceListeners() {
        return aiServiceListeners;
    }

    public Consumer<BeforeToolExecution> beforeToolExecution() {
        return tools::before;
    }

    public Consumer<ToolExecution> afterToolExecution() {
        return tools::after;
    }

    /**
     * {@code yours} followed by Tessary's before-tool hook. Yours runs first, so a hook that throws to veto the tool
     * leaves no Tessary span open: LangChain4j runs no after hook for a tool whose before hook threw.
     */
    public Consumer<BeforeToolExecution> beforeToolExecution(Consumer<BeforeToolExecution> yours) {
        Objects.requireNonNull(yours, "yours");
        return yours.andThen(beforeToolExecution());
    }

    /** {@code yours} followed by Tessary's after-tool hook, so Tessary's span ends after your hook ran. */
    public Consumer<ToolExecution> afterToolExecution(Consumer<ToolExecution> yours) {
        Objects.requireNonNull(yours, "yours");
        Consumer<ToolExecution> tessary = afterToolExecution();
        return execution -> {
            try {
                yours.accept(execution);
            } finally {
                tessary.accept(execution);
            }
        };
    }

    private void finished(AiServiceEvent event) {
        conversations.finished(event.invocationContext().invocationId());
    }

    Conversations conversations() {
        return conversations;
    }

    ToolTracing tools() {
        return tools;
    }

    private static <E extends AiServiceEvent> AiServiceListener<E> listener(Class<E> type, Consumer<E> onEvent) {
        return new AiServiceListener<>() {
            @Override
            public Class<E> getEventClass() {
                return type;
            }

            @Override
            public void onEvent(E event) {
                try {
                    onEvent.accept(event);
                } catch (RuntimeException ignored) {
                    // Telemetry never breaks the invocation it describes.
                }
            }
        };
    }
}
