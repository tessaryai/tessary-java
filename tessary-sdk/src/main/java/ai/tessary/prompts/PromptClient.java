// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import ai.tessary.internal.Settings;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Fetches, caches, and writes the managed prompts of one Tessary project over {@code /v1/prompts}.
 *
 * <pre>{@code
 * Prompt prompt = prompts.get("refund-triage",
 *         GetOptions.builder().fallback("You handle refunds for {{store}}.").build());
 * }</pre>
 *
 * <p>Reads use a project ingest key; writes need an admin key. Thread-safe; share one per project. Get one from
 * {@code Tessary.prompts()} or build one with {@link #builder()}.
 */
public final class PromptClient implements AutoCloseable {

    static final int MAX_RETRIES_CAP = 4;

    private final HttpTransport transport;
    private final String apiKey;
    private final @Nullable String adminToken;
    private final Settings settings;
    private final Duration cacheTtl;
    private final PromptCache cache;

    private PromptClient(Builder b, String origin, String apiKey) {
        HttpClient http = b.httpClient != null
                ? b.httpClient
                : HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(b.timeout)
                        .build();
        this.transport = new HttpTransport(origin, http, b.timeout, b.maxRetries, b.retryBackoff, b.sleeper);
        this.apiKey = apiKey;
        this.adminToken = Settings.bearerToken(b.adminToken, "admin token");
        this.settings = b.settings;
        this.cacheTtl = b.cacheTtl;
        this.cache = new PromptCache(b.clock, b.refresher);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The version the {@code production} label points at. */
    public Prompt get(String name) {
        return get(name, GetOptions.defaults());
    }

    /**
     * The version by number, by label, or the {@code production} label when neither is given.
     *
     * <p>A stale cached prompt is returned at once and refreshed in the background. When the fetch fails and nothing is
     * cached, the options' fallback is returned instead of an exception.
     *
     * @throws PromptNotFoundException when no such prompt exists and no fallback was given
     * @throws PromptException for any other failure when no fallback was given
     */
    public Prompt get(String name, GetOptions options) {
        String checked = checkName(name);
        Objects.requireNonNull(options, "options");
        Integer version = options.versionValue();
        String label = options.labelValue();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("name", checked);
        if (version != null) {
            query.put("version", version.toString());
        }
        if (label != null) {
            query.put("label", label);
        }
        String key = PromptCache.key(checked, version, label);
        Duration ttl = options.cacheTtl() != null ? options.cacheTtl() : cacheTtl;
        Integer retries = options.maxRetries();
        Duration timeout = options.fetchTimeout();
        HttpTransport.Ref ref = new HttpTransport.Ref(checked, version, label);
        // Callers on the client's values share one cold load; a caller with its own shares only with its peers.
        String share = retries == null && timeout == null ? null : retries + ":" + timeout;
        try {
            return cache.get(
                    key,
                    ttl,
                    () -> WireFormat.prompt(
                            transport.request("GET", "/v1/prompts/fetch", apiKey, ref, query, null, retries, timeout)),
                    // A background refresh tries once; the cache backs off after a failure.
                    () -> WireFormat.prompt(
                            transport.request("GET", "/v1/prompts/fetch", apiKey, ref, query, null, 0, timeout)),
                    share);
        } catch (PromptException e) {
            if (e instanceof PromptNotFoundException) {
                cache.evict(key);
            }
            if (!options.hasFallback()) {
                throw e;
            }
            return options.fallbackFor(checked);
        }
    }

    /**
     * {@link #get(String, GetOptions)} for a prompt you expect to be text.
     *
     * @throws IllegalStateException when the prompt is a chat prompt
     */
    public TextPrompt getText(String name, GetOptions options) {
        Prompt prompt = get(name, options);
        if (prompt instanceof TextPrompt text) {
            return text;
        }
        throw new IllegalStateException("Prompt '" + name + "' is a chat prompt, not text");
    }

    public TextPrompt getText(String name) {
        return getText(name, GetOptions.defaults());
    }

    /**
     * {@link #get(String, GetOptions)} for a prompt you expect to be chat.
     *
     * @throws IllegalStateException when the prompt is a text prompt
     */
    public ChatPrompt getChat(String name, GetOptions options) {
        Prompt prompt = get(name, options);
        if (prompt instanceof ChatPrompt chat) {
            return chat;
        }
        throw new IllegalStateException("Prompt '" + name + "' is a text prompt, not chat");
    }

    public ChatPrompt getChat(String name) {
        return getChat(name, GetOptions.defaults());
    }

    /** The first page of the project's prompts. Never cached. */
    public PromptPage list() {
        return list(ListOptions.defaults());
    }

    /** One page of the project's prompts, ordered by name. Never cached. */
    public PromptPage list(ListOptions options) {
        Objects.requireNonNull(options, "options");
        HttpTransport.Ref ref =
                new HttpTransport.Ref(options.name() != null ? options.name() : "", null, options.label());
        return WireFormat.page(transport.request("GET", "/v1/prompts", apiKey, ref, options.query(), null, null, null));
    }

    /** Creates a prompt, or a new version of an existing one. Needs an admin key. */
    public Prompt create(CreatePromptRequest request) {
        Objects.requireNonNull(request, "request");
        String name = request.name();
        String token = writer();
        Map<String, @Nullable Object> data;
        try {
            data = transport.request(
                    "POST",
                    "/v1/prompts",
                    token,
                    new HttpTransport.Ref(name, null, null),
                    null,
                    request.toWire(),
                    null,
                    null);
        } finally {
            // Also when the answer is lost: the write may have committed, so nothing read before it is served after.
            cache.evictName(name);
        }
        return WireFormat.prompt(data);
    }

    /**
     * Moves each of {@code newLabels} onto the version, off any other version, then takes each of
     * {@code removeLabels} off it. Either list may be {@code null}. Needs an admin key.
     */
    public Prompt updateLabels(
            String name, int version, @Nullable List<String> newLabels, @Nullable List<String> removeLabels) {
        String checked = checkName(name);
        checkVersion(version);
        Map<String, @Nullable Object> body = new LinkedHashMap<>();
        body.put("name", checked);
        body.put("version", version);
        if (newLabels != null) {
            body.put("new_labels", List.copyOf(newLabels));
        }
        if (removeLabels != null) {
            body.put("remove_labels", List.copyOf(removeLabels));
        }
        String token = writer();
        Map<String, @Nullable Object> data;
        try {
            data = transport.request(
                    "PATCH",
                    "/v1/prompts/labels",
                    token,
                    new HttpTransport.Ref(checked, version, null),
                    null,
                    body,
                    null,
                    null);
        } finally {
            cache.evictName(checked);
        }
        return WireFormat.prompt(data);
    }

    /** Deletes the whole prompt, every version. Needs an admin key; never retried. */
    public boolean delete(String name) {
        return delete(checkName(name), null, null);
    }

    /** Deletes one version; deleting the last version deletes the prompt. Needs an admin key; never retried. */
    public boolean deleteVersion(String name, int version) {
        checkVersion(version);
        return delete(checkName(name), version, null);
    }

    /** Deletes the version a label points at. Needs an admin key; never retried. */
    public boolean deleteLabel(String name, String label) {
        Objects.requireNonNull(label, "label");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label must not be blank");
        }
        return delete(checkName(name), null, trim(label));
    }

    private boolean delete(String name, @Nullable Integer version, @Nullable String label) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("name", name);
        if (version != null) {
            query.put("version", version.toString());
        }
        if (label != null) {
            query.put("label", label);
        }
        String token = writer();
        Map<String, @Nullable Object> data;
        try {
            data = transport.request(
                    "DELETE",
                    "/v1/prompts",
                    token,
                    new HttpTransport.Ref(name, version, label),
                    query,
                    null,
                    null,
                    null);
        } finally {
            cache.evictName(name);
        }
        return Boolean.TRUE.equals(data.get("deleted"));
    }

    /** Drops every cached prompt, so the next read of each one goes to the server. */
    public void clearCache() {
        cache.clear();
    }

    /** Stops the background refresh thread. */
    @Override
    public void close() {
        cache.close();
    }

    // Read at each write, so a key set after the client was built is still used.
    private String writer() {
        String token = adminToken != null
                ? adminToken
                : Settings.bearerToken(settings.get(Settings.ADMIN_TOKEN), "admin token");
        if (token == null) {
            throw new IllegalStateException("Prompt writes need an admin key: set it on the builder, or set "
                    + "tessary.admin-token or TESSARY_ADMIN_TOKEN; the ingest key only reads prompts");
        }
        return token;
    }

    /** Trims the name the way the server does, so cache keys match the stored name. */
    static String checkName(String name) {
        Objects.requireNonNull(name, "name");
        String trimmed = trim(name);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (trimmed.indexOf('|') >= 0) {
            throw new IllegalArgumentException("name must not contain |");
        }
        return trimmed;
    }

    /**
     * Trims the way the server does: whitespace and space characters, so a pasted non-breaking space at either end does
     * not make a second cache key for the same prompt.
     */
    static String trim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isSpace(value.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    static void checkVersion(int version) {
        if (version < 1) {
            throw new IllegalArgumentException("version must be at least 1");
        }
    }

    /** Builds a {@link PromptClient}. The endpoint and key fall back to the same settings {@code Tessary} reads. */
    public static final class Builder {
        private @Nullable String endpoint;
        private @Nullable String apiKey;
        private @Nullable String adminToken;
        private Duration timeout = Duration.ofSeconds(5);
        private Duration cacheTtl = Duration.ofSeconds(60);
        private int maxRetries = 2;
        private Duration retryBackoff = Duration.ofMillis(500);
        private Settings settings = Settings.system();
        private HttpTransport.Sleeper sleeper = duration -> Thread.sleep(duration.toMillis());
        private LongSupplier clock = System::nanoTime;
        private @Nullable Executor refresher;
        private @Nullable HttpClient httpClient;

        private Builder() {}

        /** The instance origin, such as {@code https://app.tessary.ai}. Else {@code tessary.endpoint}. */
        public Builder endpoint(String endpoint) {
            this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
            return this;
        }

        /** A project ingest key, which reads prompts. Else {@code tessary.token}. */
        public Builder apiKey(String apiKey) {
            this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
            return this;
        }

        /** An admin key for writes. Else {@code tessary.admin-token}, read at each write. */
        public Builder adminToken(@Nullable String adminToken) {
            this.adminToken = adminToken;
            return this;
        }

        /** The timeout of each attempt. Defaults to 5 seconds. */
        public Builder timeout(Duration timeout) {
            Objects.requireNonNull(timeout, "timeout");
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            this.timeout = timeout;
            return this;
        }

        /** How long a prompt is served before a background refresh. Defaults to 60 seconds; zero turns caching off. */
        public Builder cacheTtl(Duration cacheTtl) {
            Objects.requireNonNull(cacheTtl, "cacheTtl");
            if (cacheTtl.isNegative()) {
                throw new IllegalArgumentException("cacheTtl must not be negative");
            }
            this.cacheTtl = cacheTtl;
            return this;
        }

        /** Retries of a read after a 429, a 5xx or a connection failure, 0 to 4. Defaults to 2. */
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must not be negative");
            }
            this.maxRetries = Math.min(maxRetries, MAX_RETRIES_CAP);
            return this;
        }

        /** The base wait between attempts, plus up to 250 ms of jitter. Defaults to 500 ms. */
        public Builder retryBackoff(Duration retryBackoff) {
            Objects.requireNonNull(retryBackoff, "retryBackoff");
            if (retryBackoff.isNegative()) {
                throw new IllegalArgumentException("retryBackoff must not be negative");
            }
            this.retryBackoff = retryBackoff;
            return this;
        }

        /** Runs background refreshes; defaults to one daemon thread the client owns. */
        public Builder refreshExecutor(Executor refresher) {
            this.refresher = Objects.requireNonNull(refresher, "refresher");
            return this;
        }

        // For tests.
        Builder settings(Settings settings) {
            this.settings = Objects.requireNonNull(settings, "settings");
            return this;
        }

        Builder sleeper(HttpTransport.Sleeper sleeper) {
            this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
            return this;
        }

        Builder clock(LongSupplier clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        Builder httpClient(HttpClient httpClient) {
            this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
            return this;
        }

        public PromptClient build() {
            String origin = Settings.origin(endpoint != null ? endpoint : settings.get(Settings.ENDPOINT));
            String key = Settings.bearerToken(apiKey != null ? apiKey : settings.get(Settings.TOKEN), "api key");
            if (key == null) {
                throw new IllegalArgumentException(
                        "No Tessary key: set apiKey on the builder, or set tessary.token or TESSARY_TOKEN");
            }
            return new PromptClient(this, origin, key);
        }
    }
}
