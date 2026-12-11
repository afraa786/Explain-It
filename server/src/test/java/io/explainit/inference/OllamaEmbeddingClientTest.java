package io.explainit.inference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class OllamaEmbeddingClientTest {
    private HttpServer server;
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> response = new AtomicReference<>(
        "{\"model\":\"nomic-embed-text:latest\",\"embeddings\":[[0.1,0.2]]}");
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger requests = new AtomicInteger();
    private final String digest = "a".repeat(64);

    @Test
    void embeddingConfigurationIsIndependentOfChatModel() {
        EmbeddingConfiguration defaults = EmbeddingConfiguration.fromEnvironment(Map.of("EXPLAINIT_MODEL", "chat"));
        assertEquals("nomic-embed-text", defaults.model());
        assertEquals(768, defaults.dimensions());
        EmbeddingConfiguration selected = EmbeddingConfiguration.fromEnvironment(Map.of(
            "EXPLAINIT_MODEL", "chat", "EXPLAINIT_EMBEDDING_MODEL", "local-embed"));
        assertEquals("local-embed", selected.model());
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void sendsSingleAndBatchInputsWithCorrectPrefixes() throws Exception {
        start();
        OllamaEmbeddingClient client = client(Duration.ofSeconds(2));
        LocalEmbedding.Result one = client.embed(LocalEmbedding.Purpose.DOCUMENT, "class Foo {}");
        JsonNode sent = new ObjectMapper().readTree(request.get());
        assertEquals("nomic-embed-text", sent.path("model").stringValue());
        assertFalse(sent.path("truncate").booleanValue());
        assertEquals("search_document: class Foo {}", sent.path("input").get(0).stringValue());
        assertEquals(List.of(0.1f, 0.2f), one.vectors().get(0));
        assertEquals(digest, one.digest());
        response.set("{\"model\":\"nomic-embed-text\",\"embeddings\":[[1,2],[3,4]]}");
        LocalEmbedding.Result batch = client.embed(LocalEmbedding.Purpose.QUERY, List.of("first", "second"));
        sent = new ObjectMapper().readTree(request.get());
        assertEquals("search_query: first", sent.path("input").get(0).stringValue());
        assertEquals("search_query: second", sent.path("input").get(1).stringValue());
        assertEquals(List.of(List.of(1f, 2f), List.of(3f, 4f)), batch.vectors());
    }

    @Test
    void rejectsMalformedResponsesAndWrongModelOrDimensions() throws Exception {
        start();
        OllamaEmbeddingClient client = client(Duration.ofSeconds(2));
        for (String value : List.of(
            "{", "{}", "{\"model\":\"other\",\"embeddings\":[[1,2]]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[[]]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1]]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1,2],[1,2]]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1,\"NaN\"]]}",
            "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1,1e999]]}")) {
            response.set(value);
            assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
                assertThrows(InferenceException.class,
                    () -> client.embed(LocalEmbedding.Purpose.QUERY, "test")).reason(), value);
        }
    }

    @Test
    void rejectsOversizedInputBeforeAnyHttpRequest() throws Exception {
        start();
        OllamaEmbeddingClient client = client(Duration.ofSeconds(2));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, assertThrows(InferenceException.class,
            () -> client.embed(LocalEmbedding.Purpose.DOCUMENT, "x".repeat(8192))).reason());
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, assertThrows(InferenceException.class,
            () -> client.embed(LocalEmbedding.Purpose.DOCUMENT, List.of(
                "x".repeat(8000), "x".repeat(8000), "x".repeat(8000), "x".repeat(8000),
                "x".repeat(8000)))).reason());
        assertThrows(IllegalArgumentException.class, () -> client.embed(LocalEmbedding.Purpose.QUERY, List.of()));
        assertEquals(0, requests.get());
    }

    @Test
    void missingAndRemoteModelsDoNotReceiveInput() throws Exception {
        start();
        server.removeContext("/api/tags");
        server.createContext("/api/tags", exchange -> respond(exchange, 200, "{\"models\":[]}"));
        assertEquals(InferenceException.Reason.MODEL_NOT_FOUND, assertThrows(InferenceException.class,
            () -> client(Duration.ofSeconds(2)).embed(LocalEmbedding.Purpose.QUERY, "private")).reason());
        server.removeContext("/api/tags");
        server.createContext("/api/tags", exchange -> respond(exchange, 200,
            "{\"models\":[{\"name\":\"nomic-embed-text:latest\",\"size\":1,"
                + "\"details\":{\"format\":\"gguf\"},\"remote_host\":\"example.test\"}]}"));
        assertEquals(InferenceException.Reason.MODEL_NOT_LOCAL, assertThrows(InferenceException.class,
            () -> client(Duration.ofSeconds(2)).embed(LocalEmbedding.Purpose.QUERY, "private")).reason());
        assertEquals(0, requests.get());
    }

    @Test
    void reportsHttpFailureTimeoutAndUnavailableServer() throws Exception {
        start();
        OllamaEmbeddingClient client = client(Duration.ofMillis(300));
        status.set(500);
        InferenceException error = assertThrows(InferenceException.class,
            () -> client.embed(LocalEmbedding.Purpose.QUERY, "test"));
        assertEquals(InferenceException.Reason.HTTP_ERROR, error.reason());
        assertTrue(error.getMessage().contains("retry"));
        server.removeContext("/api/embed");
        server.createContext("/api/embed", exchange -> {
            try { Thread.sleep(800); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            try { respond(exchange, 200, response.get()); } catch (IOException ignored) { exchange.close(); }
        });
        assertEquals(InferenceException.Reason.TIMEOUT, assertThrows(InferenceException.class,
            () -> client.embed(LocalEmbedding.Purpose.QUERY, "test")).reason());
        server.stop(0);
        server = null;
        assertEquals(InferenceException.Reason.UNAVAILABLE, assertThrows(InferenceException.class,
            () -> client.embed(LocalEmbedding.Purpose.QUERY, "test")).reason());
    }

    @Test
    void rejectsNonLoopbackEndpoints() {
        assertThrows(IllegalArgumentException.class, () -> new OllamaEmbeddingClient(
            new EmbeddingConfiguration("nomic-embed-text", 2),
            URI.create("http://example.test:11434"), Duration.ofSeconds(1), Duration.ofSeconds(1)));
    }

    private void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tags", exchange -> respond(exchange, 200,
            "{\"models\":[{\"name\":\"nomic-embed-text:latest\",\"size\":1000,\"digest\":\""
                + digest + "\",\"details\":{\"format\":\"gguf\"}}]}"));
        server.createContext("/api/embed", exchange -> {
            requests.incrementAndGet();
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, status.get(), response.get());
        });
        server.start();
    }

    private OllamaEmbeddingClient client(Duration timeout) {
        return new OllamaEmbeddingClient(new EmbeddingConfiguration("nomic-embed-text", 2),
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()), Duration.ofSeconds(1), timeout);
    }

    private static void respond(HttpExchange exchange, int status, String value) throws IOException {
        byte[] body = value.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) { output.write(body); }
    }
}
