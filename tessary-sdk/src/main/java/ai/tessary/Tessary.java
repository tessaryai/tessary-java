// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import ai.tessary.internal.ContentPolicy;
import ai.tessary.internal.CountingSpanExporter;
import ai.tessary.internal.DeliveryCounter;
import ai.tessary.internal.Settings;
import ai.tessary.internal.ShapingSpanProcessor;
import ai.tessary.prompts.PromptClient;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/**
 * Sends spans to a Tessary instance over OTLP/HTTP and gives access to its managed prompts.
 *
 * <p>If your application has no OpenTelemetry SDK yet, let Tessary build one:
 *
 * <pre>{@code
 * Tessary tessary = Tessary.builder()
 *         .serviceName("support-agent")
 *         .buildAndRegisterGlobal();
 * }</pre>
 *
 * <p>If it already builds one, add Tessary's processor to it; your other exporters are left alone:
 *
 * <pre>{@code
 * Tessary tessary = Tessary.builder().build();
 * SdkTracerProvider provider = SdkTracerProvider.builder()
 *         .addSpanProcessor(tessary.spanProcessor())
 *         .build();
 * }</pre>
 *
 * <p>The endpoint and token come from the builder, or else the system properties {@code tessary.endpoint} and
 * {@code tessary.token}, or else the variables {@code TESSARY_ENDPOINT} and {@code TESSARY_TOKEN}. A {@code Tessary}
 * is thread-safe. Close it at shutdown to send what is still queued.
 */
public final class Tessary implements AutoCloseable {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger("ai.tessary");

    private static final Duration DEFAULT_FLUSH_TIMEOUT = Duration.ofSeconds(30);

    private final String origin;
    private final String token;
    private final @Nullable String adminToken;
    private final ShapingSpanProcessor spanProcessor;
    private final DeliveryCounter counter;
    private final ContentPolicy policy;
    private final @Nullable OpenTelemetrySdk sdk;
    private final ReentrantLock flushLock = new ReentrantLock();
    private final Object promptsLock = new Object();
    private @Nullable PromptClient prompts;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean shutdownFinished;

