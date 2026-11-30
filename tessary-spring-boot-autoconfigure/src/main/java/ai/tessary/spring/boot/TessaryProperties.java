// SPDX-License-Identifier: Apache-2.0
package ai.tessary.spring.boot;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code tessary.*} settings. Spring's relaxed binding also reads them from {@code TESSARY_ENDPOINT},
 * {@code TESSARY_TOKEN} and {@code TESSARY_ADMIN_TOKEN}.
 */
@ConfigurationProperties("tessary")
public class TessaryProperties {

    /** Whether to send spans to Tessary. Tessary also stays off until a token is set. */
    private boolean enabled = true;

    /** The instance origin, such as https://app.tessary.ai. */
    private @Nullable String endpoint;

    /** A project ingest key: sends spans and reads prompts. */
    private @Nullable String token;

    /** An admin key, needed only for prompt writes. */
    private @Nullable String adminToken;

    /**
     * Whether instrumentations record message content. false also strips content from Tessary's copy of every span.
     * Unset leaves the instrumentations' own settings alone.
     */
    private @Nullable Boolean captureContent;

    /** How long one export request may take. */
    private Duration exportTimeout = Duration.ofSeconds(10);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public @Nullable String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(@Nullable String endpoint) {
        this.endpoint = endpoint;
    }

    public @Nullable String getToken() {
        return token;
    }

    public void setToken(@Nullable String token) {
        this.token = token;
    }

    public @Nullable String getAdminToken() {
        return adminToken;
    }

    public void setAdminToken(@Nullable String adminToken) {
        this.adminToken = adminToken;
    }

    public @Nullable Boolean getCaptureContent() {
        return captureContent;
    }

    public void setCaptureContent(@Nullable Boolean captureContent) {
        this.captureContent = captureContent;
    }

    public Duration getExportTimeout() {
        return exportTimeout;
    }

    public void setExportTimeout(Duration exportTimeout) {
        this.exportTimeout = exportTimeout;
    }
}
