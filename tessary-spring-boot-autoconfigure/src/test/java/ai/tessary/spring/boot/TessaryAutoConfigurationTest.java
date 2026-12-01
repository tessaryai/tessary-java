// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import ai.tessary.Redactor;
import ai.tessary.SpanFilter;
import ai.tessary.Tessary;
import ai.tessary.TessaryContext;
import ai.tessary.prompts.PromptClient;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Scope;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/** A real Spring Boot 4 application with spring-boot-starter-opentelemetry, exporting to a local receiver. */
class TessaryAutoConfigurationTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class App {}

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class AppWithRedactor {
        @Bean
        Redactor redactor() {
            return (key, value) -> key.equals("enduser.phone") ? null : value;
        }
    }

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/traces", exchange -> {
            byte[] raw;
            try (InputStream in = exchange.getRequestBody()) {
                raw = in.readAllBytes();
            }
            if ("gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                    raw = in.readAllBytes();
                }
            }
            bodies.add(new String(raw, StandardCharsets.ISO_8859_1));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ConfigurableApplicationContext run(Class<?> app, String... properties) {
        return new SpringApplicationBuilder(app)
                .web(WebApplicationType.NONE)
                .properties(properties)
                // The starter's metrics exporter would otherwise retry a local collector throughout the test.
                .properties("management.otlp.metrics.export.enabled=false", "spring.main.banner-mode=off")
                // Boot keeps one trace in ten by default; an application that wants every trace says so.
                .properties("management.tracing.sampling.probability=1.0")
                .run();
    }

    private String endpoint() {
        return "tessary.endpoint=http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void aTokenSendsBootsSpansToTessaryAlongsideTheApplicationsOwnPipeline() {
        try (ConfigurableApplicationContext context = run(App.class, endpoint(), "tessary.token=tsy_w_boot")) {
            Tessary tessary = context.getBean(Tessary.class);
            assertThat(context.getBean(PromptClient.class)).isSameAs(tessary.prompts());

            OpenTelemetry openTelemetry = context.getBean(OpenTelemetry.class);
            try (Scope ignored =
                    TessaryContext.builder().sessionId("boot-session").makeCurrent()) {
                openTelemetry.getTracer("t").spanBuilder("work").startSpan().end();
            }
            assertThat(tessary.flush().ok()).isTrue();
        }
        assertThat(bodies).anyMatch(b -> b.contains("boot-session"));
        assertThat(authorizations).containsOnly("Bearer tsy_w_boot");
    }

    @Test
    void aTokenWithoutAnEndpointFailsStartupSayingWhereToSetIt() {
        // Bug: the app starts and silently sends nothing, or fails later with an error that names no setting.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> run(App.class, "tessary.token=t"))
                .hasRootCauseMessage(
                        "No Tessary endpoint: set it on the builder, or set tessary.endpoint or TESSARY_ENDPOINT");
    }

    @Test
    void openTelemetrysContentSwitchSetInSpringConfigurationIsHonoured() {
        try (ConfigurableApplicationContext context = run(
                App.class, endpoint(), "tessary.token=t", "otel.instrumentation.genai.capture-message-content=true")) {
            // Bug: the switch in application.yml was ignored, because only system properties were read.
            assertThat(context.getBean(Tessary.class).recordsContent()).isTrue();
        } finally {
            System.clearProperty("otel.instrumentation.genai.capture-message-content");
        }
        try (ConfigurableApplicationContext context = run(App.class, endpoint(), "tessary.token=t")) {
            assertThat(context.getBean(Tessary.class).recordsContent()).isFalse();
        }
        for (String value : new String[] {"false", "not-a-boolean"}) {
            // Bug: false meant captureContent(false), stripping every error message from Tessary's copy, and a value
            // Spring could not convert failed startup; the SDK alone reads both as "record no content".
            try (ConfigurableApplicationContext context = run(
                    App.class,
                    endpoint(),
                    "tessary.token=t",
                    "otel.instrumentation.genai.capture-message-content=" + value)) {
                assertThat(context.getBean(Tessary.class).recordsContent()).isFalse();
                assertThat(System.getProperty("otel.instrumentation.genai.capture-message-content"))
                        .isNull();
            }
        }
    }

    @Test
    void aBlankTokenFromADeploymentTemplateLeavesTessaryOffInsteadOfFailingStartup() {
        for (String blank : new String[] {"tessary.token=", "tessary.token=   "}) {
            // Bug: TESSARY_TOKEN="" in a compose file stops the whole application from starting.
            try (ConfigurableApplicationContext context = run(App.class, endpoint(), blank)) {
                assertThat(context.getBeansOfType(Tessary.class)).isEmpty();
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class AppWithTwoRedactors {
        @Bean
        @org.springframework.core.annotation.Order(1)
        Redactor phones() {
            return (key, value) -> key.equals("enduser.phone") ? null : value;
        }

        @Bean
        @org.springframework.core.annotation.Order(2)
        Redactor emails() {
            return (key, value) -> value instanceof String s ? s.replace("ada@example.com", "[email]") : value;
        }
    }

    @Test
    void everyRedactorBeanApplies() {
        try (ConfigurableApplicationContext context = run(AppWithTwoRedactors.class, endpoint(), "tessary.token=t")) {
            Tessary tessary = context.getBean(Tessary.class);
            context.getBean(OpenTelemetry.class)
                    .getTracer("t")
                    .spanBuilder("s")
                    .setAttribute("enduser.phone", "+15550100")
                    .setAttribute("note", "mail ada@example.com")
                    .startSpan()
                    .end();
            assertThat(tessary.flush().ok()).isTrue();
        }
        // Bug: with two redactors Spring finds no unique one and Tessary exports everything unredacted.
        assertThat(bodies).noneMatch(b -> b.contains("+15550100") || b.contains("ada@example.com"));
        assertThat(bodies).anyMatch(b -> b.contains("[email]"));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class AppWithSpanFilters {
        @Bean
        SpanFilter agentsOnly() {
            return SpanFilter.instrumentationScopes("com.example.agents");
        }

        @Bean
        SpanFilter noHealthChecks() {
            return span -> !span.getName().equals("health");
        }
    }

    @Test
    void aSpanReachesTessaryOnlyWhenEverySpanFilterBeanAcceptsIt() {
        try (ConfigurableApplicationContext context = run(AppWithSpanFilters.class, endpoint(), "tessary.token=t")) {
            Tessary tessary = context.getBean(Tessary.class);
            OpenTelemetry openTelemetry = context.getBean(OpenTelemetry.class);
            openTelemetry
                    .getTracer("com.example.agents.rca")
                    .spanBuilder("agent-span")
                    .startSpan()
                    .end();
            openTelemetry
                    .getTracer("com.example.agents")
                    .spanBuilder("health")
                    .startSpan()
                    .end();
            openTelemetry
                    .getTracer("org.springframework.web")
                    .spanBuilder("http-span")
                    .startSpan()
                    .end();
            assertThat(tessary.flush().ok()).isTrue();
        }
        // Bug: a web app's HTTP spans, including the requests Tessary's own export makes, reach Tessary.
        assertThat(bodies).anyMatch(b -> b.contains("agent-span"));
        assertThat(bodies).noneMatch(b -> b.contains("http-span") || b.contains("health"));
    }

    /** An application whose own package covers the SDK's, as Tessary's backend in {@code ai.tessary} does. */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @org.springframework.context.annotation.ComponentScan("ai.tessary.spring.boot")
    static class AppScanningTheSdksPackage {}

    @Test
    void anAppWhoseComponentScanCoversTheSdkStartsWithoutAToken() {
        // Bug: the scan picks up the tracer-provider configuration on its own, which then asks for a Tessary bean no
        // token created, and the application fails to start.
        try (ConfigurableApplicationContext context = run(AppScanningTheSdksPackage.class, endpoint())) {
            assertThat(context.getBeansOfType(Tessary.class)).isEmpty();
        }
        try (ConfigurableApplicationContext context =
                run(AppScanningTheSdksPackage.class, endpoint(), "tessary.token=t")) {
            assertThat(context.getBeansOfType(Tessary.class)).hasSize(1);
        }
    }

    @Test
    void withoutATokenOrWhenDisabledTessaryStaysOff() {
        try (ConfigurableApplicationContext context = run(App.class, endpoint())) {
            assertThat(context.getBeansOfType(Tessary.class)).isEmpty();
        }
        try (ConfigurableApplicationContext context =
                run(App.class, endpoint(), "tessary.token=t", "tessary.enabled=false")) {
            assertThat(context.getBeansOfType(Tessary.class)).isEmpty();
        }
    }

    @Test
    void aRedactorBeanAndTheContentSwitchApply() {
        try (ConfigurableApplicationContext context =
                run(AppWithRedactor.class, endpoint(), "tessary.token=t", "tessary.capture-content=false")) {
            Tessary tessary = context.getBean(Tessary.class);
            assertThat(tessary.recordsContent()).isFalse();
            context.getBean(OpenTelemetry.class)
                    .getTracer("t")
                    .spanBuilder("s")
                    .setAttribute("enduser.phone", "+15550100")
                    .setAttribute("input.value", "my card is 4111")
                    .setAttribute("kept", "visible")
                    .startSpan()
                    .end();
            assertThat(tessary.flush().ok()).isTrue();
        }
        assertThat(bodies).anyMatch(b -> b.contains("visible"));
        assertThat(bodies).noneMatch(b -> b.contains("+15550100") || b.contains("4111"));
        System.clearProperty("otel.instrumentation.genai.capture-message-content");
    }
}
