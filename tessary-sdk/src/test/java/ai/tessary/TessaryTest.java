// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.tessary.internal.ContentPolicy;
import ai.tessary.internal.Settings;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TessaryTest {

    private static final Settings NONE = Settings.of(Map.of(), Map.of());
    private static final AttributeKey<String> OPERATION = AttributeKey.stringKey("gen_ai.operation.name");

    private final InMemorySpanExporter tessaryExporter = InMemorySpanExporter.create();
    private final InMemorySpanExporter otherExporter = InMemorySpanExporter.create();

    @AfterEach
    void clearCaptureProperty() {
        System.clearProperty(ContentPolicy.CAPTURE_PROPERTY);
    }

    private Tessary.Builder builder() {
        return Tessary.builder()
                .settings(NONE)
                .endpoint("https://tessary.example")
                .token("tsy_w_test")
                .spanExporter(tessaryExporter);
    }

    /** A provider with Tessary's processor and another backend's, the way an application runs both. */
    private SdkTracerProvider provider(Tessary tessary) {
        return SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(otherExporter))
                .addSpanProcessor(tessary.spanProcessor())
                .build();
    }

    private static SpanData only(InMemorySpanExporter exporter) {
        List<SpanData> spans = exporter.getFinishedSpanItems();
        assertThat(spans).hasSize(1);
        return spans.get(0);
    }

    @Test
    void endpointAndTokenComeFromPropertiesThenEnvironment() {
        Settings settings = Settings.of(
                Map.of("tessary.endpoint", "https://from-property.example/v1/traces/"),
                Map.of("TESSARY_ENDPOINT", "https://from-env.example", "TESSARY_TOKEN", "  tsy_w_env\n"));
        try (Tessary tessary = Tessary.builder()
                .settings(settings)
                .spanExporter(tessaryExporter)
                .build()) {
            // Bug: a pasted /v1/traces or trailing slash doubles the path; a newline from a secret file breaks auth.
            assertThat(tessary.endpoint()).isEqualTo("https://from-property.example");
        }
    }

    @Test
    void aMissingEndpointOrTokenSaysWhereToSetIt() {
        assertThatThrownBy(() -> Tessary.builder().settings(NONE).token("t").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TESSARY_ENDPOINT");
        assertThatThrownBy(() -> Tessary.builder()
                        .settings(NONE)
                        .endpoint("https://tessary.example")
                        .build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TESSARY_TOKEN");
    }

    @Test
    void aTokenWithInnerWhitespaceIsRefusedBeforeAnyRequest() {
        assertThatThrownBy(() -> builder().token("tsy_w_ab cd").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace or a control character");
    }

    @Test
    void anEndpointWithoutAScheme() {
        assertThatThrownBy(() -> builder().endpoint("tessary.example").build()).hasMessageContaining("https://");
    }

    @Test
    void serviceNameOnlyAppliesWhenTessaryBuildsTheSdk() {
        // Bug: the name is silently ignored and spans arrive under the application's other service name.
        assertThatThrownBy(() -> builder().serviceName("agent").build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("service.name");
        try (Tessary tessary = builder().build()) {
            assertThatThrownBy(tessary::openTelemetry).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void theSdkTessaryBuildsCarriesTheServiceNameAndExports() {
        try (Tessary tessary = builder().serviceName("support-agent").buildWithSdk()) {
            tessary.openTelemetry()
                    .getTracer("test")
                    .spanBuilder("work")
                    .startSpan()
                    .end();
            FlushResult result = tessary.flush(Duration.ofSeconds(5));

            assertThat(result.ok()).isTrue();
            assertThat(result.exported()).isEqualTo(1);
            assertThat(only(tessaryExporter).getResource().getAttribute(AttributeKey.stringKey("service.name")))
                    .isEqualTo("support-agent");
        }
    }

    @Test
    void contextGoesOnTessarysCopyOnlyAndNeverOverwritesTheProducer() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            try (Scope ignored = TessaryContext.builder()
                    .sessionId("s-1")
                    .userId("u-1")
                    .conversationId("c-1")
                    .makeCurrent()) {
                tracer.spanBuilder("step")
                        .setAttribute("user.id", "producer-user")
                        .startSpan()
                        .end();
            }
            tessary.flush(Duration.ofSeconds(5));

            Attributes tessaryCopy = only(tessaryExporter).getAttributes();
            assertThat(tessaryCopy.get(TessaryAttributes.SESSION_ID)).isEqualTo("s-1");
            assertThat(tessaryCopy.get(TessaryAttributes.CONVERSATION_ID)).isEqualTo("c-1");
            assertThat(tessaryCopy.get(TessaryAttributes.USER_ID)).isEqualTo("producer-user");
            // Bug: the other backend receives ids it never asked for.
            assertThat(only(otherExporter).getAttributes().get(TessaryAttributes.SESSION_ID))
                    .isNull();
        }
    }

    @Test
    void theCallSiteGoesOnLlmCallsOnly() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            try (Scope ignored = TessaryContext.builder().callSite("refunds").makeCurrent()) {
                Span agent = tracer.spanBuilder("invoke_agent")
                        .setAttribute(OPERATION, "invoke_agent")
                        .startSpan();
                try (Scope inner = agent.makeCurrent()) {
                    tracer.spanBuilder("chat")
                            .setAttribute(OPERATION, "chat")
                            .startSpan()
                            .end();
                    tracer.spanBuilder("tool")
                            .setAttribute(OPERATION, "execute_tool")
                            .startSpan()
                            .end();
                } finally {
                    agent.end();
                }
            }
            tessary.flush(Duration.ofSeconds(5));

            Map<String, String> callSites = new java.util.HashMap<>();
            for (SpanData span : tessaryExporter.getFinishedSpanItems()) {
                callSites.put(
                        span.getName(), String.valueOf(span.getAttributes().get(TessaryAttributes.CALL_SITE_ID)));
            }
            // Bug: the agent and tool spans count as calls from the call site, inflating its call count.
            assertThat(callSites)
                    .containsEntry("chat", "refunds")
                    .containsEntry("invoke_agent", "null")
                    .containsEntry("tool", "null");
        }
    }

    @Test
    void anExcludedScopeKeepsItsWholeTraceOutOfTessarysCopyOnly() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            try (Scope ignored =
                    TessaryContext.builder().callSite("self").excluded(true).makeCurrent()) {
                // A new trace that keeps the scope, as an application starts one for background work.
                Span root = tracer.spanBuilder("invoke_agent")
                        .setParent(io.opentelemetry.context.Context.current().with(Span.getInvalid()))
                        .startSpan();
                try (Scope inner = root.makeCurrent()) {
                    tracer.spanBuilder("chat")
                            .setAttribute(OPERATION, "chat")
                            .startSpan()
                            .end();
                } finally {
                    root.end();
                }
            }
            tracer.spanBuilder("after").startSpan().end();
            FlushResult result = tessary.flush(Duration.ofSeconds(5));

            // Bug: work Tessary must not see (its own analysis of these traces) feeds back into it.
            assertThat(only(tessaryExporter).getName()).isEqualTo("after");
            assertThat(otherExporter.getFinishedSpanItems())
                    .extracting(SpanData::getName)
                    .containsExactlyInAnyOrder("chat", "invoke_agent", "after");
            assertThat(result.exported()).isEqualTo(1);
        }
    }

    @Test
    void aScopeGivenOnlyToSetParentReachesTheChildrenOfASpanMadeCurrentDirectly() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            // The scope rides on the root's parent context only; span.makeCurrent() builds from Context.current().
            io.opentelemetry.context.Context sent = TessaryContext.builder()
                    .callSite("rca")
                    .sessionId("s1")
                    .build()
                    .storeInContext(io.opentelemetry.context.Context.root());
            io.opentelemetry.context.Context kept = TessaryContext.builder()
                    .callSite("self")
                    .excluded(true)
                    .build()
                    .storeInContext(io.opentelemetry.context.Context.root());
            for (io.opentelemetry.context.Context parent : List.of(sent, kept)) {
                Span root = tracer.spanBuilder("invoke_agent").setParent(parent).startSpan();
                try (Scope inner = root.makeCurrent()) {
                    Span step = tracer.spanBuilder("step").startSpan();
                    try (Scope deeper = step.makeCurrent()) {
                        tracer.spanBuilder("chat")
                                .setAttribute(OPERATION, "chat")
                                .startSpan()
                                .end();
                    } finally {
                        step.end();
                    }
                } finally {
                    root.end();
                }
            }
            tessary.flush(Duration.ofSeconds(5));

            Map<String, SpanData> byName = new java.util.HashMap<>();
            for (SpanData span : tessaryExporter.getFinishedSpanItems()) {
                byName.put(span.getName(), span);
            }
            // Bug: the excluded trace's spans leak into Tessary's copy, three more than the first trace's.
            assertThat(byName).containsOnlyKeys("invoke_agent", "step", "chat");
            assertThat(tessaryExporter.getFinishedSpanItems()).hasSize(3);
            // Bug: the LLM call two levels down goes out with no call site, so Tessary counts it as untagged.
            assertThat(byName.get("chat").getAttributes().get(TessaryAttributes.CALL_SITE_ID))
                    .isEqualTo("rca");
            assertThat(byName.get("step").getAttributes().get(TessaryAttributes.SESSION_ID))
                    .isEqualTo("s1");
            assertThat(otherExporter.getFinishedSpanItems()).hasSize(6);
        }
    }

    @Test
    void aScopeInTheContextStillWinsOverTheParentSpans() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            Span root;
            try (Scope excluded = TessaryContext.builder().excluded(true).makeCurrent()) {
                root = tracer.spanBuilder("invoke_agent").startSpan();
            }
            try (Scope inner = root.makeCurrent();
                    Scope send = TessaryContext.builder()
                            .callSite("sent")
                            .excluded(false)
                            .makeCurrent()) {
                tracer.spanBuilder("chat")
                        .setAttribute(OPERATION, "chat")
                        .startSpan()
                        .end();
            } finally {
                root.end();
            }
            tessary.flush(Duration.ofSeconds(5));

            // Bug: a block that asks to be sent again is overruled by the excluded parent span.
            SpanData chat = only(tessaryExporter);
            assertThat(chat.getAttributes().get(TessaryAttributes.CALL_SITE_ID)).isEqualTo("sent");
        }
    }

    @Test
    void theSpanFilterDecidesWhatReachesTessaryAndAFailingFilterKeepsTheSpanOut() {
        SpanFilter filter = SpanFilter.instrumentationScopes("com.example.agents")
                .and(span -> {
                    if (span.getName().equals("boom")) {
                        throw new IllegalStateException("bad filter");
                    }
                    return true;
                });
        try (Tessary tessary = builder().spanFilter(filter).build()) {
            SdkTracerProvider provider = provider(tessary);
            provider.get("com.example.agents.rca")
                    .spanBuilder("kept")
                    .startSpan()
                    .end();
            provider.get("com.example.agents").spanBuilder("boom").startSpan().end();
            provider.get("com.example.agentsx")
                    .spanBuilder("near-miss")
                    .startSpan()
                    .end();
            provider.get("org.springframework.web")
                    .spanBuilder("http")
                    .startSpan()
                    .end();
            tessary.flush(Duration.ofSeconds(5));

            assertThat(only(tessaryExporter).getName()).isEqualTo("kept");
            assertThat(otherExporter.getFinishedSpanItems()).hasSize(4);
        }
        assertThatThrownBy(() -> SpanFilter.instrumentationScopes()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SpanFilter.instrumentationScopes(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNestedScopeCanSendAgainInsideAnExcludedOne() {
        try (Scope outer = TessaryContext.builder().excluded(true).makeCurrent()) {
            assertThat(TessaryContext.current().isExcluded()).isTrue();
            assertThat(TessaryContext.current().isEmpty()).isFalse();
            try (Scope keep = TessaryContext.builder().callSite("x").makeCurrent()) {
                assertThat(TessaryContext.current().isExcluded()).isTrue();
            }
            try (Scope send = TessaryContext.builder().excluded(false).makeCurrent()) {
                assertThat(TessaryContext.current().isExcluded()).isFalse();
            }
        }
    }

    @Test
    void aNestedContextKeepsWhatItDoesNotSet() {
        try (Scope outer = TessaryContext.builder().sessionId("s").userId("u").makeCurrent();
                Scope inner = TessaryContext.builder().userId("u2").makeCurrent()) {
            TessaryContext current = TessaryContext.current();
            assertThat(current.sessionId()).isEqualTo("s");
            assertThat(current.userId()).isEqualTo("u2");
        }
        assertThat(TessaryContext.current().isEmpty()).isTrue();
    }

    @Test
    void aPromptKeptElsewhereLinksEverySpanUnlessTheProducerLinkedOne() {
        try (Tessary tessary = builder().build()) {
            Tracer tracer = provider(tessary).get("test");
            try (Scope ignored =
                    TessaryContext.builder().prompt("refund-triage", "v12").makeCurrent()) {
                tracer.spanBuilder("plain").startSpan().end();
                tracer.spanBuilder("producer")
                        .setAttribute(TessaryAttributes.PROMPT_NAME, "other")
                        .startSpan()
                        .end();
            }
            tessary.flush(Duration.ofSeconds(5));

            Map<String, Attributes> byName = new java.util.HashMap<>();
            tessaryExporter.getFinishedSpanItems().forEach(s -> byName.put(s.getName(), s.getAttributes()));
            assertThat(byName.get("plain").get(TessaryAttributes.PROMPT_VERSION))
                    .isEqualTo("v12");
            // Bug: a half-and-half link: the producer's name with Tessary's version.
            assertThat(byName.get("producer").get(TessaryAttributes.PROMPT_NAME))
                    .isEqualTo("other");
            assertThat(byName.get("producer").get(TessaryAttributes.PROMPT_VERSION))
                    .isNull();
        }
    }

    @Test
    void aBlankPromptNameIsRefused() {
        assertThatThrownBy(() -> TessaryContext.builder().prompt(" ", "1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void captureOffStripsContentFromTessarysCopyInEveryDialect() {
        try (Tessary tessary = builder().captureContent(false).build()) {
            Tracer tracer = provider(tessary).get("test");
            Span span = tracer.spanBuilder("chat")
                    .setAttribute(OPERATION, "chat")
                    .setAttribute("gen_ai.input.messages", "[{\"role\":\"user\"}]")
                    .setAttribute("input.value", "hi")
                    .setAttribute("llm.input_messages.0.message.content", "hi")
                    .setAttribute("retrieval.documents.0.document.content", "doc")
                    .setAttribute("gen_ai.request.model", "m")
                    .startSpan();
            span.addEvent("gen_ai.user.message", Attributes.of(AttributeKey.stringKey("content"), "hi"));
            span.recordException(new IllegalStateException("card 4111 declined"));
            span.setStatus(StatusCode.ERROR, "card 4111 declined");
            span.end();
            tessary.flush(Duration.ofSeconds(5));

            SpanData copy = only(tessaryExporter);
            assertThat(copy.getAttributes().asMap().keySet())
                    .extracting(AttributeKey::getKey)
                    .containsExactlyInAnyOrder("gen_ai.operation.name", "gen_ai.request.model");
            assertThat(copy.getEvents()).extracting(e -> e.getName()).containsExactly("exception");
            assertThat(copy.getEvents().get(0).getAttributes().get(AttributeKey.stringKey("exception.type")))
                    .isEqualTo("java.lang.IllegalStateException");
            assertThat(copy.getEvents().get(0).getAttributes().get(AttributeKey.stringKey("exception.message")))
                    .isNull();
            assertThat(copy.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(copy.getStatus().getDescription()).isEmpty();
            // The application's other backend still gets everything.
            assertThat(only(otherExporter).getAttributes().get(AttributeKey.stringKey("input.value")))
                    .isEqualTo("hi");
            assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isEqualTo("false");
        }
        // Bug: the JVM-wide switch outlives the Tessary that set it.
        assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isNull();
    }

    @Test
    void aSwitchTheDeploymentAlreadySetWins() {
        System.setProperty(ContentPolicy.CAPTURE_PROPERTY, "true");
        try (Tessary tessary = builder().captureContent(false).build()) {
            assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isEqualTo("true");
            assertThat(tessary.recordsContent()).isFalse();
        }
        assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isEqualTo("true");
    }

    @Test
    void recordsContentIsOffUnlessTheDeploymentTurnsItOn() {
        try (Tessary tessary = builder().build()) {
            // Bug: integrations write prompts onto spans every backend receives without anyone opting in.
            assertThat(tessary.recordsContent()).isFalse();
            System.setProperty(ContentPolicy.CAPTURE_PROPERTY, "true");
            assertThat(tessary.recordsContent()).isTrue();
            System.setProperty(ContentPolicy.CAPTURE_PROPERTY, "false");
            assertThat(tessary.recordsContent()).isFalse();
        }
    }

    @Test
    void flushAfterCloseReturnsAtOnce() {
        Tessary tessary = builder().build();
        tessary.close();
        long started = System.nanoTime();
        // Bug: a shutdown hook that flushes after close waits the whole 30 seconds.
        FlushResult result = tessary.flush(Duration.ofSeconds(30));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(result.timedOut()).isFalse();
    }

    @Test
    void aFlushWaitingForAnotherThreadsFlushKeepsItsOwnDeadline() throws Exception {
        CompletableResultCode never = new CompletableResultCode();
        SpanExporter hanging = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                return never;
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                never.succeed();
                return CompletableResultCode.ofSuccess();
            }
        };
        try (Tessary tessary = builder().spanExporter(hanging).build()) {
            provider(tessary).get("test").spanBuilder("a").startSpan().end();
            Thread first = new Thread(() -> tessary.flush(Duration.ofSeconds(3)));
            first.start();
            Thread.sleep(200);
            long started = System.nanoTime();
            FlushResult second = tessary.flush(Duration.ofMillis(200));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
            assertThat(second.timedOut()).isTrue();
            assertThat(second.pending()).isEqualTo(1);
            first.join();
        }
    }

    @Test
    void anErrorFromTheRedactorNeverReachesTheApplicationsSpanEnd() {
        Redactor overflowing = (key, value) -> {
            throw new StackOverflowError("pathological regex");
        };
        try (Tessary tessary = builder().redactor(overflowing).build()) {
            Span span = provider(tessary)
                    .get("test")
                    .spanBuilder("s")
                    .setAttribute("email", "a@b.c")
                    .startSpan();
            span.end();
            tessary.flush(Duration.ofSeconds(5));
            assertThat(only(tessaryExporter).getAttributes().get(AttributeKey.stringKey("email")))
                    .isNull();
            assertThat(only(otherExporter).getAttributes().get(AttributeKey.stringKey("email")))
                    .isEqualTo("a@b.c");
        }
    }

    @Test
    void aProducersIdOfAnotherTypeStillCountsAsSet() {
        try (Tessary tessary = builder().build()) {
            try (Scope ignored = TessaryContext.builder().sessionId("s-1").makeCurrent()) {
                provider(tessary)
                        .get("test")
                        .spanBuilder("s")
                        .setAttribute("session.id", 42L)
                        .startSpan()
                        .end();
            }
            tessary.flush(Duration.ofSeconds(5));
            Attributes copy = only(tessaryExporter).getAttributes();
            // Bug: two session.id attributes, the producer's number and Tessary's string.
            assertThat(copy.get(AttributeKey.longKey("session.id"))).isEqualTo(42L);
            assertThat(copy.get(TessaryAttributes.SESSION_ID)).isNull();
        }
    }

    @Test
    void closingAnEarlierTessaryLeavesTheSwitchTheLaterOneNeeds() {
        Tessary first = builder().captureContent(false).build();
        Tessary second = builder().captureContent(false).build();
        first.close();
        // Bug: closing the first clears the switch, and instrumentations go back to capturing content.
        assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isEqualTo("false");
        second.close();
        assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isNull();
    }

    @Test
    void registeringGloballyWhenAnotherSdkIsGlobalLeavesNothingRunning() {
        io.opentelemetry.api.GlobalOpenTelemetry.resetForTest();
        io.opentelemetry.api.GlobalOpenTelemetry.set(io.opentelemetry.api.OpenTelemetry.noop());
        try {
            assertThatThrownBy(() -> builder().captureContent(false).buildAndRegisterGlobal())
                    .isInstanceOf(IllegalStateException.class);
            assertThat(System.getProperty(ContentPolicy.CAPTURE_PROPERTY)).isNull();
        } finally {
            io.opentelemetry.api.GlobalOpenTelemetry.resetForTest();
        }
    }

    @Test
    void theRedactorRewritesDropsAndNeverLeaksOnFailure() {
        Redactor redactor = (key, value) -> switch (key) {
            case "enduser.phone" -> null;
            case "email" -> "[email]";
            case "boom" -> throw new IllegalStateException("bug in hook");
            case "weird" -> new Object();
            case "count" -> 7;
            case "ratio" -> 0.5f;
            case "tags" -> List.of("a", "b");
            default -> value;
        };
        try (Tessary tessary = builder().redactor(redactor).build()) {
            Tracer tracer = provider(tessary).get("test");
            tracer.spanBuilder("s")
                    .setAttribute("enduser.phone", "+1555")
                    .setAttribute("email", "a@b.c")
                    .setAttribute("boom", "secret")
                    .setAttribute("weird", "x")
                    .setAttribute("count", "seven")
                    .setAttribute("ratio", 1.0)
                    .setAttribute("tags", "a,b")
                    .setAttribute("kept", true)
                    .startSpan()
                    .end();
            tessary.flush(Duration.ofSeconds(5));

            Attributes copy = only(tessaryExporter).getAttributes();
            assertThat(copy.get(AttributeKey.stringKey("enduser.phone"))).isNull();
            assertThat(copy.get(AttributeKey.stringKey("email"))).isEqualTo("[email]");
            // Bug: a hook that throws lets the original value through.
            assertThat(copy.get(AttributeKey.stringKey("boom"))).isNull();
            assertThat(copy.get(AttributeKey.stringKey("weird"))).isNull();
            assertThat(copy.get(AttributeKey.longKey("count"))).isEqualTo(7L);
            assertThat(copy.get(AttributeKey.doubleKey("ratio"))).isEqualTo(0.5);
            assertThat(copy.get(AttributeKey.stringArrayKey("tags"))).containsExactly("a", "b");
            assertThat(copy.get(AttributeKey.booleanKey("kept"))).isTrue();
        }
    }

    @Test
    void anUnchangedSpanIsHandedOnAsItIs() {
        try (Tessary tessary = builder().build()) {
            provider(tessary).get("test").spanBuilder("s").startSpan().end();
            tessary.flush(Duration.ofSeconds(5));
            assertThat(only(tessaryExporter).getClass().getSimpleName()).doesNotContain("Data");
        }
    }

    @Test
    void flushReportsFailedBatches() {
        SpanExporter failing = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                return CompletableResultCode.ofFailure();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        try (Tessary tessary = builder().spanExporter(failing).build()) {
            Tracer tracer = provider(tessary).get("test");
            tracer.spanBuilder("a").startSpan().end();
            tracer.spanBuilder("b").startSpan().end();
            FlushResult result = tessary.flush(Duration.ofSeconds(5));

            assertThat(result).isEqualTo(new FlushResult(0, 2, 0, 0, false));
            assertThat(result.ok()).isFalse();
            // Each flush reports only what happened since the previous one.
            assertThat(tessary.flush(Duration.ofSeconds(5))).isEqualTo(new FlushResult(0, 0, 0, 0, false));
        }
    }

    @Test
    void anExporterThatThrowsCountsAsFailed() {
        SpanExporter throwing = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                throw new IllegalStateException("broken");
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        try (Tessary tessary = builder().spanExporter(throwing).build()) {
            provider(tessary).get("test").spanBuilder("a").startSpan().end();
            assertThat(tessary.flush(Duration.ofSeconds(5)).failed()).isEqualTo(1);
        }
    }

    @Test
    void flushStopsWaitingAtItsDeadline() {
        CompletableResultCode never = new CompletableResultCode();
        AtomicInteger exports = new AtomicInteger();
        SpanExporter hanging = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                exports.incrementAndGet();
                return never;
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                never.succeed();
                return CompletableResultCode.ofSuccess();
            }
        };
        try (Tessary tessary = builder().spanExporter(hanging).build()) {
            provider(tessary).get("test").spanBuilder("a").startSpan().end();
            FlushResult result = tessary.flush(Duration.ofMillis(200));

            // Bug: a serverless function waits forever on a hung collector.
            assertThat(result.timedOut()).isTrue();
            assertThat(result.pending()).isEqualTo(1);
            assertThat(result.ok()).isFalse();
        }
    }

    @Test
    void closeIsIdempotentAndStopsPrompts() {
        Tessary tessary = builder().build();
        tessary.prompts();
        tessary.close();
        tessary.close();
        assertThatThrownBy(tessary::prompts).isInstanceOf(IllegalStateException.class);
        assertThat(tessary.toString()).contains("tessary.example");
    }

    @Test
    void contextToStringKeepsPeopleOutOfLogs() {
        TessaryContext context = TessaryContext.builder()
                .userId("alice@example.com")
                .callSite("refunds")
                .build();
        assertThat(context.toString()).doesNotContain("alice").contains("refunds");
        assertThat(context)
                .isEqualTo(context.toBuilder().build())
                .hasSameHashCodeAs(context.toBuilder().build());
    }
}
