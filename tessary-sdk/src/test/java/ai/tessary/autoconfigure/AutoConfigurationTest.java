// SPDX-License-Identifier: Apache-2.0
package ai.tessary.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import ai.tessary.Tessary;
import ai.tessary.TessaryContext;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/** The whole path over the real wire: autoconfigure, Tessary's processor, the OTLP exporter, gzip, the bearer key. */
class AutoConfigurationTest {

    record Received(String path, String authorization, String encoding, byte[] body) {}

    @Test
    void aTokenTurnsTessaryOnAndSpansReachTracesGzippedWithTheKey() throws Exception {
        List<Received> received = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] raw;
            try (InputStream in = exchange.getRequestBody()) {
                raw = in.readAllBytes();
            }
            received.add(new Received(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Content-Encoding"),
                    raw));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            OpenTelemetrySdk sdk = AutoConfiguredOpenTelemetrySdk.builder()
                    .addPropertiesSupplier(() -> Map.of(
                            "otel.traces.exporter", "none",
                            "otel.metrics.exporter", "none",
                            "otel.logs.exporter", "none",
                            "tessary.endpoint", origin + "/",
                            "tessary.token", "tsy_w_auto",
                            "tessary.capture-content", "false"))
                    .disableShutdownHook()
                    .build()
                    .getOpenTelemetrySdk();
            Tessary tessary = TessaryAutoConfigurationCustomizerProvider.tessary();
            assertThat(tessary).isNotNull();
            try (Scope ignored =
                    TessaryContext.builder().sessionId("auto-session").makeCurrent()) {
                sdk.getTracer("t").spanBuilder("work").startSpan().end();
            }
            assertThat(tessary.flush().ok()).isTrue();
            sdk.shutdown().join(5, java.util.concurrent.TimeUnit.SECONDS);
            tessary.close();

            assertThat(received).isNotEmpty();
            Received first = received.get(0);
            assertThat(first.path()).isEqualTo("/v1/traces");
            assertThat(first.authorization()).isEqualTo("Bearer tsy_w_auto");
            assertThat(first.encoding()).isEqualTo("gzip");
            byte[] protobuf;
            try (GZIPInputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(first.body()))) {
                protobuf = in.readAllBytes();
            }
            assertThat(new String(protobuf, java.nio.charset.StandardCharsets.ISO_8859_1))
                    .contains("auto-session");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void withoutATokenOrWhenDisabledNothingIsAdded() {
        for (Map<String, String> properties : List.of(
                Map.<String, String>of(),
                Map.of(
                        "tessary.token",
                        "tsy_w_x",
                        "tessary.enabled",
                        "false",
                        "tessary.endpoint",
                        "https://t.example"))) {
            io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties config =
                    io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties.createFromMap(properties);
            io.opentelemetry.sdk.trace.SdkTracerProviderBuilder builder =
                    io.opentelemetry.sdk.trace.SdkTracerProvider.builder();
            assertThat(TessaryAutoConfigurationCustomizerProvider.addProcessor(builder, config))
                    .isSameAs(builder);
        }
        assertThat(new TessaryAutoConfigurationCustomizerProvider().order()).isZero();
    }

    @Test
    void aMisconfiguredTessaryNeverTakesTheApplicationsSdkDown() {
        io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties config =
                io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties.createFromMap(
                        Map.of("tessary.token", "tsy_w_x", "tessary.endpoint", "not-a-url"));
        io.opentelemetry.sdk.trace.SdkTracerProviderBuilder builder =
                io.opentelemetry.sdk.trace.SdkTracerProvider.builder();
        // Bug: a typo in TESSARY_ENDPOINT stops the agent from tracing anything at all.
        assertThat(TessaryAutoConfigurationCustomizerProvider.addProcessor(builder, config))
                .isSameAs(builder);
    }

    @Test
    void aSecondSetupLeavesTheFirstSdksProcessorRunning() {
        io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties config =
                io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties.createFromMap(
                        Map.of("tessary.token", "tsy_w_x", "tessary.endpoint", "http://127.0.0.1:9"));
        TessaryAutoConfigurationCustomizerProvider.addProcessor(
                io.opentelemetry.sdk.trace.SdkTracerProvider.builder(), config);
        Tessary first = TessaryAutoConfigurationCustomizerProvider.tessary();
        TessaryAutoConfigurationCustomizerProvider.addProcessor(
                io.opentelemetry.sdk.trace.SdkTracerProvider.builder(), config);
        assertThat(TessaryAutoConfigurationCustomizerProvider.tessary()).isNotSameAs(first);
        // Bug: the second setup shut down the processor the first SDK still exports through.
        assertThat(first.prompts()).isNotNull();
        first.close();
        TessaryAutoConfigurationCustomizerProvider.tessary().close();
    }
}
