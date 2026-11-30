// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Tessary's copy of an ended span: the original with its attributes, events and status replaced. The application's
 * other processors keep the original. Not part of the public API.
 */
final class ShapedSpan implements ReadableSpan {

    private final ReadableSpan original;
    private final SpanData data;

    ShapedSpan(
            ReadableSpan original,
            SpanData originalData,
            Attributes attributes,
            List<EventData> events,
            StatusData status,
            int addedAttributes) {
        this.original = original;
        this.data = new Data(originalData, attributes, events, status, addedAttributes);
    }

    @Override
    public SpanContext getSpanContext() {
        return original.getSpanContext();
    }

    @Override
    public SpanContext getParentSpanContext() {
        return original.getParentSpanContext();
    }

    @Override
    public String getName() {
        return original.getName();
    }

    @Override
    public SpanData toSpanData() {
        return data;
    }

    @Override
    @Deprecated
    @SuppressWarnings("deprecation")
    public io.opentelemetry.sdk.common.InstrumentationLibraryInfo getInstrumentationLibraryInfo() {
        return original.getInstrumentationLibraryInfo();
    }

    @Override
    public InstrumentationScopeInfo getInstrumentationScopeInfo() {
        return original.getInstrumentationScopeInfo();
    }

    @Override
    public boolean hasEnded() {
        return original.hasEnded();
    }

    @Override
    public long getLatencyNanos() {
        return original.getLatencyNanos();
    }

    @Override
    public SpanKind getKind() {
        return original.getKind();
    }

    @Override
    public <T> @Nullable T getAttribute(AttributeKey<T> key) {
        return data.getAttributes().get(key);
    }

    @Override
    public Attributes getAttributes() {
        return data.getAttributes();
    }

    private static final class Data extends DelegatingSpanData {
        private final Attributes attributes;
        private final List<EventData> events;
        private final StatusData status;
        private final int totalAttributeCount;
        private final int totalRecordedEvents;

        Data(SpanData delegate, Attributes attributes, List<EventData> events, StatusData status, int addedAttributes) {
            super(delegate);
            this.attributes = attributes;
            this.events = events;
            this.status = status;
            int removed = delegate.getAttributes().size() + addedAttributes - attributes.size();
            this.totalAttributeCount =
                    Math.max(attributes.size(), delegate.getTotalAttributeCount() + addedAttributes - removed);
            int removedEvents = delegate.getEvents().size() - events.size();
            this.totalRecordedEvents = Math.max(events.size(), delegate.getTotalRecordedEvents() - removedEvents);
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public List<EventData> getEvents() {
            return events;
        }

        @Override
        public StatusData getStatus() {
            return status;
        }

        @Override
        public int getTotalAttributeCount() {
            return totalAttributeCount;
        }

        @Override
        public int getTotalRecordedEvents() {
            return totalRecordedEvents;
        }
    }
}