    private Tessary(
            String origin,
            String token,
            @Nullable String adminToken,
            ShapingSpanProcessor spanProcessor,
            DeliveryCounter counter,
            ContentPolicy policy,
            @Nullable OpenTelemetrySdk sdk) {
        this.origin = origin;
        this.token = token;
        this.adminToken = adminToken;
        this.spanProcessor = spanProcessor;
        this.counter = counter;
        this.policy = policy;
        this.sdk = sdk;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The instance origin spans go to, at {@code <origin>/v1/traces}. */
    public String endpoint() {
        return origin;
    }

    /** The processor to add to an {@link SdkTracerProvider} your application builds itself. */
    public SpanProcessor spanProcessor() {
        return spanProcessor;
    }

    /**
     * The OpenTelemetry SDK Tessary built, when built with {@link Builder#buildWithSdk()} or
     * {@link Builder#buildAndRegisterGlobal()}.
     *
     * @throws IllegalStateException when built with {@link Builder#build()}, which builds no SDK
     */
    public OpenTelemetry openTelemetry() {
        if (sdk == null) {
            throw new IllegalStateException(
                    "This Tessary was built with build(), which adds a processor to your SDK and builds none; use "
                            + "buildWithSdk() or buildAndRegisterGlobal() for Tessary to build one");
        }
        return sdk;
    }

    /**
     * Whether instrumentations should record message content: the builder's {@code captureContent} when set, else the
     * deployment's {@code otel.instrumentation.genai.capture-message-content}, else off, as in the OpenTelemetry Java
     * instrumentations. The framework integrations read this; they write content onto spans every backend of the
     * application receives, so it stays off unless someone turns it on.
     */
    public boolean recordsContent() {
        return policy.recordsContent();
    }

    /**
     * Managed prompts on this instance. Reads use this Tessary's ingest token; writes need an admin key from the
     * builder, {@code tessary.admin-token} or {@code TESSARY_ADMIN_TOKEN}.
     */
    public PromptClient prompts() {
        synchronized (promptsLock) {
            if (closed.get()) {
                throw new IllegalStateException("This Tessary is closed");
            }
            if (prompts == null) {
                prompts = PromptClient.builder()
                        .endpoint(origin)
                        .apiKey(token)
                        .adminToken(adminToken)
                        .build();
            }
            return prompts;
        }
    }

    /** {@link #flush(Duration)} with a 30-second deadline. */
    public FlushResult flush() {
        return flush(DEFAULT_FLUSH_TIMEOUT);
    }

    /**
     * Exports everything queued and waits at most {@code timeout}, then reports what happened since the previous flush.
     * A flush that times out keeps running in the background; call it again to wait longer. The deadline covers waiting
     * for another thread's flush too. After {@link #close()}, returns at once: close already sent what was queued.
     */
    public FlushResult flush(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long deadline = System.nanoTime() + saturatedNanos(timeout);
        if (closed.get()) {
            // A close that finished sent everything it was going to, so what never reached the exporter was dropped. A
            // close that timed out may still be exporting, so its spans stay pending rather than counting as dropped.
            return counter.report(counter.snapshot(), shutdownFinished, false);
        }
        try {
            if (!flushLock.tryLock(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                return counter.peek(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return counter.peek(true);
        }
        try {
            long snapshot = counter.snapshot();
            CompletableResultCode result = spanProcessor.forceFlush();
            result.join(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            boolean finished = result.isDone();
            return counter.report(snapshot, finished && result.isSuccess(), !finished);
        } finally {
            flushLock.unlock();
        }
    }

    private static long saturatedNanos(Duration duration) {
        try {
            return Math.max(0, duration.toNanos());
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE / 2;
        }
    }

    /**
     * Sends what is queued, then stops Tessary's exporter. When Tessary built the SDK, the SDK shuts down too;
     * otherwise your provider and its other processors keep running.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (promptsLock) {
            if (prompts != null) {
                prompts.close();
            }
        }
        CompletableResultCode shutdown = sdk != null ? sdk.shutdown() : spanProcessor.shutdown();
        shutdown.join(10, TimeUnit.SECONDS);
        shutdownFinished = shutdown.isDone();
        if (!shutdownFinished) {
            LOG.warning("tessary did not finish sending queued spans within 10 seconds of close(); they may be lost");
        }
        policy.restoreSystemProperties();
    }

    @Override
    public String toString() {
        return "Tessary{endpoint=" + origin + "}";
    }

    /** Builds a {@link Tessary}. Every setting is optional; the endpoint and token fall back to the environment. */
    public static final class Builder {
        private @Nullable String endpoint;
        private @Nullable String token;
        private @Nullable String adminToken;
        private @Nullable String serviceName;
        private @Nullable Resource resource;
        private @Nullable Boolean captureContent;
        private @Nullable Redactor redactor;
        private @Nullable SpanFilter spanFilter;
        private Duration exportTimeout = Duration.ofSeconds(10);
        private Settings settings = Settings.system();
        private @Nullable SpanExporter spanExporter;

        private Builder() {}

        /** The instance origin, such as {@code https://app.tessary.ai}. A trailing {@code /v1/traces} is accepted. */
        public Builder endpoint(String endpoint) {
            this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
            return this;
        }

        /** A project ingest key. It sends spans and reads prompts. */
        public Builder token(String token) {
            this.token = Objects.requireNonNull(token, "token");
            return this;
        }

        /** An admin key, needed only for prompt writes. */
        public Builder adminToken(@Nullable String adminToken) {
            this.adminToken = adminToken;
            return this;
        }

        /**
         * {@code service.name} on the resource of the SDK Tessary builds. Only for {@link #buildWithSdk()} and
         * {@link #buildAndRegisterGlobal()}: with {@link #build()}, set it on your own provider's resource.
         */
        public Builder serviceName(String serviceName) {
            this.serviceName = Objects.requireNonNull(serviceName, "serviceName");
            return this;
        }

        /** The resource of the SDK Tessary builds, merged over the default one. Not for {@link #build()}. */
        public Builder resource(Resource resource) {
            this.resource = Objects.requireNonNull(resource, "resource");
            return this;
        }

        /**
         * {@code true} or {@code false} sets the OpenTelemetry Java instrumentations' content switch unless the
         * deployment already set it. With {@code false}, Tessary's copy of every span also loses message, prompt,
         * tool, retrieval and reranker content, and errors lose their message, stack trace and status text, whatever
         * the instrumentations recorded. Left unset ({@code null}), nothing changes.
         */
        public Builder captureContent(@Nullable Boolean captureContent) {
            this.captureContent = captureContent;
            return this;
        }

        /** Rewrites or drops attribute values on Tessary's copy of spans and span events. */
        public Builder redactor(@Nullable Redactor redactor) {
            this.redactor = redactor;
            return this;
        }

        /** Which spans reach Tessary; every span when unset. Your other exporters still receive every span. */
        public Builder spanFilter(@Nullable SpanFilter spanFilter) {
            this.spanFilter = spanFilter;
            return this;
        }

        /** How long one export request may take. Defaults to 10 seconds. */
        public Builder exportTimeout(Duration exportTimeout) {
            Objects.requireNonNull(exportTimeout, "exportTimeout");
            if (exportTimeout.isNegative() || exportTimeout.isZero()) {
                throw new IllegalArgumentException("exportTimeout must be positive");
            }
            this.exportTimeout = exportTimeout;
            return this;
        }

        // For tests: configuration other than the JVM's own, and an exporter in place of OTLP.
        Builder settings(Settings settings) {
            this.settings = Objects.requireNonNull(settings, "settings");
            return this;
        }

        Builder spanExporter(SpanExporter spanExporter) {
            this.spanExporter = Objects.requireNonNull(spanExporter, "spanExporter");
            return this;
        }

        /** Builds Tessary's processor only; add {@link Tessary#spanProcessor()} to your own SDK. */
        public Tessary build() {
            if (serviceName != null || resource != null) {
                throw new IllegalStateException(
                        "serviceName and resource only apply when Tessary builds the SDK; set service.name on the "
                                + "resource of the provider your application already runs");
            }
            return create(false);
        }

        /** Builds an OpenTelemetry SDK that exports to Tessary, without registering it globally. */
        public Tessary buildWithSdk() {
            return create(true);
        }

        /** Builds an OpenTelemetry SDK that exports to Tessary and registers it as {@code GlobalOpenTelemetry}. */
        public Tessary buildAndRegisterGlobal() {
            Tessary tessary = create(true);
            try {
                io.opentelemetry.api.GlobalOpenTelemetry.set(tessary.openTelemetry());
            } catch (IllegalStateException alreadySet) {
                // Another SDK is already global: don't leave this one's export thread and settings behind.
                tessary.close();
                throw alreadySet;
            }
            return tessary;
        }

        private Tessary create(boolean withSdk) {
            String origin = Settings.origin(endpoint != null ? endpoint : settings.get(Settings.ENDPOINT));
            String bearer = Settings.bearerToken(token != null ? token : settings.get(Settings.TOKEN), "token");
            if (bearer == null) {
                throw new IllegalArgumentException(
                        "No Tessary token: set it on the builder, or set tessary.token or TESSARY_TOKEN");
            }
            String admin = Settings.bearerToken(
                    adminToken != null ? adminToken : settings.get(Settings.ADMIN_TOKEN), "admin token");
            ContentPolicy policy = new ContentPolicy(captureContent, redactor);
            DeliveryCounter counter = new DeliveryCounter();
            SpanExporter exporter = spanExporter != null
                    ? spanExporter
                    : OtlpHttpSpanExporter.builder()
                            .setEndpoint(origin + Settings.TRACES_PATH)
                            .addHeader("Authorization", "Bearer " + bearer)
                            .setCompression("gzip")
                            .setTimeout(exportTimeout)
                            .build();
            ShapingSpanProcessor processor = new ShapingSpanProcessor(
                    BatchSpanProcessor.builder(new CountingSpanExporter(exporter, counter))
                            .build(),
                    counter,
                    policy,
                    spanFilter);
            OpenTelemetrySdk sdk = null;
            if (withSdk) {
                Resource base = Resource.getDefault();
                if (resource != null) {
                    base = base.merge(resource);
                }
                if (serviceName != null) {
                    base = base.merge(Resource.create(io.opentelemetry.api.common.Attributes.of(
                            AttributeKey.stringKey("service.name"), serviceName)));
                }
                sdk = OpenTelemetrySdk.builder()
                        .setTracerProvider(SdkTracerProvider.builder()
                                .setResource(base)
                                .addSpanProcessor(processor)
                                .build())
                        .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                        .build();
            }
            policy.configureSystemProperties();
            return new Tessary(origin, bearer, admin, processor, counter, policy, sdk);
        }
    }
}
