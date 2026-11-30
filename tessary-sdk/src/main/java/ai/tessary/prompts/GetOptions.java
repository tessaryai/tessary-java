// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How to fetch one prompt: by version, by label, or the {@code production} label when neither is given; with what
 * caching, retries and fallback.
 */
public final class GetOptions {

    private static final GetOptions DEFAULTS = builder().build();

    private final @Nullable Integer version;
    private final @Nullable String label;
    private final @Nullable Duration cacheTtl;
    private final @Nullable String fallbackText;
    private final @Nullable List<ChatItem> fallbackChat;
    private final @Nullable Integer maxRetries;
    private final @Nullable Duration fetchTimeout;

    private GetOptions(Builder b) {
        this.version = b.version;
        this.label = b.label;
        this.cacheTtl = b.cacheTtl;
        this.fallbackText = b.fallbackText;
        this.fallbackChat = b.fallbackChat;
        this.maxRetries = b.maxRetries;
        this.fetchTimeout = b.fetchTimeout;
    }

    public static GetOptions defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Shorthand for {@code builder().version(version).build()}. */
    public static GetOptions version(int version) {
        return builder().version(version).build();
    }

    /** Shorthand for {@code builder().label(label).build()}. */
    public static GetOptions label(String label) {
        return builder().label(label).build();
    }

    @Nullable
    Integer versionValue() {
        return version;
    }

    @Nullable
    String labelValue() {
        return label;
    }

    @Nullable
    Duration cacheTtl() {
        return cacheTtl;
    }

    @Nullable
    Integer maxRetries() {
        return maxRetries;
    }

    @Nullable
    Duration fetchTimeout() {
        return fetchTimeout;
    }

    boolean hasFallback() {
        return fallbackText != null || fallbackChat != null;
    }

    Prompt fallbackFor(String name) {
        if (fallbackText != null) {
            return TextPrompt.fallback(name, fallbackText);
        }
        return ChatPrompt.fallback(name, Objects.requireNonNull(fallbackChat));
    }

    public static final class Builder {
        private @Nullable Integer version;
        private @Nullable String label;
        private @Nullable Duration cacheTtl;
        private @Nullable String fallbackText;
        private @Nullable List<ChatItem> fallbackChat;
        private @Nullable Integer maxRetries;
        private @Nullable Duration fetchTimeout;

        private Builder() {}

        /** A version by number, at least 1. Not with {@link #label(String)}. */
        public Builder version(int version) {
            PromptClient.checkVersion(version);
            this.version = version;
            return this;
        }

        /** The version a label points at, such as {@code staging} or {@code latest}. Not with {@link #version(int)}. */
        public Builder label(String label) {
            Objects.requireNonNull(label, "label");
            String trimmed = PromptClient.trim(label);
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("label must not be blank");
            }
            this.label = trimmed;
            return this;
        }

        /** How long a fetched prompt is served from the cache before a background refresh; zero skips the cache. */
        public Builder cacheTtl(Duration cacheTtl) {
            Objects.requireNonNull(cacheTtl, "cacheTtl");
            if (cacheTtl.isNegative()) {
                throw new IllegalArgumentException("cacheTtl must not be negative");
            }
            this.cacheTtl = cacheTtl;
            return this;
        }

        /**
         * Returned instead of an exception when the fetch fails and nothing is cached: a text prompt with version 0,
         * never cached, that links nothing.
         */
        public Builder fallback(String text) {
            this.fallbackText = Objects.requireNonNull(text, "text");
            this.fallbackChat = null;
            return this;
        }

        /** {@link #fallback(String)} for a chat prompt. */
        public Builder fallback(List<? extends ChatItem> messages) {
            this.fallbackChat = List.copyOf(Objects.requireNonNull(messages, "messages"));
            this.fallbackText = null;
            return this;
        }

        /** Retries for this call, 0 to 4; overrides the client's setting. */
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must not be negative");
            }
            this.maxRetries = Math.min(maxRetries, PromptClient.MAX_RETRIES_CAP);
            return this;
        }

        /** The timeout of each attempt for this call; overrides the client's setting. */
        public Builder fetchTimeout(Duration fetchTimeout) {
            Objects.requireNonNull(fetchTimeout, "fetchTimeout");
            if (fetchTimeout.isNegative() || fetchTimeout.isZero()) {
                throw new IllegalArgumentException("fetchTimeout must be positive");
            }
            this.fetchTimeout = fetchTimeout;
            return this;
        }

        public GetOptions build() {
            if (version != null && label != null) {
                throw new IllegalArgumentException("Give a version or a label, not both");
            }
            return new GetOptions(this);
        }
    }
}
