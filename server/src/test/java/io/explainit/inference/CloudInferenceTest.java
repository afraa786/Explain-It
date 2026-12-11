package io.explainit.inference;

import com.sun.net.httpserver.HttpServer;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.qa.EvidenceRetriever;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.QuestionAnswerer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CloudInferenceTest {
    private HttpServer server;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> reply = new AtomicReference<>(
        "{\"model\":\"hosted-model\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\","
            + "\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"insufficient_evidence\\\":true,"
            + "\\\"statements\\\":[]}\"}}]}");
    private final List<LocalInference.Message> messages = List.of(
        new LocalInference.Message(LocalInference.Role.SYSTEM, "system"),
        new LocalInference.Message(LocalInference.Role.USER, "sample question"));

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void localDefaultNeverContactsCloudAndCloudRequiresConfiguration() throws Exception {
        start();
        LocalInference local = local();
        Map<String, String> env = Map.of("EXPLAINIT_CLOUD_BASE_URL", base(),
            "EXPLAINIT_CLOUD_MODEL", "hosted-model");
        var result = InferenceProviders.chat(env, () -> local, (uri, payload) -> fail("cloud consent requested"))
            .inferJson("small", messages);
        assertEquals("local", result.provider());
        assertEquals(0, requests.get());
        assertThrows(IllegalArgumentException.class,
            () -> InferenceProviders.chat(Map.of("EXPLAINIT_AI_PROVIDER", "cloud"), () -> local, (u, p) -> true));
        assertThrows(IllegalArgumentException.class,
            () -> new CloudConfiguration("http://example.test/v1", null, "model", null));
        assertThrows(IllegalArgumentException.class,
            () -> new CloudConfiguration("https://user:pass@example.test/v1", null, "model", null));
        assertThrows(IllegalArgumentException.class,
            () -> InferenceProviders.chat(Map.of("EXPLAINIT_AI_PROVIDER", "invalid"), () -> local, (u, p) -> true));
        assertTrue(InferenceProviders.chat(Map.of("EXPLAINIT_AI_PROVIDER", "auto"), () -> local,
            (u, p) -> fail("cloud consent requested")).inferJson("small", messages).provider()
            .contains("cloud not configured"));
    }

    @Test
    void cloudRequiresPerRequestConsentAndDisplaysExactPayloadWithoutApiKey() throws Exception {
        start();
        AtomicReference<String> preview = new AtomicReference<>();
        CloudConfiguration config = config("api-key-for-test");
        CloudChatInference denied = new CloudChatInference(config, (uri, payload) -> {
            preview.set(payload);
            assertTrue(uri.toString().endsWith("/v1/chat/completions"));
            return false;
        }, Duration.ofSeconds(1), Duration.ofSeconds(2));
        assertEquals(InferenceException.Reason.CONSENT_REQUIRED,
            assertThrows(InferenceException.class, () -> denied.inferJson(null, messages)).reason());
        assertEquals(0, requests.get());
        assertFalse(preview.get().contains("api-key-for-test"));
        CloudChatInference accepted = new CloudChatInference(config, (uri, payload) -> {
            preview.set(payload);
            return true;
        }, Duration.ofSeconds(1), Duration.ofSeconds(2));
        var answer = accepted.inferJson(null, messages);
        assertEquals("cloud", answer.provider());
        assertEquals(preview.get(), body.get());
        assertEquals("Bearer api-key-for-test", authorization.get());
        var sent = new ObjectMapper().readTree(body.get());
        assertEquals("hosted-model", sent.path("model").stringValue());
        assertEquals("sample question", sent.path("messages").get(1).path("content").stringValue());
        assertEquals("json_object", sent.path("response_format").path("type").stringValue());
        assertThrows(InferenceException.class, () -> accepted.inferJson(null, List.of(
            new LocalInference.Message(LocalInference.Role.USER, "password = \"my-private-value\""))));
        assertEquals(1, requests.get());
        assertThrows(InferenceException.class, () -> accepted.inferJson(null, List.of(
            new LocalInference.Message(LocalInference.Role.USER, "api-key-for-test"))));
        assertEquals(1, requests.get());
    }

    @Test
    void autoFallsBackOnlyForTransientFailuresOrDeclinedConsent() throws Exception {
        start();
        LocalInference local = local();
        ChatInference auto = InferenceProviders.chat(env("auto"), () -> local, (uri, payload) -> true);
        for (int code : List.of(429, 500, 503)) {
            status.set(code);
            ChatInference.Reply result = auto.inferJson("small", messages);
            assertTrue(result.provider().startsWith("local (cloud fallback:"), result.provider());
            assertEquals("local answer", result.text());
        }
        status.set(400);
        assertEquals(InferenceException.Reason.HTTP_ERROR,
            assertThrows(InferenceException.class, () -> auto.inferJson("small", messages)).reason());
        status.set(200);
        reply.set("{invalid");
        assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
            assertThrows(InferenceException.class, () -> auto.inferJson("small", messages)).reason());
        assertThrows(IllegalArgumentException.class, () -> auto.inferJson("small", List.of()));
        assertEquals(5, requests.get());
        status.set(302);
        assertEquals(InferenceException.Reason.HTTP_ERROR,
            assertThrows(InferenceException.class, () -> auto.inferJson("small", messages)).reason());
        assertEquals(6, requests.get());
        verify(local, times(3)).completeJson(eq("small"), eq(messages));
        ChatInference denied = InferenceProviders.chat(env("auto"), () -> local, (uri, payload) -> false);
        assertTrue(denied.inferJson("small", messages).provider().contains("consent_required"));
    }

    @Test
    void connectionFailureAndTimeoutFallBackButCloudModeDoesNot() throws Exception {
        start();
        LocalInference local = local();
        Map<String, String> environment = env("auto");
        server.stop(0);
        server = null;
        ChatInference auto = InferenceProviders.chat(environment, () -> local, (u, p) -> true,
            Duration.ofMillis(200));
        assertTrue(auto.inferJson("small", messages).provider().contains("unavailable"));
        ChatInference cloud = InferenceProviders.chat(withMode(environment, "cloud"), () -> local, (u, p) -> true,
            Duration.ofMillis(200));
        assertEquals(InferenceException.Reason.UNAVAILABLE,
            assertThrows(InferenceException.class, () -> cloud.inferJson("small", messages)).reason());
        startSlow();
        ChatInference slow = InferenceProviders.chat(env("auto"), () -> local, (u, p) -> true,
            Duration.ofMillis(150));
        assertTrue(slow.inferJson("small", messages).provider().contains("timeout"));
    }

    @Test
    void malformedResponsesAndApiErrorsNeverExposeTheApiKey() throws Exception {
        start();
        CloudChatInference cloud = new CloudChatInference(config("api-key-for-test"), (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2));
        for (String invalid : List.of(
            "{\"model\":\"wrong\",\"choices\":[]}",
            "{\"model\":\"hosted-model\",\"model\":\"hosted-model\",\"choices\":[]}",
            reply.get() + " {}",
            "{\"model\":\"hosted-model\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"api-key-for-test\"}}]}")) {
            reply.set(invalid);
            InferenceException error = assertThrows(InferenceException.class, () -> cloud.inferJson(null, messages));
            assertEquals(InferenceException.Reason.MALFORMED_RESPONSE, error.reason());
            assertFalse(error.toString().contains("api-key-for-test"));
        }
        status.set(401);
        reply.set("api-key-for-test");
        InferenceException error = assertThrows(InferenceException.class, () -> cloud.inferJson(null, messages));
        assertFalse(error.toString().contains("api-key-for-test"));
    }

    @Test
    void boundsResponsesAndTimesOutStalledResponseBodies() throws Exception {
        start();
        CloudChatInference cloud = new CloudChatInference(config(null), (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2));
        reply.set("x".repeat(300000));
        assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
            assertThrows(InferenceException.class, () -> cloud.inferJson(null, messages)).reason());
        server.stop(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write('{');
                output.flush();
                try { Thread.sleep(800); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            } catch (IOException ignored) {
                exchange.close();
            }
        });
        server.start();
        CloudChatInference slow = new CloudChatInference(config(null), (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofMillis(200));
        assertEquals(InferenceException.Reason.TIMEOUT,
            assertThrows(InferenceException.class, () -> slow.inferJson(null, messages)).reason());
    }

    @Test
    void cloudEmbeddingsAreQueryOnlyAndCannotReuseLocalVectorIdentity() throws Exception {
        start();
        reply.set("{\"model\":\"remote-embed\",\"data\":[{\"index\":0,\"embedding\":[0.5,0.25]}]}");
        CloudEmbeddingInference cloud = new CloudEmbeddingInference(config(null), (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2));
        assertThrows(IllegalArgumentException.class,
            () -> cloud.embed(LocalEmbedding.Purpose.DOCUMENT, List.of("private source")));
        assertEquals(0, requests.get());
        var result = cloud.embed(LocalEmbedding.Purpose.QUERY, List.of("synthetic question"));
        assertEquals(List.of(List.of(0.5f, 0.25f)), result.vectors());
        assertEquals("cloud/remote-embed", result.model());
        assertNull(result.digest());
        assertThrows(IllegalArgumentException.class,
            () -> new EmbeddingStore.Model(result.model(), result.digest(), result.dimensions()));
        for (String invalid : List.of(
            "{\"model\":\"other\",\"data\":[{\"index\":0,\"embedding\":[1,2]}]}",
            "{\"model\":\"remote-embed\",\"data\":[{\"index\":0,\"embedding\":[1,1e999]}]}",
            "{\"model\":\"remote-embed\",\"data\":[{\"index\":0,\"embedding\":[1]}]}")) {
            reply.set(invalid);
            assertEquals(InferenceException.Reason.MALFORMED_RESPONSE,
                assertThrows(InferenceException.class,
                    () -> cloud.embed(LocalEmbedding.Purpose.QUERY, List.of("question"))).reason());
        }
    }

    @Test
    void cloudChatAndEmbeddingModelConfigurationAreIndependent() throws Exception {
        start();
        CloudConfiguration chatOnly = new CloudConfiguration(base(), null, "hosted-model", "bad model!");
        assertEquals("cloud", new CloudChatInference(chatOnly, (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2)).inferJson(null, messages).provider());
        assertThrows(IllegalArgumentException.class, () -> new CloudEmbeddingInference(chatOnly, (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2)));
        CloudConfiguration embeddingOnly = new CloudConfiguration(base(), null, "bad model!", "remote-embed");
        assertDoesNotThrow(() -> new CloudEmbeddingInference(embeddingOnly, (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2)));
        assertThrows(IllegalArgumentException.class, () -> new CloudChatInference(embeddingOnly, (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2)));
    }

    @Test
    void groundedCloudRequestPreservesFollowUpContextAndCitationValidation() throws Exception {
        start();
        String response = "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
            + "\"text\":\"class Demo {}\",\"citations\":[\"src/Demo.java:1-1\"]}]}";
        reply.set(new ObjectMapper().writeValueAsString(Map.of("model", "hosted-model", "choices", List.of(
            Map.of("index", 0, "finish_reason", "stop",
                "message", Map.of("role", "assistant", "content", response))))));
        EvidenceRetriever retriever = (path, question) -> new EvidenceRetriever.Result(
            List.of(new EvidenceRetriever.Snippet("src/Demo.java", 1, 1, "1: class Demo {}\n")), List.of());
        CloudChatInference cloud = new CloudChatInference(config(null), (u, p) -> true,
            Duration.ofSeconds(1), Duration.ofSeconds(2));
        QuestionAnswerer answerer = new GroundedAnswerService(retriever, (ChatInference) cloud, () -> null);
        var answer = answerer.answer(Path.of("."), "What does it do?",
            List.of(new QuestionAnswerer.Turn("Explain Demo", "Earlier response")));
        assertEquals(QuestionAnswerer.Status.ANSWERED, answer.status());
        assertTrue(answer.text().contains("Inference provider: cloud"));
        assertTrue(answer.text().contains("src/Demo.java:1-1"));
        assertTrue(body.get().contains("Explain Demo"));
        assertTrue(body.get().contains("Earlier response"));
        reply.set(reply.get().replace("src/Demo.java:1-1", "src/Demo.java:1-99"));
        assertEquals(QuestionAnswerer.Status.REJECTED, answerer.answer(Path.of("."), "Demo").status());
    }

    private LocalInference local() throws Exception {
        LocalInference result = mock(LocalInference.class);
        when(result.completeJson(anyString(), anyList())).thenReturn("local answer");
        return result;
    }

    private CloudConfiguration config(String key) {
        return new CloudConfiguration(base(), key, "hosted-model", "remote-embed");
    }

    private Map<String, String> env(String mode) {
        return Map.of("EXPLAINIT_AI_PROVIDER", mode, "EXPLAINIT_CLOUD_BASE_URL", base(),
            "EXPLAINIT_CLOUD_MODEL", "hosted-model");
    }

    private static Map<String, String> withMode(Map<String, String> values, String mode) {
        var copy = new java.util.HashMap<>(values);
        copy.put("EXPLAINIT_AI_PROVIDER", mode);
        return copy;
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            requests.incrementAndGet();
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] data = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.start();
    }

    private void startSlow() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try { Thread.sleep(800); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.start();
    }
}
