// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import ai.tessary.internal.Json;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The HTTP leg: the JDK's client, bounded retries, and no redirect ever followed, so a bearer key is never sent on to
 * another host.
 */
final class HttpTransport {

    private static final Logger LOG = Logger.getLogger("ai.tessary");
    static final long RETRY_AFTER_CAP_SECONDS = 30;
    private static final double JITTER_SECONDS = 0.25;

    /** Waits between attempts; replaced in tests. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    /** The prompt a request is about, for {@link PromptNotFoundException}. */
    record Ref(
            String name,
            @Nullable Integer version,
            @Nullable String label) {}

    private final String origin;
    private final HttpClient client;
    private final Duration timeout;
    private final int maxRetries;
    private final Duration backoff;
    private final Sleeper sleeper;
    private final String userAgent;

    HttpTransport(
            String origin, HttpClient client, Duration timeout, int maxRetries, Duration backoff, Sleeper sleeper) {
        this.origin = origin;
        this.client = client;
        this.timeout = timeout;
        this.maxRetries = maxRetries;
        this.backoff = backoff;
        this.sleeper = sleeper;
        this.userAgent = "tessary-java/" + Version.VALUE;
    }

    /**
     * Sends one call with retries and returns the envelope's {@code data} object. {@code maxRetries} and {@code timeout}
     * override the client's values for this call when not {@code null}.
     */
    Map<String, @Nullable Object> request(
            String method,
            String path,
            String token,
            Ref ref,
            @Nullable Map<String, String> query,
            @Nullable Object body,
            @Nullable Integer maxRetriesOverride,
            @Nullable Duration timeoutOverride) {
        URI uri = URI.create(origin + path + encode(query));
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8);
        Duration attemptTimeout = timeoutOverride != null ? timeoutOverride : timeout;
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(attemptTimeout)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .header("User-Agent", userAgent)
                .method(method, publisher);
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        HttpRequest request = builder.build();
        boolean isRead = method.equals("GET");
        int attempts = 1 + (maxRetriesOverride != null ? maxRetriesOverride : maxRetries);
        for (int attempt = 1; ; attempt++) {
            PromptException error;
            boolean retryable;
            Duration wait;
            Object cause;
            try {
                // The request timeout covers only the wait for headers; this bounds the body read as well.
                CompletableFuture<HttpResponse<String>> pending =
                        client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                HttpResponse<String> response;
                try {
                    response = pending.get(attemptTimeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    pending.cancel(true);
                    throw new HttpTimeoutException("no complete answer within " + attemptTimeout);
                } catch (ExecutionException e) {
                    Throwable failure = e.getCause();
                    if (failure instanceof IOException io) {
                        throw io;
                    }
                    throw new IOException(failure);
                }
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    return data(response.body());
                }
                if (status == 404) {
                    throw new PromptNotFoundException(
                            errorParts(status, response.body(), "not found")[1],
                            ref.name(),
                            ref.version(),
                            ref.label());
                }
                if (status < 400 || status >= 600) {
                    throw new PromptTransportException("Unexpected HTTP " + status + "; redirects are not followed");
                }
                String[] parts = errorParts(status, response.body(), "HTTP " + status);
                error = new PromptApiException(status, parts[0], parts[1]);
                retryable = status == 429 || (status >= 500 && isRead);
                wait = waitFor(response.headers().firstValue("Retry-After").orElse(null));
                cause = status;
            } catch (IOException e) {
                error = new PromptTransportException(
                        method + " " + path + " failed: " + e.getClass().getSimpleName(), e);
                retryable = isRead;
                wait = waitFor(null);
                cause = e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PromptTransportException(method + " " + path + " was interrupted", e);
            }
            if (!retryable || attempt >= attempts) {
                throw error;
            }
            int number = attempt;
            Object why = cause;
            LOG.fine(() -> "retrying " + method + " " + path + " after " + why + " (attempt " + number + " of "
                    + attempts + ")");
            try {
                sleeper.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw error;
            }
        }
    }

    private Duration waitFor(@Nullable String retryAfter) {
        if (retryAfter != null && !retryAfter.isEmpty() && retryAfter.chars().allMatch(c -> c >= '0' && c <= '9')) {
            try {
                return Duration.ofSeconds(Math.min(Long.parseLong(retryAfter), RETRY_AFTER_CAP_SECONDS));
            } catch (NumberFormatException e) {
                return Duration.ofSeconds(RETRY_AFTER_CAP_SECONDS);
            }
        }
        long jitterMillis = (long) (ThreadLocalRandom.current().nextDouble() * JITTER_SECONDS * 1000);
        return backoff.plusMillis(jitterMillis);
    }

    private static String encode(@Nullable Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        StringJoiner joiner = new StringJoiner("&", "?", "");
        query.forEach((k, v) -> joiner.add(URLEncoder.encode(k, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20")));
        return joiner.toString();
    }

    /** Code and message from either error shape: the envelope's {@code meta.error}, or a filter's {@code error}. */
    static String[] errorParts(int status, String raw, String reason) {
        try {
            if (Json.parse(raw) instanceof Map<?, ?> doc) {
                Object error = doc.get("meta") instanceof Map<?, ?> meta ? meta.get("error") : null;
                if (error == null) {
                    error = doc.get("error");
                }
                if (error instanceof Map<?, ?> e && e.get("code") != null && e.get("message") != null) {
                    return new String[] {String.valueOf(e.get("code")), String.valueOf(e.get("message"))};
                }
            }
        } catch (IllegalArgumentException ignored) {
            // not JSON
        }
        return new String[] {"http_" + status, reason};
    }

    @SuppressWarnings("unchecked")
    private static Map<String, @Nullable Object> data(String raw) {
        Object doc;
        try {
            doc = Json.parse(raw);
        } catch (IllegalArgumentException e) {
            throw new PromptTransportException("The server answered 2xx with an unreadable body", e);
        }
        if (doc instanceof Map<?, ?> map && map.get("data") instanceof Map<?, ?> data) {
            return (Map<String, @Nullable Object>) data;
        }
        throw new PromptTransportException("The server answered 2xx with an unreadable body");
    }
}
