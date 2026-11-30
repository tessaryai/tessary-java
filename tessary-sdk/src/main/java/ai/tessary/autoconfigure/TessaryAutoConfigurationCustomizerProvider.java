// SPDX-License-Identifier: Apache-2.0
package ai.tessary.autoconfigure;

import ai.tessary.Tessary;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Adds Tessary's processor to an SDK built by OpenTelemetry autoconfigure, or by the OpenTelemetry Java agent with this
 * jar as an extension. It turns on when {@code tessary.token} (or {@code TESSARY_TOKEN}) is set and
 * {@code tessary.enabled} is not {@code false}; {@code tessary.endpoint}, {@code tessary.admin-token} and
 * {@code tessary.capture-content} are read the same way. Your other exporters are left alone.
 */
public final class TessaryAutoConfigurationCustomizerProvider implements AutoConfigurationCustomizerProvider {

    private static final Logger LOG = Logger.getLogger("ai.tessary");
    private static final AtomicReference<@Nullable Tessary> INSTANCE = new AtomicReference<>();

    /** The Tessary that autoconfigure set up, when it set one up. */
    public static @Nullable Tessary tessary() {
        return INSTANCE.get();
    }

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addTracerProviderCustomizer(TessaryAutoConfigurationCustomizerProvider::addProcessor);
    }

    static SdkTracerProviderBuilder addProcessor(SdkTracerProviderBuilder builder, ConfigProperties config) {
        String token = config.getString("tessary.token");
        if (token == null || token.isBlank() || !config.getBoolean("tessary.enabled", true)) {
            return builder;
        }
        Tessary built;
        try {
            Tessary.Builder tessary = Tessary.builder().token(token);
            String endpoint = config.getString("tessary.endpoint");
            if (endpoint != null) {
                tessary.endpoint(endpoint);
            }
            tessary.adminToken(config.getString("tessary.admin-token"));
            tessary.captureContent(config.getBoolean("tessary.capture-content"));
            built = tessary.build();
        } catch (RuntimeException e) {
            // A Tessary misconfiguration must not take the application's whole OpenTelemetry setup down with it.
            LOG.log(
                    Level.WARNING,
                    e,
                    () -> "tessary is configured but could not start, so spans are not sent to " + "Tessary: "
                            + e.getMessage());
            return builder;
        }
        // An earlier instance's processor belongs to the SDK that was built with it; that SDK's shutdown stops it.
        INSTANCE.set(built);
        return builder.addSpanProcessor(built.spanProcessor());
    }

    @Override
    public int order() {
        return 0;
    }
}
