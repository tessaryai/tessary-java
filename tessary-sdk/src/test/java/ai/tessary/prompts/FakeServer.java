// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/** A local HTTP server that answers from a queue and records every request, so tests see the real wire. */
final class FakeServer implements AutoCloseable {

    record Request(String method, String path, String query, Map<String, List<String>> headers, String body) {
        String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue().get(0);
                }
            }
            return null;
        }
    }

    record Response(int status, String body, Map<String, String> headers, long delayMillis, long bodyDelayMillis) {
        Response(int status, String body, Map<String, String> headers, long delayMillis) {
            this(status, body, headers, delayMillis, 0);
        }
    }

    private final HttpServer server;
    private final ConcurrentLinkedDeque<Response> responses = new ConcurrentLinkedDeque<>();
    private volatile Response fallback = new Response(500, "{}", Map.of(), 0);
    final List<Request> requests = new CopyOnWriteArrayList<>();

    FakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    String origin() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    FakeServer respond(int status, String body) {
        responses.add(new Response(status, body, Map.of(), 0));
        return this;
    }

    FakeServer respond(int status, String body, Map<String, String> headers) {
        responses.add(new Response(status, body, headers, 0));
        return this;
    }

    FakeServer respondSlowly(int status, String body, long delayMillis) {
        responses.add(new Response(status, body, Map.of(), delayMillis));
        return this;
    }

    /** Sends the headers at once and the body only after {@code bodyDelayMillis}: a stalled read. */
    FakeServer respondWithStalledBody(int status, String body, long bodyDelayMillis) {
        responses.add(new Response(status, body, Map.of(), 0, bodyDelayMillis));
        return this;
    }

    FakeServer always(int status, String body) {
        fallback = new Response(status, body, Map.of(), 0);
        return this;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream in = exchange.getRequestBody()) {
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        requests.add(new Request(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getRawQuery(),
                Map.copyOf(exchange.getRequestHeaders()),
                body));
        Response response = responses.poll();
        if (response == null) {
            response = fallback;
        }
        if (response.delayMillis() > 0) {
            try {
                Thread.sleep(response.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        response.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            if (response.bodyDelayMillis() > 0 && bytes.length > 1) {
                out.write(bytes, 0, 1);
                out.flush();
                try {
                    Thread.sleep(response.bodyDelayMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                out.write(bytes, 1, bytes.length - 1);
            } else {
                out.write(bytes);
            }
        } catch (IOException closedByClient) {
            // The client gave up on a stalled body.
        }
    }

    static String envelope(String data) {
        return "{\"data\":" + data + "}";
    }

    static String textPrompt(String name, int version, String body) {
        return envelope("{\"id\":\"p1\",\"name\":\"" + name + "\",\"version\":" + version
                + ",\"type\":\"text\",\"body\":\"" + body + "\",\"config\":{\"model\":\"m\",\"temperature\":0.2},"
                + "\"labels\":[\"production\",\"latest\"],\"tags\":[\"t\"],\"commit_message\":\"first\","
                + "\"created_at\":\"2026-11-20T10:00:00Z\",\"updated_at\":\"2026-11-20T10:00:00Z\"}");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
