package io.explainit.cli;

import com.sun.net.httpserver.HttpServer;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.LocalInference;
import io.explainit.inference.OllamaClient;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import io.explainit.discovery.ProjectDiscoveryService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AskCommandTest {
    @TempDir Path tempDir;

    @Test
    void asksUsingPersistedIndexAndReportsCitedAnswer() throws Exception {
        Path root = project();
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:1-3\"]},"
                + "{\"kind\":\"inference\",\"text\":\"The Login class defines login.\","
                + "\"citations\":[\"src/Login.java:1-3\"]}]}");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int exit = cli(service(inference), out, err).execute("ask", "--project", root.toString(), "login");
        assertEquals(0, exit, err.toString());
        assertTrue(out.toString().contains("src/Login.java:1-3"));
        assertTrue(out.toString().contains("Confirmed source"));
        assertTrue(out.toString().contains("Inference: The Login class defines login."));
    }

    @Test
    void askUsesLexicalEvidenceWhenSemanticModelIsUnavailable() throws Exception {
        Path root = project();
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        LocalEmbedding embedding = mock(LocalEmbedding.class);
        when(embedding.identity()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "Ollama unavailable"));
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:1-3\"]}]}");
        QuestionAnswerer answerer = new GroundedAnswerService(new HybridEvidenceRetriever(
            new IndexEvidenceRetriever(new CodeIndexService()), new EmbeddingStore(), () -> embedding),
            inference, () -> "small");
        StringWriter out = new StringWriter();
        assertEquals(0, cli(answerer, out, new StringWriter())
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(out.toString().contains("src/Login.java:1-3"));
        assertTrue(out.toString().contains("Semantic retrieval unavailable; using lexical search"));
    }

    @Test
    void missingIndexAndInferenceFailureHaveActionableErrors() throws Exception {
        Path root = project();
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        StringWriter missing = new StringWriter();
        assertEquals(1, cli(service(inference), new StringWriter(), missing)
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(missing.toString().contains("index <project-directory>"));
        verifyNoInteractions(inference);
        new CodeIndexService().index(root);
        when(inference.completeJson(eq("small"), anyList()))
            .thenThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "not running"));
        StringWriter failure = new StringWriter();
        assertEquals(1, cli(service(inference), new StringWriter(), failure)
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(failure.toString().contains("doctor"));
        assertTrue(failure.toString().contains("not running"));
        when(inference.completeJson(eq("small"), anyList())).thenThrow(
            new InferenceException(InferenceException.Reason.CONTEXT_LIMIT, "Ask a shorter question."));
        StringWriter overflow = new StringWriter();
        assertEquals(1, cli(service(inference), overflow, new StringWriter())
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(overflow.toString().contains("shorter question"));
        assertTrue(overflow.toString().contains("Unverified evidence"));
    }

    @Test
    void completeWorkflowUsesOnlyLoopbackModelAndBoundedCitedSource() throws Exception {
        Path root = project();
        Files.writeString(root.resolve("src/Login.java"),
            "class Login {\n  void login() { new AuthService().authenticate(); }\n}\n");
        Files.writeString(root.resolve("src/AuthService.java"),
            "class AuthService {\n  void authenticate() {}\n}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> prompt = new AtomicReference<>();
        server.createContext("/api/tags", exchange -> {
            byte[] body = ("{\"models\":[{\"name\":\"small:latest\",\"size\":1000,"
                + "\"details\":{\"format\":\"gguf\"}}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.createContext("/api/chat", exchange -> {
            prompt.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String answer = "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:1-3\"]},"
                + "{\"kind\":\"confirmed\",\"text\":\"class AuthService {\","
                + "\"citations\":[\"src/AuthService.java:1-3\"]}]}";
            byte[] body = new ObjectMapper().writeValueAsBytes(Map.of("done", true, "model", "small:latest",
                "message", Map.of("role", "assistant", "content", answer)));
            exchange.sendResponseHeaders(200, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.start();
        try {
            LocalInference inference = new OllamaClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                Duration.ofSeconds(2), Duration.ofSeconds(3));
            StringWriter out = new StringWriter();
            StringWriter err = new StringWriter();
            assertEquals(0, cli(service(inference), out, err)
                .execute("ask", "--project", root.toString(), "How do Login and AuthService handle login?"), err.toString());
            assertTrue(prompt.get().contains("src/Login.java:1-3"));
            assertTrue(prompt.get().contains("src/AuthService.java:1-3"));
            JsonNode request = new ObjectMapper().readTree(prompt.get());
            assertEquals("small", request.path("model").stringValue());
            assertEquals("object", request.path("format").path("type").stringValue());
            JsonNode statement = request.path("format").path("properties").path("statements").path("items");
            assertEquals(5, request.path("format").path("properties").path("statements").path("maxItems").intValue());
            assertEquals(2, statement.path("properties").path("citations").path("maxItems").intValue());
            assertTrue(statement.path("properties").path("citations").path("items").path("enum").toString()
                .contains("E1"));
            assertEquals(0, request.path("options").path("temperature").intValue());
            assertTrue(prompt.get().getBytes(StandardCharsets.UTF_8).length < 10000);
            assertTrue(out.toString().contains("Confirmed source: class Login { [src/Login.java:1-3]"));
            assertTrue(out.toString().contains("Confirmed source: class AuthService { [src/AuthService.java:1-3]"));

            StringWriter replOutput = new StringWriter();
            InteractiveRepl repl = new InteractiveRepl(
                new StringReader("How do Login and AuthService handle login?\n/exit\n"),
                new PrintWriter(replOutput), new PrintWriter(new StringWriter()), root,
                new CodeIndexService(), new ProjectDiscoveryService(), service(inference),
                new DoctorCommand(inference, () -> true, () -> "small"), false);
            assertEquals(0, repl.run());
            assertTrue(replOutput.toString().contains("Chat model small: installed"));
            assertTrue(replOutput.toString().contains("src/AuthService.java:1-3"));
            assertEquals("small", new ObjectMapper().readTree(prompt.get()).path("model").stringValue());

            Files.writeString(root.resolve("src/AuthService.java"), "class AuthService { void changed() {} }\n");
            StringWriter staleOutput = new StringWriter();
            assertEquals(0, cli(service(inference), staleOutput, new StringWriter())
                .execute("ask", "--project", root.toString(), "How do Login and AuthService handle login?"));
            JsonNode lastRequest = new ObjectMapper().readTree(prompt.get());
            String evidence = lastRequest.path("messages").get(1).path("content").stringValue();
            assertFalse(evidence.contains("src/AuthService.java:1-3"));
            assertFalse(staleOutput.toString().contains("Confirmed source: class AuthService"));
            assertTrue(staleOutput.toString().contains("1 statement could not be verified and was left out."));
        } finally {
            server.stop(0);
        }
    }

    private Path project() throws Exception {
        Path root = tempDir.resolve("project");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Login.java"), "class Login {\n  void login() {}\n}\n");
        return root;
    }

    private QuestionAnswerer service(LocalInference inference) {
        return new GroundedAnswerService(new IndexEvidenceRetriever(new CodeIndexService()), inference, () -> "small");
    }

    private CommandLine cli(QuestionAnswerer answerer, StringWriter out, StringWriter err) {
        CommandLine root = new CommandLine(new ExplainItCli());
        root.addSubcommand("ask", new AskCommand(answerer));
        root.setOut(new PrintWriter(out));
        root.setErr(new PrintWriter(err));
        return root;
    }
}
