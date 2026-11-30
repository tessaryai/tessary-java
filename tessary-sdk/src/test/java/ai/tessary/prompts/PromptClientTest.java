// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.tessary.internal.Json;
import ai.tessary.internal.Settings;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PromptClientTest {

    private FakeServer server;
    private final AtomicLong clock = new AtomicLong();
    private final List<Runnable> refreshes = new ArrayList<>();
    private final List<Duration> sleeps = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        server = new FakeServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private PromptClient.Builder builder() {
        return PromptClient.builder()
                .settings(Settings.of(Map.of(), Map.of()))
                .endpoint(server.origin())
                .apiKey("tsy_w_read")
                .clock(clock::get)
                .refreshExecutor(refreshes::add)
                .sleeper(sleeps::add);
    }

    private void advance(Duration duration) {
        clock.addAndGet(duration.toNanos());
    }

    @Test
    void fetchesTheProductionLabelWithTheIngestKey() {
        server.respond(200, FakeServer.textPrompt("refund-triage", 3, "Refunds for {{store}}."));
        try (PromptClient client = builder().build()) {
            Prompt prompt = client.get(" refund-triage ");

            assertThat(prompt).isInstanceOf(TextPrompt.class);
            assertThat(prompt.version()).isEqualTo(3);
            assertThat(prompt.config()).containsEntry("model", "m").containsEntry("temperature", 0.2);
            assertThat(prompt.labels()).containsExactly("production", "latest");
            assertThat(prompt.tags()).containsExactly("t");
            assertThat(prompt.commitMessage()).isEqualTo("first");
            assertThat(prompt.type()).isEqualTo("text");
            assertThat(((TextPrompt) prompt).compile(Map.of("store", "Acme"))).isEqualTo("Refunds for Acme.");
            FakeServer.Request request = server.requests.get(0);
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.path()).isEqualTo("/v1/prompts/fetch");
            assertThat(request.query()).isEqualTo("name=refund-triage");
            assertThat(request.header("Authorization")).isEqualTo("Bearer tsy_w_read");
            assertThat(request.header("User-Agent")).startsWith("tessary-java/");
        }
    }

    @Test
    void byVersionOrLabelButNotBoth() {
        server.always(200, FakeServer.textPrompt("p", 2, "x"));
        try (PromptClient client = builder().build()) {
            client.get("p", GetOptions.version(2));
            client.get("p", GetOptions.label("staging"));
            assertThat(server.requests)
                    .extracting(FakeServer.Request::query)
                    .containsExactly("name=p&version=2", "name=p&label=staging");
        }
        assertThatThrownBy(() -> GetOptions.builder().version(1).label("x").build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GetOptions.builder().version(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GetOptions.builder().label(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFreshPromptIsServedFromTheCacheAndAStaleOneRefreshesInTheBackground() {
        server.respond(200, FakeServer.textPrompt("p", 1, "one")).respond(200, FakeServer.textPrompt("p", 2, "two"));
        try (PromptClient client = builder().build()) {
            assertThat(client.get("p").version()).isEqualTo(1);
            assertThat(client.get("p").version()).isEqualTo(1);
            assertThat(server.requests).hasSize(1);

            advance(Duration.ofSeconds(61));
            // Bug: a stale read blocks the caller on the network.
            assertThat(client.get("p").version()).isEqualTo(1);
            assertThat(refreshes).hasSize(1);
            // A second stale read while one refresh is pending starts no other.
            client.get("p");
            assertThat(refreshes).hasSize(1);

            refreshes.remove(0).run();
            assertThat(client.get("p").version()).isEqualTo(2);
        }
    }

    @Test
    void aRefreshThatFailsKeepsTheStalePromptAndOneThat404sDropsIt() {
        server.respond(200, FakeServer.textPrompt("p", 1, "one"))
                .respond(503, "{}")
                .respond(404, "{\"meta\":{\"error\":{\"code\":\"prompts.not_found\",\"message\":\"gone\"}}}")
                .respond(404, "{}");
        try (PromptClient client = builder().build()) {
            client.get("p");
            advance(Duration.ofSeconds(61));
            client.get("p");
            refreshes.remove(0).run();
            assertThat(client.get("p").version()).isEqualTo(1);

            advance(Duration.ofSeconds(6));
            client.get("p");
            refreshes.remove(0).run();
            assertThatThrownBy(() -> client.get("p")).isInstanceOf(PromptNotFoundException.class);
        }
    }

    @Test
    void theFallbackIsReturnedWhenTheServerCannotAnswer() {
        server.always(503, "{}");
        try (PromptClient client = builder().maxRetries(0).build()) {
            Prompt text =
                    client.get("p", GetOptions.builder().fallback("Hi {{name}}").build());
            assertThat(text.isFallback()).isTrue();
            assertThat(text.version()).isZero();
            assertThat(text.spanAttributes()).isEmpty();

            Prompt chat = client.get(
                    "p",
                    GetOptions.builder()
                            .fallback(List.of(ChatMessage.system("Be brief")))
                            .build());
            assertThat(chat).isInstanceOf(ChatPrompt.class);
            // Never cached: a later read still asks the server.
            client.get("p", GetOptions.builder().fallback("x").build());
            assertThat(server.requests).hasSize(3);
        }
    }

    @Test
    void readsRetry429And5xxHonouringRetryAfterAndWritesNeverRetry5xx() {
        server.respond(429, "{}", Map.of("Retry-After", "7"))
                .respond(502, "{}")
                .respond(200, FakeServer.textPrompt("p", 1, "x"));
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            assertThat(client.get("p").version()).isEqualTo(1);
            assertThat(sleeps.get(0)).isEqualTo(Duration.ofSeconds(7));
            assertThat(sleeps.get(1)).isBetween(Duration.ofMillis(500), Duration.ofMillis(750));

            server.respond(503, "{\"error\":{\"code\":\"unavailable\",\"message\":\"down\"}}");
            assertThatThrownBy(() ->
                            client.create(CreatePromptRequest.text("p", "x").build()))
                    .isInstanceOfSatisfying(PromptApiException.class, e -> {
                        assertThat(e.status()).isEqualTo(503);
                        assertThat(e.code()).isEqualTo("unavailable");
                        assertThat(e.serverMessage()).isEqualTo("down");
                    });
            assertThat(server.requests).hasSize(4);
        }
    }

    @Test
    void aRetryAfterPastTheCapWaitsTheCap() {
        server.respond(429, "{}", Map.of("Retry-After", "99999999999999999999"))
                .respond(200, FakeServer.textPrompt("p", 1, "x"));
        try (PromptClient client = builder().build()) {
            client.get("p");
            assertThat(sleeps).containsExactly(Duration.ofSeconds(30));
        }
    }

    @Test
    void retriesStopAtTheLimitAndAPerCallLimitWins() {
        server.always(500, "not json");
        try (PromptClient client = builder().maxRetries(9).build()) {
            assertThatThrownBy(() -> client.get("p"))
                    .isInstanceOfSatisfying(
                            PromptApiException.class, e -> assertThat(e.code()).isEqualTo("http_500"));
            // Capped at 4 retries.
            assertThat(server.requests).hasSize(5);
            server.requests.clear();
            assertThatThrownBy(() ->
                            client.get("q", GetOptions.builder().maxRetries(0).build()))
                    .isInstanceOf(PromptApiException.class);
            assertThat(server.requests).hasSize(1);
        }
    }

    @Test
    void aRedirectIsNeverFollowedSoTheKeyStaysHome() {
        server.respond(302, "", Map.of("Location", "https://elsewhere.example/steal"));
        try (PromptClient client = builder().build()) {
            assertThatThrownBy(() -> client.get("p"))
                    .isInstanceOf(PromptTransportException.class)
                    .hasMessageContaining("redirects are not followed");
        }
    }

    @Test
    void anUnreadableSuccessIsATransportError() {
        server.respond(200, "{\"data\":[]}")
                .respond(200, "<html>")
                .respond(200, FakeServer.envelope("{\"name\":\"p\",\"version\":1,\"type\":\"text\",\"body\":[]}"))
                .respond(200, FakeServer.envelope("{\"name\":\"p\",\"version\":1,\"type\":\"chat\",\"body\":[{}]}"))
                .respond(
                        200,
                        FakeServer.envelope("{\"name\":\"p\",\"version\":\"1\",\"type\":\"text\",\"body\":\"x\"}"));
        try (PromptClient client = builder().cacheTtl(Duration.ZERO).build()) {
            for (int i = 0; i < 5; i++) {
                assertThatThrownBy(() -> client.get("p")).isInstanceOf(PromptTransportException.class);
            }
        }
    }

    @Test
    void aConnectionFailureIsATransportErrorAfterRetries() {
        String origin = server.origin();
        server.close();
        try (PromptClient client = builder().endpoint(origin).build()) {
            assertThatThrownBy(() -> client.get("p")).isInstanceOf(PromptTransportException.class);
            assertThat(sleeps).hasSize(2);
        }
    }

    @Test
    void aSlowServerTimesOutPerAttempt() {
        server.respondSlowly(200, FakeServer.textPrompt("p", 1, "x"), 2_000);
        try (PromptClient client = builder().build()) {
            assertThatThrownBy(() -> client.get(
                            "p",
                            GetOptions.builder()
                                    .fetchTimeout(Duration.ofMillis(100))
                                    .maxRetries(0)
                                    .build()))
                    .isInstanceOf(PromptTransportException.class);
        }
    }

    @Test
    void concurrentColdReadsShareOneLoad() throws Exception {
        server.respondSlowly(200, FakeServer.textPrompt("p", 1, "x"), 300);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try (PromptClient client = builder().build()) {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Prompt>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return client.get("p");
                }));
            }
            go.countDown();
            for (Future<Prompt> result : results) {
                assertThat(result.get(5, TimeUnit.SECONDS).version()).isEqualTo(1);
            }
            // Bug: a cold start sends one request per thread, a thundering herd on a busy service.
            assertThat(server.requests).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void waitersOnAFailedLoadSeeItsError() throws Exception {
        server.respondSlowly(404, "{}", 300);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (PromptClient client = builder().build()) {
            Future<?> first = pool.submit(() -> client.get("p"));
            Thread.sleep(50);
            Future<?> second = pool.submit(() -> client.get("p"));
            assertThatThrownBy(() -> first.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(PromptNotFoundException.class);
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(PromptNotFoundException.class);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aWriteDropsTheNamesCacheAndOnlyThatName() {
        server.respond(200, FakeServer.textPrompt("team/a", 1, "x"))
                .respond(200, FakeServer.textPrompt("team/ab", 1, "y"))
                .respond(200, FakeServer.textPrompt("team/a", 2, "x2"))
                .respond(200, FakeServer.textPrompt("team/a", 2, "x2"));
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            client.get("team/a");
            client.get("team/ab");
            Prompt created = client.create(CreatePromptRequest.text("team/a", "x2")
                    .labels(List.of("production"))
                    .tags(List.of("billing"))
                    .config(Map.of("model", "m"))
                    .commitMessage("shorter")
                    .build());
            assertThat(created.version()).isEqualTo(2);
            assertThat(Json.parse(server.requests.get(2).body()))
                    .isEqualTo(Map.of(
                            "name", "team/a",
                            "type", "text",
                            "body", "x2",
                            "config", Map.of("model", "m"),
                            "labels", List.of("production"),
                            "tags", List.of("billing"),
                            "commit_message", "shorter"));
            assertThat(server.requests.get(2).header("Authorization")).isEqualTo("Bearer tsy_a_admin");

            assertThat(client.get("team/a").version()).isEqualTo(2);
            client.get("team/ab");
            assertThat(server.requests).hasSize(4);
        }
    }

    @Test
    void chatPromptsCreateAndCompileWithPlaceholders() {
        String chat = FakeServer.envelope("{\"name\":\"c\",\"version\":1,\"type\":\"chat\",\"body\":["
                + "{\"role\":\"system\",\"content\":\"You work for {{store}}.\"},"
                + "{\"type\":\"placeholder\",\"name\":\"history\"},"
                + "{\"role\":\"user\",\"content\":\"{{question}}\"}]}");
        server.respond(200, chat).respond(200, chat);
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            client.create(CreatePromptRequest.chat(
                            "c",
                            List.of(
                                    ChatMessage.system("You work for {{store}}."),
                                    new Placeholder("history"),
                                    ChatMessage.user("{{question}}")))
                    .build());
            assertThat(Json.parse(server.requests.get(0).body()))
                    .extracting(m -> ((Map<?, ?>) m).get("body"))
                    .isEqualTo(List.of(
                            Map.of("role", "system", "content", "You work for {{store}}."),
                            Map.of("type", "placeholder", "name", "history"),
                            Map.of("role", "user", "content", "{{question}}")));

            ChatPrompt prompt = client.getChat("c");
            assertThat(prompt.variables()).containsExactly("store", "question");
            List<ChatItem> unfilled = prompt.compile(Map.of("store", "Acme"));
            assertThat(unfilled.get(1)).isEqualTo(new Placeholder("history"));
            assertThatThrownBy(() -> prompt.compileMessages(Map.of())).hasMessageContaining("history");

            List<ChatMessage> messages = prompt.compileMessages(Map.of(
                    "store", "Acme",
                    "question", "Where is my refund?",
                    "history", List.of(ChatMessage.user("Hi {{store}}"), ChatMessage.assistant("Hello"))));
            assertThat(messages)
                    .containsExactly(
                            ChatMessage.system("You work for Acme."),
                            ChatMessage.user("Hi Acme"),
                            ChatMessage.assistant("Hello"),
                            ChatMessage.user("Where is my refund?"));
            assertThatThrownBy(() -> prompt.compile(Map.of("history", List.of("not a message"))))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> client.getText("c")).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void updateLabelsAndDeletesSendTheirShapes() {
        server.respond(200, FakeServer.textPrompt("p", 3, "x"))
                .respond(200, FakeServer.envelope("{\"deleted\":true}"))
                .respond(200, FakeServer.envelope("{\"deleted\":true}"))
                .respond(200, FakeServer.envelope("{\"deleted\":false}"));
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            client.updateLabels("p", 3, List.of("production"), List.of("staging"));
            assertThat(client.delete("p")).isTrue();
            assertThat(client.deleteVersion("p", 2)).isTrue();
            assertThat(client.deleteLabel("p", " staging ")).isFalse();

            FakeServer.Request patch = server.requests.get(0);
            assertThat(patch.method()).isEqualTo("PATCH");
            assertThat(patch.path()).isEqualTo("/v1/prompts/labels");
            assertThat(Json.parse(patch.body()))
                    .isEqualTo(Map.of(
                            "name",
                            "p",
                            "version",
                            3L,
                            "new_labels",
                            List.of("production"),
                            "remove_labels",
                            List.of("staging")));
            assertThat(server.requests.subList(1, 4))
                    .extracting(FakeServer.Request::query)
                    .containsExactly("name=p", "name=p&version=2", "name=p&label=staging");
        }
        assertThatThrownBy(() -> PromptClient.checkName("a|b")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void writesWithoutAnAdminKeySayWhereToSetIt() {
        try (PromptClient client = builder().build()) {
            assertThatThrownBy(() -> client.delete("p"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("TESSARY_ADMIN_TOKEN");
        }
        server.respond(200, FakeServer.envelope("{\"deleted\":true}"));
        try (PromptClient client = builder()
                .settings(Settings.of(Map.of(), Map.of("TESSARY_ADMIN_TOKEN", "tsy_a_env")))
                .build()) {
            client.delete("p");
            assertThat(server.requests.get(0).header("Authorization")).isEqualTo("Bearer tsy_a_env");
        }
    }

    @Test
    void listReadsAPageAndIsNeverCached() {
        String page = FakeServer.envelope("{\"items\":[{\"name\":\"a\",\"type\":\"chat\",\"versions\":[1,2],"
                + "\"labels\":[\"latest\",\"production\"],\"tags\":[],\"updated_at\":\"2026-11-20T10:00:00+05:30\","
                + "\"latest_config\":{\"model\":\"m\"}},{\"name\":\"b\",\"updated_at\":\"garbage\"}],"
                + "\"page\":2,\"limit\":2,\"total\":7}");
        server.respond(200, page).respond(200, page);
        try (PromptClient client = builder().build()) {
            PromptPage result = client.list(ListOptions.builder()
                    .name("a")
                    .label("production")
                    .tag("t")
                    .page(2)
                    .limit(2)
                    .fromUpdatedAt(Instant.parse("2026-11-01T00:00:00Z"))
                    .toUpdatedAt(Instant.parse("2026-12-01T00:00:00Z"))
                    .build());
            assertThat(result.total()).isEqualTo(7);
            assertThat(result.page()).isEqualTo(2);
            assertThat(result.items().get(0))
                    .isEqualTo(new PromptSummary(
                            "a",
                            "chat",
                            List.of(1, 2),
                            List.of("latest", "production"),
                            List.of(),
                            Instant.parse("2026-11-20T04:30:00Z"),
                            Map.of("model", "m")));
            assertThat(result.items().get(1).updatedAt()).isEqualTo(Instant.EPOCH);
            assertThat(server.requests.get(0).query())
                    .isEqualTo("name=a&label=production&tag=t&page=2&limit=2"
                            + "&fromUpdatedAt=2026-11-01T00%3A00%3A00Z&toUpdatedAt=2026-12-01T00%3A00%3A00Z");
            client.list();
            assertThat(server.requests).hasSize(2);
        }
    }

    @Test
    void aFailedRefreshTriesOnceThenBacksOff() {
        server.respond(200, FakeServer.textPrompt("p", 1, "one")).always(503, "{}");
        try (PromptClient client = builder().build()) {
            client.get("p");
            advance(Duration.ofSeconds(61));
            client.get("p");
            refreshes.remove(0).run();
            // Bug: a refresh retries with sleeps on the single refresh thread, holding every other key behind it.
            assertThat(server.requests).hasSize(2);
            assertThat(sleeps).isEmpty();

            // Bug: every read during an outage starts another refresh, hammering the failing server.
            client.get("p");
            assertThat(refreshes).isEmpty();
            advance(Duration.ofSeconds(6));
            assertThat(client.get("p").version()).isEqualTo(1);
            assertThat(refreshes).hasSize(1);
        }
    }

    @Test
    void aWriteWhoseAnswerIsLostStillDropsTheCache() {
        server.respond(200, FakeServer.textPrompt("p", 1, "x"))
                .respond(504, "{}")
                .respond(200, FakeServer.textPrompt("p", 2, "y"));
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            client.get("p");
            assertThatThrownBy(() ->
                            client.create(CreatePromptRequest.text("p", "y").build()))
                    .isInstanceOf(PromptApiException.class);
            // Bug: the write committed but the old prompt is served for the rest of the TTL.
            assertThat(client.get("p").version()).isEqualTo(2);
        }
    }

    @Test
    void aNonBreakingSpaceTrimsAsOnTheServer() {
        server.always(200, FakeServer.textPrompt("p", 1, "x"));
        try (PromptClient client = builder().build()) {
            client.get("\u00a0p\u00a0");
            client.get("p");
            // Bug: a pasted non-breaking space makes a second cache key and a second request.
            assertThat(server.requests).hasSize(1);
            assertThat(server.requests.get(0).query()).isEqualTo("name=p");
            client.get("p", GetOptions.label("\u00a0staging"));
            assertThat(server.requests.get(1).query()).isEqualTo("name=p&label=staging");
        }
        TextPrompt prompt = new TextPrompt(
                new PromptMetadata("t", 1, Map.of(), List.of(), List.of(), null, false), "Hi {{\u00a0name\u00a0}}");
        assertThat(prompt.variables()).containsExactly("name");
        assertThat(prompt.compile(Map.of("name", "Ada"))).isEqualTo("Hi Ada");
    }

    @Test
    void updateLabelsSendsOnlyTheListsGiven() {
        server.always(200, FakeServer.textPrompt("p", 3, "x"));
        try (PromptClient client = builder().adminToken("tsy_a_admin").build()) {
            client.updateLabels("p", 3, List.of("production"), null);
            client.updateLabels("p", 3, null, List.of("staging"));
            assertThat(Json.parse(server.requests.get(0).body()))
                    .isEqualTo(Map.of("name", "p", "version", 3L, "new_labels", List.of("production")));
            assertThat(Json.parse(server.requests.get(1).body()))
                    .isEqualTo(Map.of("name", "p", "version", 3L, "remove_labels", List.of("staging")));
        }
    }

    @Test
    void aStalledBodyTimesOutLikeASlowHeader() {
        server.respondWithStalledBody(200, FakeServer.textPrompt("p", 1, "x"), 3_000);
        try (PromptClient client = builder().build()) {
            long started = System.nanoTime();
            // Bug: the request timeout covers only the headers, so a stalled body hangs the caller indefinitely.
            assertThatThrownBy(() -> client.get(
                            "p",
                            GetOptions.builder()
                                    .fetchTimeout(Duration.ofMillis(300))
                                    .maxRetries(0)
                                    .build()))
                    .isInstanceOf(PromptTransportException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        }
    }

    @Test
    void pagesAndSummariesDoNotShareTheCallersCollections() {
        List<PromptSummary> items = new ArrayList<>();
        PromptPage page = new PromptPage(items, 1, 10, 0);
        items.add(null);
        assertThat(page.items()).isEmpty();
        List<String> labels = new ArrayList<>(List.of("a"));
        PromptSummary summary = new PromptSummary("n", "text", List.of(1), labels, List.of(), Instant.EPOCH, Map.of());
        labels.add("b");
        assertThat(summary.labels()).containsExactly("a");
    }

    @Test
    void clearCacheSendsTheNextReadToTheServer() {
        server.always(200, FakeServer.textPrompt("p", 1, "x"));
        try (PromptClient client = builder().build()) {
            client.get("p");
            client.clearCache();
            client.get("p");
            assertThat(server.requests).hasSize(2);
        }
    }

    @Test
    void builderChecksItsArguments() {
        assertThatThrownBy(() -> PromptClient.builder()
                        .settings(Settings.of(Map.of(), Map.of()))
                        .endpoint(server.origin())
                        .build())
                .hasMessageContaining("TESSARY_TOKEN");
        assertThatThrownBy(() -> builder().timeout(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder().cacheTtl(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder().maxRetries(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder().retryBackoff(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ListOptions.builder().page(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ListOptions.builder().limit(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GetOptions.builder().cacheTtl(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GetOptions.builder().fetchTimeout(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GetOptions.builder().maxRetries(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TextPrompt.fallback(" ", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Placeholder("")).isInstanceOf(IllegalArgumentException.class);
    }
}
