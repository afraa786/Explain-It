package io.explainit.controller;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.IndexedProject;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.OllamaClient;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/dashboard")
public final class DashboardController {
    private final String project;
    private final String token;
    private final Supplier<QuestionAnswerer> answerer;

    @Autowired
    public DashboardController(@Value("${EXPLAINIT_DASHBOARD_PROJECT:}") String project,
                               @Value("${EXPLAINIT_DASHBOARD_TOKEN:}") String token) {
        this(project, token, () -> new GroundedAnswerService(
            HybridEvidenceRetriever.create(new CodeIndexService()), new OllamaClient(),
            () -> LocalInferenceConfiguration.fromEnvironment().model()));
    }

    DashboardController(String project, String token, Supplier<QuestionAnswerer> answerer) {
        this.project = project;
        this.token = token;
        this.answerer = answerer;
    }

    public record Query(String question) { }
    public record FileView(String path, String language, String status) { }
    public record Edge(String source, String target, String type) { }

    private boolean authorized(HttpServletRequest request) {
        if (project.isBlank() || token.length() < 32 || token.length() > 512) return false;
        String header = request.getHeader("Authorization");
        if (header == null || header.length() > 520 || !header.startsWith("Bearer ")) return false;
        try {
            if (!InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) return false;
        } catch (IOException e) {
            return false;
        }
        String host = request.getServerName();
        if (!"localhost".equalsIgnoreCase(host) && !"127.0.0.1".equals(host)
            && !"::1".equals(host) && !"[::1]".equals(host)) return false;
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
            header.substring(7).getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<?> denied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
            .body(Map.of("error", "Dashboard unavailable or access denied. Check local configuration and token."));
    }

    @GetMapping("/snapshot")
    public ResponseEntity<?> snapshot(HttpServletRequest request) {
        if (!authorized(request)) return denied();
        try {
            IndexedProject index = new CodeIndexService().restoreProject(Path.of(project)).orElse(null);
            if (index == null) return failure(HttpStatus.NOT_FOUND, "No complete index. Run explainit index for this project.");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "name", index.getName(), "status", index.getStatus().name(),
                "ecosystem", index.getEcosystem().name(), "fileCount", index.getFiles().size(),
                "symbolCount", index.getSymbols().size(), "relationshipCount", index.getRelationships().size(),
                "languages", index.getFiles().stream().map(file -> file.getLanguage().name()).distinct().sorted().toList(),
                "files", index.getFiles().stream().limit(500)
                    .map(file -> new FileView(file.getRelativePath(), file.getLanguage().name(), file.getStatus().name())).toList(),
                "relationships", index.getRelationships().stream().limit(100)
                    .map(edge -> new Edge(edge.getSourceQualifiedName(), edge.getTargetQualifiedName(), edge.getType().name())).toList()
            ));
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return failure(HttpStatus.SERVICE_UNAVAILABLE, "Could not read the project index.");
        }
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(HttpServletRequest request) {
        if (!authorized(request)) return denied();
        try {
            Query query = readQuery(request);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new IndexEvidenceRetriever(new CodeIndexService()).retrieve(Path.of(project), query.question()));
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return failure(HttpStatus.BAD_REQUEST, "Search failed. Check the question and project index.");
        }
    }

    @PostMapping("/ask")
    public ResponseEntity<?> ask(HttpServletRequest request) {
        if (!authorized(request)) return denied();
        try {
            Query query = readQuery(request);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(answerer.get().answer(Path.of(project), query.question(), List.of()));
        } catch (InferenceException e) {
            return failure(HttpStatus.SERVICE_UNAVAILABLE, "Local inference unavailable: " + e.getMessage());
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return failure(HttpStatus.BAD_REQUEST, "Question failed. Check the question, project index, and local model.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(HttpStatus.SERVICE_UNAVAILABLE, "Question was interrupted.");
        }
    }

    private ResponseEntity<?> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", message));
    }

    private Query readQuery(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(8193);
        if (body.length > 8192) throw new IllegalArgumentException("Request too large.");
        Query query;
        try {
            query = new ObjectMapper().readValue(body, Query.class);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalArgumentException("Invalid JSON.", e);
        }
        if (query == null || query.question() == null || query.question().isBlank()
            || query.question().length() > 2000) throw new IllegalArgumentException("Invalid question.");
        return query;
    }
}
