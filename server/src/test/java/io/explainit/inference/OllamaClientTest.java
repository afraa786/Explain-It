package io.explainit.inference;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OllamaClientTest {
    private HttpServer server;
    private final String localModel = "{\"models\":[{\"name\":\"small:latest\",\"size\":1000,"
        + "\"details\":{\"format\":\"gguf\"}}]}";

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void discoversLocalModelAndCompletesConversation() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"model\":\"small:latest\",\"message\":{\"role\":\"assistant\","
                + "\"content\":\"Local answer\"},\"done\":true}");
        });
        OllamaClient client = client(Duration.ofSeconds(2));
        assertTrue(client.listModels().get(0).local());
        assertEquals("Local answer", client.complete("small", List.of(
            new LocalInference.Message(LocalInference.Role.USER, "Hello"))));
        assertTrue(request.get().contains("\"model\":\"small\""));
        assertTrue(request.get().contains("\"stream\":false"));
        assertTrue(request.get().contains("\"content\":\"Hello\""));
        assertTrue(request.get().contains("\"num_ctx\":4096"));
        assertTrue(request.get().contains("\"num_predict\":350"));
    }

    @Test
    void explainSendsPlainTextWithoutAJsonFormatAndKeepsTheContextSize() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"model\":\"small:latest\",\"message\":{\"role\":\"assistant\","
                + "\"content\":\"  It retries three times.  \"},\"done\":true}");
        });
        assertEquals("It retries three times.", client(Duration.ofSeconds(2))
            .explain("small", "Explain code.", "void run() { }\n\nQuestion: what runs?"));
        assertTrue(request.get().contains("\"role\":\"system\""), request.get());
        assertTrue(request.get().contains("Question: what runs?"), request.get());
        assertFalse(request.get().contains("\"format\""), request.get());
        // The same context size as every other call, so that the model is not reloaded.
        assertTrue(request.get().contains("\"num_ctx\":4096"), request.get());
        assertTrue(request.get().contains("\"temperature\":0"), request.get());
    }

    @Test
    void explainKeepsAReplyCutOffAtTheResponseBudgetUpToItsLastSentence() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        server.createContext("/api/chat", exchange -> respond(exchange, 200,
            "{\"model\":\"small:latest\",\"message\":{\"role\":\"assistant\","
                + "\"content\":\"It starts here. Then it goes on and on and\"},\"done\":true,"
                + "\"done_reason\":\"length\"}"));
        assertEquals("It starts here.", client(Duration.ofSeconds(2)).explain("small", "s", "u"));
    }

    @Test
    void explainRefusesTooMuchCodeAndUnusableModelsBeforeSending() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        AtomicInteger chats = new AtomicInteger();
        server.createContext("/api/chat", exchange -> { chats.incrementAndGet(); respond(exchange, 200, "{}"); });
        OllamaClient client = client(Duration.ofSeconds(2));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, assertThrows(InferenceException.class,
            () -> client.explain("small", "s", "x".repeat(10_001))).reason());
        assertEquals(InferenceException.Reason.MODEL_NOT_FOUND, assertThrows(InferenceException.class,
            () -> client.explain("missing", "s", "u")).reason());
        assertThrows(IllegalArgumentException.class, () -> client.explain("model:cloud", "s", "u"));
        assertEquals(0, chats.get());
    }

    @Test
    void jsonRetryUsesRequestedTemperature() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"model\":\"small:latest\",\"message\":{\"role\":\"assistant\","
                + "\"content\":\"{}\"},\"done\":true}");
        });
        OllamaClient client = client(Duration.ofSeconds(2));
        var messages = List.of(new LocalInference.Message(LocalInference.Role.USER, "Hello"));
        client.completeJson("small", messages);
        assertTrue(request.get().contains("\"temperature\":0.0"));
        client.completeJson("small", messages, 0.3);
        assertTrue(request.get().contains("\"temperature\":0.3"));
    }

    @Test
    void rejectsMissingOrRemoteModelsBeforeSendingPrompt() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200,
            "{\"models\":[{\"name\":\"alias:latest\",\"size\":1000,\"remote_host\":\"https://example.test\","
                + "\"details\":{\"format\":\"gguf\"}}]}"));
        AtomicInteger chats = new AtomicInteger();
        server.createContext("/api/chat", exchange -> { chats.incrementAndGet(); respond(exchange, 200, "{}"); });
        OllamaClient client = client(Duration.ofSeconds(2));
        List<LocalInference.Message> prompt = List.of(new LocalInference.Message(LocalInference.Role.USER, "private"));
        assertEquals(InferenceException.Reason.MODEL_NOT_FOUND,
            assertThrows(InferenceException.class, () -> client.complete("missing", prompt)).reason());
        assertEquals(InferenceException.Reason.MODEL_NOT_LOCAL,
            assertThrows(InferenceException.class, () -> client.complete("alias", prompt)).reason());
        assertThrows(IllegalArgumentException.class, () -> client.complete("model:cloud", prompt));
        assertEquals(0, chats.get());
    }

    @Test
    void rejectsUnverifiedAndConflictingModelMetadata() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200,
            "{\"models\":[{\"name\":\"alias:latest\",\"size\":1000,\"details\":{\"format\":\"gguf\"}},"
                + "{\"name\":\"alias:latest\",\"size\":1000,\"remote_model\":\"other:cloud\","
                + "\"details\":{\"format\":\"gguf\"}},{\"name\":\"unknown:latest\"},"
                + "{\"name\":\"renamed:latest\",\"model\":\"model:cloud\",\"size\":1000,"
                + "\"details\":{\"format\":\"gguf\"}}]}"));
        AtomicInteger chats = new AtomicInteger();
        server.createContext("/api/chat", exchange -> { chats.incrementAndGet(); respond(exchange, 200, "{}"); });
        OllamaClient client = client(Duration.ofSeconds(2));
        List<LocalInference.Message> prompt = List.of(new LocalInference.Message(LocalInference.Role.USER, "private"));
        for (String name : List.of("alias", "unknown", "renamed")) {
            assertEquals(InferenceException.Reason.MODEL_NOT_LOCAL,
                assertThrows(InferenceException.class, () -> client.complete(name, prompt)).reason());
        }
        assertEquals(0, chats.get());
    }

    @Test
    void unavailableMalformedAndHttpErrorsAreExplicit() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, "{\"models\":{}}"));
        OllamaClient client = client(Duration.ofSeconds(2));
        assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
            assertThrows(InferenceException.class, client::listModels).reason());
        server.removeContext("/api/tags");
        server.createContext("/api/tags", exchange -> respond(exchange, 503, "not available"));
        assertEquals(InferenceException.Reason.HTTP_ERROR,
            assertThrows(InferenceException.class, client::listModels).reason());
        server.stop(0);
        server = null;
        assertEquals(InferenceException.Reason.UNAVAILABLE,
            assertThrows(InferenceException.class, client::listModels).reason());
    }

    @Test
    void rejectsMalformedCompletionAndTimesOut() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        server.createContext("/api/chat", exchange -> respond(exchange, 200, "{\"done\":true}"));
        OllamaClient client = client(Duration.ofMillis(500));
        List<LocalInference.Message> prompt = List.of(new LocalInference.Message(LocalInference.Role.USER, "Hello"));
        assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
            assertThrows(InferenceException.class, () -> client.complete("small", prompt)).reason());
        server.removeContext("/api/tags");
        server.createContext("/api/tags", exchange -> {
            try { Thread.sleep(800); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            try { respond(exchange, 200, localModel); } catch (IOException ignored) { exchange.close(); }
        });
        assertEquals(InferenceException.Reason.TIMEOUT,
            assertThrows(InferenceException.class, client::listModels).reason());
    }

    @Test
    void rejectsWrongResponseModelAndReportsContextLimits() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        server.createContext("/api/chat", exchange -> respond(exchange, 200,
            "{\"model\":\"other:latest\",\"message\":{\"role\":\"assistant\",\"content\":\"answer\"},\"done\":true}"));
        OllamaClient client = client(Duration.ofSeconds(2));
        List<LocalInference.Message> prompt = List.of(new LocalInference.Message(LocalInference.Role.USER, "Hello"));
        assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
            assertThrows(InferenceException.class, () -> client.complete("small", prompt)).reason());
        server.removeContext("/api/chat");
        server.createContext("/api/chat", exchange -> respond(exchange, 400,
            "{\"error\":\"prompt exceeds the context window\"}"));
        InferenceException overflow = assertThrows(InferenceException.class, () -> client.complete("small", prompt));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, overflow.reason());
        assertTrue(overflow.getMessage().contains("shorter"));
        server.removeContext("/api/chat");
        server.createContext("/api/chat", exchange -> respond(exchange, 200,
            "{\"model\":\"small:latest\",\"done\":true,\"done_reason\":\"length\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"partial\"}}"));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT,
            assertThrows(InferenceException.class, () -> client.complete("small", prompt)).reason());
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT,
            assertThrows(InferenceException.class, () -> client.complete("small", List.of(
                new LocalInference.Message(LocalInference.Role.USER, "x".repeat(6000))))).reason());
    }

    @Test
    void interruptionCancelsAnInFlightRequest() throws Exception {
        startServer();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/api/tags", exchange -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
                respond(exchange, 200, localModel);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                exchange.close();
            }
        });
        OllamaClient client = client(Duration.ofSeconds(10));
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { client.listModels(); } catch (Throwable e) { outcome.set(e); }
        });
        worker.start();
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(3000);
            assertFalse(worker.isAlive());
            assertInstanceOf(InterruptedException.class, outcome.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void completionRequestHasItsOwnTimeout() throws Exception {
        startServer();
        server.createContext("/api/tags", exchange -> respond(exchange, 200, localModel));
        server.createContext("/api/chat", exchange -> {
            try { Thread.sleep(800); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            try { respond(exchange, 200, "{}"); } catch (IOException ignored) { exchange.close(); }
        });
        OllamaClient client = client(Duration.ofMillis(300));
        assertEquals(InferenceException.Reason.TIMEOUT,
            assertThrows(InferenceException.class, () -> client.complete("small",
                List.of(new LocalInference.Message(LocalInference.Role.USER, "Hello")))).reason());
    }

    @Test
    void forbidsNonLoopbackEndpointsAndRedirects() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new OllamaClient(
            URI.create("http://example.test:11434"), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new OllamaClient(
            URI.create("http://localhost:11434"), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new OllamaClient(
            URI.create("http://user@127.0.0.1:11434"), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        startServer();
        server.createContext("/api/tags", exchange -> {
            exchange.getResponseHeaders().add("Location", "https://example.test/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        assertEquals(InferenceException.Reason.HTTP_ERROR,
            assertThrows(InferenceException.class, client(Duration.ofSeconds(2))::listModels).reason());
    }

    private void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.start();
    }

    private OllamaClient client(Duration timeout) {
        return new OllamaClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
            Duration.ofSeconds(1), timeout);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }
}
