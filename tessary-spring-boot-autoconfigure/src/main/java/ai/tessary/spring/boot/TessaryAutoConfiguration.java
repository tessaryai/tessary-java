// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import ai.tessary.Redactor;
import ai.tessary.SpanFilter;
import ai.tessary.Tessary;
import ai.tessary.prompts.PromptClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SdkTracerProviderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;

/**
 * Sends the spans of the OpenTelemetry SDK Spring Boot configures to Tessary as well, and offers a
 * {@link PromptClient}. Turns on when {@code tessary.token} (or {@code TESSARY_TOKEN}) has text and
 * {@code tessary.enabled} is not {@code false}. Every {@link Redactor} bean applies, in order, and a
 * span reaches Tessary only when every {@link SpanFilter} bean accepts it.
 *
 * <p>Tessary joins through an {@link SdkTracerProviderBuilderCustomizer}, never as a span exporter or batch processor
 * bean, so the application's own exporters keep running as configured.
 */
@AutoConfiguration
@ConditionalOnClass(Tessary.class)
@ConditionalOnBooleanProperty(name = "tessary.enabled", matchIfMissing = true)
@Conditional(OnTessaryToken.class)
@Import(TessaryAutoConfiguration.TracerProviderConfiguration.class)
@EnableConfigurationProperties(TessaryProperties.class)
public class TessaryAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public Tessary tessary(
            TessaryProperties properties,
            ObjectProvider<Redactor> redactor,
            ObjectProvider<SpanFilter> spanFilter,
            org.springframework.core.env.Environment env) {
        // tessary.capture-content, else OpenTelemetry's own switch set to true in Spring configuration
        // (application.yml),
        // which the SDK alone only sees as a system property or environment variable. Only true is adopted: false would
        // mean captureContent(false), which also strips error messages from Tessary's copy, while the SDK on its own
        // reads that switch as "instrumentations record no content" and changes nothing else. Any value other than true
        // is read as off, as the SDK does, rather than failing startup.
        Boolean capture = properties.getCaptureContent();
        if (capture == null
                && "true"
                        .equalsIgnoreCase(
                                String.valueOf(env.getProperty("otel.instrumentation.genai.capture-message-content"))
                                        .strip())) {
            capture = Boolean.TRUE;
        }
        Tessary.Builder builder = Tessary.builder()
                .token(java.util.Objects.requireNonNull(properties.getToken()))
                .adminToken(properties.getAdminToken())
                .captureContent(capture)
                .redactor(RedactorChain.of(redactor.orderedStream().toList()))
                .spanFilter(spanFilter.orderedStream().reduce(SpanFilter::and).orElse(null))
                .exportTimeout(properties.getExportTimeout());
        if (properties.getEndpoint() != null) {
            builder.endpoint(properties.getEndpoint());
        }
        return builder.build();
    }

    /** Tessary closes its prompt client itself, so the bean has no destroy method of its own. */
    @Bean(destroyMethod = "")
    @ConditionalOnMissingBean
    public PromptClient tessaryPromptClient(Tessary tessary) {
        return tessary.prompts();
    }

    /**
     * Imported rather than annotated {@code @Configuration}: an application whose component scan covers
     * {@code ai.tessary} would otherwise pick this class up on its own, without the conditions above, and fail at startup
     * asking for a {@link Tessary} that no token created.
     */
    @ConditionalOnClass(SdkTracerProviderBuilderCustomizer.class)
    static class TracerProviderConfiguration {

        @Bean
        SdkTracerProviderBuilderCustomizer tessarySpanProcessor(Tessary tessary) {
            return builder -> builder.addSpanProcessor(tessary.spanProcessor());
        }
    }
}
