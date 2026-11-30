// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Where configuration comes from when a builder leaves a value out: a JVM system property ({@code tessary.endpoint}),
 * then an environment variable ({@code TESSARY_ENDPOINT}). Not part of the public API.
 */
public final class Settings {

    public static final String ENDPOINT = "tessary.endpoint";
    public static final String TOKEN = "tessary.token";
    public static final String ADMIN_TOKEN = "tessary.admin-token";
    public static final String TRACES_PATH = "/v1/traces";

    private final Function<String, @Nullable String> properties;
    private final Function<String, @Nullable String> environment;

    public Settings(Function<String, @Nullable String> properties, Function<String, @Nullable String> environment) {
        this.properties = properties;
        this.environment = environment;
    }

    public static Settings system() {
        return new Settings(System::getProperty, System::getenv);
    }

    public static Settings of(Map<String, String> properties, Map<String, String> environment) {
        return new Settings(properties::get, environment::get);
    }

    /** The property {@code tessary.admin-token}, or else the variable {@code TESSARY_ADMIN_TOKEN}. */
    public @Nullable String get(String property) {
        String value = properties.apply(property);
        if (value != null && !value.isBlank()) {
            return value;
        }
        value = environment.apply(environmentName(property));
        return value == null || value.isBlank() ? null : value;
    }

    static String environmentName(String property) {
        return property.toUpperCase(java.util.Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    /**
     * A key read from a file or a secret store often ends in a newline. Surrounding whitespace is dropped; whitespace or
     * a control character inside the key is refused here, since the HTTP layer would refuse it later with an error
     * that names neither the key nor the fix.
     */
    public static @Nullable String bearerToken(@Nullable String value, String what) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || Character.isSpaceChar(c)) {
                throw new IllegalArgumentException(
                        "The Tessary " + what + " contains whitespace or a control character; check how it was copied");
            }
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** The instance origin: no trailing slash, and a pasted {@code /v1/traces} taken off. */
    public static String origin(@Nullable String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException(
                    "No Tessary endpoint: set it on the builder, or set tessary.endpoint or TESSARY_ENDPOINT");
        }
        String origin = endpoint.strip();
        while (origin.endsWith("/")) {
            origin = origin.substring(0, origin.length() - 1);
        }
        if (origin.endsWith(TRACES_PATH)) {
            origin = origin.substring(0, origin.length() - TRACES_PATH.length());
        }
        if (!origin.startsWith("https://") && !origin.startsWith("http://")) {
            throw new IllegalArgumentException("The Tessary endpoint must start with https:// or http://");
        }
        return origin;
    }
}
