package io.explainit.cli;

import com.sun.net.httpserver.HttpServer;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.inference.OllamaClient;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AskCommandTest {
    @TempDir Path tempDir;

    @Test
    void asksUsingPersistedIndexAndReportsCitedAnswer() throws Exception {
        Path root = project();
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        LocalInference inference = mock(LocalInference.class);
        when(inference.complete(eq("small"), anyList())).thenReturn(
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
    void missingIndexAndInferenceFailureHaveActionableErrors() throws Exception {
        Path root = project();
        LocalInference inference = mock(LocalInference.class);
        StringWriter missing = new StringWriter();
        assertEquals(1, cli(service(inference), new StringWriter(), missing)
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(missing.toString().contains("index <project-directory>"));
        verifyNoInteractions(inference);
        new CodeIndexService().index(root);
        when(inference.complete(eq("small"), anyList()))
            .thenThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "not running"));
        StringWriter failure = new StringWriter();
        assertEquals(1, cli(service(inference), new StringWriter(), failure)
            .execute("ask", "--project", root.toString(), "login"));
        assertTrue(failure.toString().contains("doctor"));
        assertTrue(failure.toString().contains("not running"));
    }

    @Test
    void completeWorkflowUsesOnlyLoopbackModelAndBoundedCitedSource() throws Exception {
        Path root = project();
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
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:1-3\"]}]}";
            byte[] body = new ObjectMapper().writeValueAsBytes(Map.of("done", true,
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
                .execute("ask", "--project", root.toString(), "login"), err.toString());
            assertTrue(prompt.get().contains("src/Login.java:1-3"));
            assertTrue(prompt.get().contains("void login()"));
            assertTrue(out.toString().contains("Confirmed source: class Login { [src/Login.java:1-3]"));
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
