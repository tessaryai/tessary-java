// SPDX-License-Identifier: Apache-2.0
package ai.tessary.langchain4j;

import ai.tessary.internal.GenAi;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * One {@code execute_tool {name}} span per tool an AI Service runs, from LangChain4j's before- and after-execution
 * hooks, which fire on the thread that runs the tool, also when tools run concurrently.
 */
final class ToolTracing {

    private final Tracer tracer;
    private final BooleanSupplier recordsContent;
    /** Open tool spans kept at most; an older one is ended as abandoned, so a missed after hook cannot grow memory. */
    static final int MAX_OPEN = 10_000;

    // The hooks receive the same request object; identity keeps two identical calls apart. Insertion order lets the
    // oldest span go first when LangChain4j never calls the after hook (a tool Error, a rethrowing handler, a cancel).
    private final Map<IdentityKey, Span> open = new LinkedHashMap<>();

    private record IdentityKey(ToolExecutionRequest request) {
        @Override
        public boolean equals(@Nullable Object o) {
            return o instanceof IdentityKey other && other.request == request;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(request);
        }
    }

    ToolTracing(Tracer tracer, BooleanSupplier recordsContent) {
        this.tracer = tracer;
        this.recordsContent = recordsContent;
    }

    void before(BeforeToolExecution before) {
        Span span = start(before.request(), before.invocationContext(), null);
        Span evicted = null;
        synchronized (open) {
            open.put(new IdentityKey(before.request()), span);
            if (open.size() > MAX_OPEN) {
                var eldest = open.entrySet().iterator();
                evicted = eldest.next().getValue();
                eldest.remove();
            }
        }
        if (evicted != null) {
            evicted.setAttribute(GenAi.ERROR_TYPE, "abandoned");
            evicted.setStatus(StatusCode.ERROR, "the tool call never reported completion");
            evicted.end();
        }
    }

    void after(ToolExecution execution) {
        Span span;
        synchronized (open) {
            span = open.remove(new IdentityKey(execution.request()));
        }
        if (span == null) {
            // Only the after hook was registered: rebuild the span from the execution's own timing.
            Duration duration = execution.duration() == null ? Duration.ZERO : execution.duration();
            span = start(
                    execution.request(),
                    execution.invocationContext(),
                    Instant.now().minus(duration));
        }
        if (recordsContent.getAsBoolean() && execution.result() != null) {
            span.setAttribute(GenAi.TOOL_CALL_RESULT, execution.result());
        }
        if (execution.hasFailed()) {
            span.setAttribute(GenAi.ERROR_TYPE, "tool_error");
            span.setStatus(StatusCode.ERROR);
        }
        span.end();
    }

    int openSpans() {
        synchronized (open) {
            return open.size();
        }
    }

    private Span start(ToolExecutionRequest request, InvocationContext invocation, @Nullable Instant at) {
        String name = request.name();
        SpanBuilder builder = tracer.spanBuilder("execute_tool " + name)
                .setSpanKind(SpanKind.INTERNAL)
                .setParent(Context.current())
                .setAttribute(GenAi.OPERATION_NAME, "execute_tool")
                .setAttribute(GenAi.TOOL_NAME, name)
                .setAttribute(GenAi.TOOL_TYPE, "function");
        if (at != null) {
            builder.setStartTimestamp(at);
        }
        if (request.id() != null) {
            builder.setAttribute(GenAi.TOOL_CALL_ID, request.id());
        }
        String conversation = Conversations.conversationId(invocation.chatMemoryId());
        if (conversation != null) {
            builder.setAttribute(GenAi.CONVERSATION_ID, conversation);
        }
        if (recordsContent.getAsBoolean() && request.arguments() != null) {
            builder.setAttribute(GenAi.TOOL_CALL_ARGUMENTS, request.arguments());
        }
        return builder.startSpan();
    }
}
