// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code tessary.spring-ai.*} settings. */
@ConfigurationProperties("tessary.spring-ai")
public class TessarySpringAiProperties {

    /** Whether to add the OpenTelemetry GenAI attributes to Spring AI's observations. */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
