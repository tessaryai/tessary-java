// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import ai.tessary.Tessary;
import ai.tessary.spring.boot.TessaryAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers {@link GenAiObservationFilter} when Spring AI and a {@link Tessary} bean are present. Spring Boot adds every
 * {@code ObservationFilter} bean to the observation registry. {@code tessary.spring-ai.enabled=false} turns it off.
 *
 * <p>Message content is added only when {@code tessary.capture-content=true} (or the OpenTelemetry switch
 * {@code otel.instrumentation.genai.capture-message-content=true}), because it lands on spans every tracing backend of
 * the application receives, not only Tessary's copy.
 */
@AutoConfiguration(after = TessaryAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.chat.observation.ChatModelObservationContext")
@ConditionalOnBean(Tessary.class)
@ConditionalOnBooleanProperty(name = "tessary.spring-ai.enabled", matchIfMissing = true)
@EnableConfigurationProperties(TessarySpringAiProperties.class)
public class TessarySpringAiAutoConfiguration {

    @Bean
    GenAiObservationFilter tessaryGenAiObservationFilter(Tessary tessary) {
        return new GenAiObservationFilter(tessary::recordsContent);
    }
}
