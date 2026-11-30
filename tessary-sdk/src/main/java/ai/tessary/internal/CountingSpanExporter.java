// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;

/** Wraps a span exporter and counts each batch as exported or failed. Not part of the public API. */
public final class CountingSpanExporter implements SpanExporter {

    private final SpanExporter delegate;
    private final DeliveryCounter counter;

    public CountingSpanExporter(SpanExporter delegate, DeliveryCounter counter) {
        this.delegate = delegate;
        this.counter = counter;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        int count = spans.size();
        CompletableResultCode result;
        try {
            result = delegate.export(spans);
        } catch (RuntimeException e) {
            counter.finished(count, false);
            return CompletableResultCode.ofExceptionalFailure(e);
        }
        result.whenComplete(() -> counter.finished(count, result.isSuccess()));
        return result;
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    @Override
    public String toString() {
        return "CountingSpanExporter{" + delegate + "}";
    }
}
