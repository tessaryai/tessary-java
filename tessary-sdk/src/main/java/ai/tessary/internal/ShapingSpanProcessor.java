// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import ai.tessary.SpanFilter;
import ai.tessary.TessaryAttributes;
import ai.tessary.TessaryContext;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sits in front of Tessary's export processor and shapes each span as it ends: adds the {@link TessaryContext} that was
 * current when it started, then applies the content policy. The changes land on Tessary's copy only. A span started in
 * an excluded scope, or one the span filter refuses, never reaches Tessary's export processor. Not part of the public API.
 *
 * <p>A span whose parent context carries no {@link TessaryContext} takes the one its parent span started with, while
 * that parent is still open. Making a span current with {@code span.makeCurrent()} builds the new context from
 * {@code Context.current()}, not from the context the span was started under, so a scope handed to
 * {@code setParent(...)} alone is otherwise lost to every child: their LLM calls go out with no call site, and an
 * excluded trace leaks into Tessary's copy.
 */
public final class ShapingSpanProcessor implements SpanProcessor {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger("ai.tessary");

    private final SpanProcessor delegate;
    private final DeliveryCounter counter;
    private final ContentPolicy policy;
    private final @org.jspecify.annotations.Nullable SpanFilter filter;
    // Weak keys: a span that never ends is not kept alive by its scope.
    private final Map<ReadableSpan, TessaryContext> scopes = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<ReadableSpan> excluded =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final AtomicBoolean active = new AtomicBoolean(true);

    // What fromContext returns when a context holds no TessaryContext; compared by identity, since a scope a caller
    // built can be empty and still be meant, as excluded(false) is inside an excluded block.
    private static final TessaryContext NO_SCOPE = TessaryContext.fromContext(Context.root());

    public ShapingSpanProcessor(SpanProcessor delegate, DeliveryCounter counter, ContentPolicy policy) {
        this(delegate, counter, policy, null);
    }

    public ShapingSpanProcessor(
            SpanProcessor delegate,
            DeliveryCounter counter,
            ContentPolicy policy,
            @org.jspecify.annotations.Nullable SpanFilter filter) {
        this.delegate = delegate;
        this.counter = counter;
        this.policy = policy;
        this.filter = filter;
    }

    @Override
    public void onStart(Context parentContext, ReadWriteSpan span) {
        if (!active.get()) {
            return;
        }
        TessaryContext scope = TessaryContext.fromContext(parentContext);
        if (scope == NO_SCOPE && Span.fromContext(parentContext) instanceof ReadableSpan parent) {
            if (excluded.contains(parent)) {
                excluded.add(span);
                return;
            }
            TessaryContext inherited = scopes.get(parent);
            if (inherited != null) {
                scope = inherited;
            }
        }
        if (scope.isExcluded()) {
            excluded.add(span);
            return;
        }
        if (!scope.isEmpty()) {
            scopes.put(span, scope);
        }
        delegate.onStart(parentContext, span);
    }

    @Override
    public boolean isStartRequired() {
        return true;
    }

    @Override
    public void onEnd(ReadableSpan span) {
        if (!active.get()) {
            return;
        }
        if (excluded.remove(span)) {
            return;
        }
        TessaryContext scope = scopes.remove(span);
        if (filter != null) {
            try {
                if (!filter.shouldExport(span)) {
                    return;
                }
            } catch (Throwable e) {
                LOG.log(
                        java.util.logging.Level.WARNING,
                        e,
                        () -> "tessary span filter failed; the span was kept out of Tessary's copy");
                return;
            }
        }
        ReadableSpan shaped;
        try {
            shaped = shape(span, scope, policy);
        } catch (Throwable e) {
            // Fail closed: Tessary's copy is dropped, never sent unshaped, and the application's span.end() never
            // sees the failure.
            LOG.log(
                    java.util.logging.Level.WARNING,
                    e,
                    () -> "tessary could not shape a span; Tessary's copy was dropped");
            return;
        }
        delegate.onEnd(shaped);
        // Counted after the hand-off, so a flush's snapshot never includes a span the queue was not offered yet.
        if (span.getSpanContext().isSampled()) {
            counter.submitted();
        }
    }

    @Override
    public boolean isEndRequired() {
        return true;
    }

    @Override
    public CompletableResultCode forceFlush() {
        // A shut-down batch processor never completes a flush; there is nothing left to send.
        if (!active.get()) {
            return CompletableResultCode.ofSuccess();
        }
        return delegate.forceFlush();
    }

    @Override
    public CompletableResultCode shutdown() {
        if (!active.getAndSet(false)) {
            return CompletableResultCode.ofSuccess();
        }
        scopes.clear();
        excluded.clear();
        return delegate.shutdown();
    }

    @Override
    public String toString() {
        return "TessarySpanProcessor{" + delegate + "}";
    }

    static ReadableSpan shape(
            ReadableSpan span, @org.jspecify.annotations.Nullable TessaryContext scope, ContentPolicy policy) {
        boolean hasScope = scope != null && !scope.isEmpty();
        if (!hasScope && !policy.changesSpans()) {
            return span;
        }
        SpanData data = span.toSpanData();
        Attributes current = data.getAttributes();
        AttributesBuilder merged = current.toBuilder();
        int added = 0;
        if (hasScope) {
            added += addIfAbsent(merged, current, TessaryAttributes.SESSION_ID, scope.sessionId());
            added += addIfAbsent(merged, current, TessaryAttributes.USER_ID, scope.userId());
            added += addIfAbsent(merged, current, TessaryAttributes.CONVERSATION_ID, scope.conversationId());
            if (scope.callSite() != null && LlmSpans.isLlmCall(current)) {
                added += addIfAbsent(merged, current, TessaryAttributes.CALL_SITE_ID, scope.callSite());
            }
            Map<String, String> prompt = scope.promptAttributes();
            if (!prompt.isEmpty()
                    && !hasKey(current, TessaryAttributes.PROMPT_NAME.getKey())
                    && !hasKey(current, TessaryAttributes.PROMPT_VERSION.getKey())) {
                for (Map.Entry<String, String> entry : prompt.entrySet()) {
                    merged.put(AttributeKey.stringKey(entry.getKey()), entry.getValue());
                    added++;
                }
            }
        }
        if (added == 0 && !policy.changesSpans()) {
            return span;
        }
        Attributes withScope = added == 0 ? current : merged.build();
        Attributes shaped = policy.attributes(withScope);
        List<EventData> events = policy.events(data.getEvents());
        StatusData status = policy.status(data.getStatus());
        if (shaped == current && events == data.getEvents() && status == data.getStatus()) {
            return span;
        }
        return new ShapedSpan(span, data, shaped, events, status, added);
    }

    /** By name, whatever the type: a producer's {@code session.id} sent as a number still counts as set. */
    static boolean hasKey(Attributes attributes, String name) {
        boolean[] found = {false};
        attributes.forEach((key, value) -> {
            if (key.getKey().equals(name)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static int addIfAbsent(
            AttributesBuilder builder,
            Attributes current,
            AttributeKey<String> key,
            @org.jspecify.annotations.Nullable String value) {
        if (value == null || hasKey(current, key.getKey())) {
            return 0;
        }
        builder.put(key, value);
        return 1;
    }
}
