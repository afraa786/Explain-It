package io.explainit.qa;

import com.sun.net.httpserver.HttpServer;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.EmbeddingGenerationService;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.indexing.SourceChunker;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.LocalInference;
import io.explainit.inference.OllamaEmbeddingClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HybridEvidenceRetrieverTest {
    @TempDir Path temp;

    @Test
    void retrievesSemanticOnlyEvidenceAndValidatesCitationsWithMockOllama() throws Exception {
        Path root = project("first");
        AtomicReference<String> query = new AtomicReference<>();
        AtomicBoolean installed = new AtomicBoolean(true);
        HttpServer server = mockServer(query, installed);
        try {
            OllamaEmbeddingClient client = client(server);
            index(root, client);
            EvidenceRetriever lexical = new IndexEvidenceRetriever(new CodeIndexService());
            assertTrue(lexical.retrieve(root, "celestial ballet").snippets().isEmpty());
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(lexical, new EmbeddingStore(), () -> client);
            EvidenceRetriever.Result result = hybrid.retrieve(root, "celestial ballet");
            assertEquals("search_query: celestial ballet", query.get());
            assertEquals("src/A.java:1-1", result.snippets().get(0).citation());
            assertTrue(result.snippets().get(0).content().contains("class A"));
            assertTrue(result.warnings().stream().noneMatch(value -> value.contains("unavailable")));
            LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
            when(inference.completeJson(eq("chat"), anyList())).thenReturn(
                "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                    + "\"text\":\"class A { void openGate() {} }\","
                    + "\"citations\":[\"src/A.java:1-1\"]}]}");
            QuestionAnswerer.Answer answer = new GroundedAnswerService(hybrid, inference, () -> "chat")
                .answer(root, "celestial ballet");
            assertEquals(QuestionAnswerer.Status.ANSWERED, answer.status());
            assertTrue(answer.text().contains("src/A.java:1-1"));
            when(inference.completeJson(eq("chat"), anyList())).thenReturn(
                "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
                    + "\"text\":\"This may open an entry.\",\"citations\":[\"src/A.java:1-99\"]}]}");
            assertEquals(QuestionAnswerer.Status.REJECTED,
                new GroundedAnswerService(hybrid, inference, () -> "chat").answer(root, "celestial ballet").status());
            Files.writeString(root.resolve("src/A.java"), "class A { void modified() {} }\n");
            EvidenceRetriever.Result stale = hybrid.retrieve(root, "celestial ballet");
            assertTrue(stale.snippets().isEmpty());
            assertTrue(stale.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
            installed.set(false);
            EvidenceRetriever.Result missing = hybrid.retrieve(root, "openGate");
            assertTrue(missing.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void missingOrIncompleteGenerationAndStoppedOllamaFallBackToLexical() throws Exception {
        Path root = project("fallback");
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = mockServer(query, new AtomicBoolean(true));
        OllamaEmbeddingClient client = client(server);
        try {
            CodeIndexService index = new CodeIndexService();
            assertEquals(CodeIndexStatus.COMPLETE, index.index(root).getStatus());
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
                new IndexEvidenceRetriever(index), new EmbeddingStore(), () -> client);
            var absent = hybrid.retrieve(root, "openGate");
            assertFalse(absent.snippets().isEmpty());
            assertTrue(absent.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
            index(root, client);
            assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
            var oldGeneration = hybrid.retrieve(root, "openGate");
            assertFalse(oldGeneration.snippets().isEmpty());
            assertTrue(oldGeneration.warnings().stream()
                .anyMatch(value -> value.contains("Semantic retrieval unavailable")));
            index(root, client);
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve(".explainit").resolve("code-index.sqlite"));
                 var statement = db.createStatement()) {
                statement.executeUpdate("DELETE FROM embeddings WHERE rowid IN (SELECT rowid FROM embeddings LIMIT 1)");
            }
            var incomplete = hybrid.retrieve(root, "openGate");
            assertFalse(incomplete.snippets().isEmpty());
            assertTrue(incomplete.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
            server.stop(0);
            var stopped = hybrid.retrieve(root, "openGate");
            assertFalse(stopped.snippets().isEmpty());
            assertTrue(stopped.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void statusChecksPublishedIndexAndConfiguredModelBeforeAnyQuery() throws Exception {
        Path root = project("status");
        AtomicReference<String> query = new AtomicReference<>();
        AtomicBoolean installed = new AtomicBoolean(true);
        HttpServer server = mockServer(query, installed);
        try {
            OllamaEmbeddingClient client = client(server);
            index(root, client);
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
                new IndexEvidenceRetriever(new CodeIndexService()), new EmbeddingStore(), () -> client);
            String ready = hybrid.status(root);
            assertTrue(ready.contains("Semantic index: available (custom-local)"), ready);
            assertTrue(ready.contains("Embedding model: available (custom-local)"), ready);
            assertTrue(ready.contains("Semantic retrieval: available (query not tested)"), ready);
            assertNull(query.get());
            installed.set(false);
            String missing = hybrid.status(root);
            assertTrue(missing.contains("Semantic index: available (custom-local)"), missing);
            assertTrue(missing.contains("Embedding model: unavailable"), missing);
            assertTrue(missing.contains("Semantic retrieval: unavailable; using lexical fallback"), missing);
            installed.set(true);
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve(".explainit").resolve("code-index.sqlite"));
                 var statement = db.createStatement()) {
                statement.executeUpdate("DELETE FROM embeddings WHERE rowid IN (SELECT rowid FROM embeddings LIMIT 1)");
            }
            String incomplete = hybrid.status(root);
            assertTrue(incomplete.contains("Semantic index: unavailable"), incomplete);
            assertTrue(incomplete.contains("Embedding model: available"), incomplete);
            assertTrue(incomplete.contains("Semantic retrieval: unavailable; using lexical fallback"), incomplete);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void oversizedProjectReportsLimitAndRetainsLexicalSearch() throws Exception {
        Path root = project("oversized");
        for (int i = 0; i < 127; i++) {
            Files.writeString(root.resolve("src/Extra" + i + ".java"), "class Extra" + i + " {}\n");
        }
        CodeIndexService index = new CodeIndexService();
        assertEquals(CodeIndexStatus.COMPLETE, index.index(root).getStatus());
        LocalEmbedding client = mock(LocalEmbedding.class);
        when(client.identity()).thenReturn(new LocalEmbedding.Identity("custom-local", "a".repeat(64), 2));
        HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
            new IndexEvidenceRetriever(index),
            new EmbeddingStore(java.util.Map.of("EXPLAINIT_SEMANTIC_MAX_FILES", "128")), () -> client);
        String status = hybrid.status(root);
        assertTrue(status.contains("Semantic retrieval exceeds the local project size limit"), status);
        assertTrue(status.contains("Semantic retrieval: unavailable; using lexical fallback"), status);
        var result = hybrid.retrieve(root, "openGate");
        assertTrue(result.snippets().stream().anyMatch(snippet -> snippet.content().contains("openGate")));
        assertTrue(result.warnings().stream().anyMatch(value -> value.contains("local project size limit")));
        HybridEvidenceRetriever defaultLimit = new HybridEvidenceRetriever(
            new IndexEvidenceRetriever(index), new EmbeddingStore(java.util.Map.of()), () -> client);
        assertFalse(defaultLimit.status(root).contains("local project size limit"));
        HybridEvidenceRetriever invalidLimit = new HybridEvidenceRetriever(
            new IndexEvidenceRetriever(index),
            new EmbeddingStore(java.util.Map.of("EXPLAINIT_SEMANTIC_MAX_FILES", "bad")), () -> client);
        assertTrue(invalidLimit.status(root).contains("must be a positive integer"));
    }

    @Test
    void semanticResultsAreProjectScopedAndRejectDeletedOrRenamedFiles() throws Exception {
        Path one = project("one");
        Path two = project("two");
        Files.writeString(two.resolve("src/A.java"), "class A { void other() {} }\n");
        HttpServer server = mockServer(new AtomicReference<>(), new AtomicBoolean(true));
        try {
            OllamaEmbeddingClient client = client(server);
            index(one, client);
            index(two, client);
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
                new IndexEvidenceRetriever(new CodeIndexService()), new EmbeddingStore(), () -> client);
            var first = hybrid.retrieve(one, "celestial ballet");
            assertTrue(first.snippets().stream().anyMatch(s -> s.content().contains("openGate")));
            assertTrue(first.snippets().stream().noneMatch(s -> s.content().contains("other")));
            Files.move(one.resolve("src/A.java"), one.resolve("src/Renamed.java"));
            var renamed = hybrid.retrieve(one, "celestial ballet");
            assertTrue(renamed.snippets().isEmpty());
            assertTrue(renamed.warnings().stream().anyMatch(s -> s.contains("unavailable")));
            Files.delete(two.resolve("src/A.java"));
            assertTrue(hybrid.retrieve(two, "celestial ballet").snippets().isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void invalidQueryVectorOrModelFallsBackToLexicalEvidence() throws Exception {
        Path root = project("invalid-query");
        HttpServer server = mockServer(new AtomicReference<>(), new AtomicBoolean(true));
        try {
            index(root, client(server));
            LocalEmbedding fake = mock(LocalEmbedding.class);
            when(fake.identity()).thenReturn(new LocalEmbedding.Identity("custom-local", "a".repeat(64), 2));
            when(fake.embed(eq(LocalEmbedding.Purpose.QUERY), anyString()))
                .thenReturn(new LocalEmbedding.Result("different", "a".repeat(64), 2, List.of(List.of(1f, 0f))))
                .thenReturn(new LocalEmbedding.Result("custom-local", "a".repeat(64), 2,
                    List.of(List.of(Float.NaN, 0f))))
                .thenReturn(new LocalEmbedding.Result("custom-local", "a".repeat(64), 2, List.of(List.of(1f))));
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
                new IndexEvidenceRetriever(new CodeIndexService()), new EmbeddingStore(), () -> fake);
            for (int i = 0; i < 3; i++) {
                var result = hybrid.retrieve(root, "openGate");
                assertFalse(result.snippets().isEmpty());
                assertTrue(result.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sourceChangedDuringQueryIsNeverReturnedAsEvidence() throws Exception {
        Path root = project("changed-during-query");
        HttpServer server = mockServer(new AtomicReference<>(), new AtomicBoolean(true));
        try {
            index(root, client(server));
            LocalEmbedding fake = mock(LocalEmbedding.class);
            when(fake.identity()).thenReturn(new LocalEmbedding.Identity("custom-local", "a".repeat(64), 2));
            when(fake.embed(eq(LocalEmbedding.Purpose.QUERY), anyString())).thenAnswer(invocation -> {
                Files.writeString(root.resolve("src/A.java"), "class A { void changed() {} }\n");
                return new LocalEmbedding.Result("custom-local", "a".repeat(64), 2, List.of(List.of(1f, 0f)));
            });
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(
                new IndexEvidenceRetriever(new CodeIndexService()), new EmbeddingStore(), () -> fake);
            var result = hybrid.retrieve(root, "celestial ballet");
            assertTrue(result.snippets().isEmpty());
            assertTrue(result.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sourceChangedAfterSemanticScoringIsRejectedBeforeAnswering() throws Exception {
        Path root = project("changed-after-scoring");
        HttpServer server = mockServer(new AtomicReference<>(), new AtomicBoolean(true));
        try {
            OllamaEmbeddingClient client = client(server);
            index(root, client);
            EvidenceRetriever lexical = new IndexEvidenceRetriever(new CodeIndexService());
            AtomicInteger calls = new AtomicInteger();
            EvidenceRetriever changing = (directory, question) -> {
                var result = lexical.retrieve(directory, question);
                if (calls.incrementAndGet() == 2) {
                    Files.writeString(root.resolve("src/A.java"), "class A { void changed() {} }\n");
                }
                return result;
            };
            HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(changing, new EmbeddingStore(), () -> client);
            var result = hybrid.retrieve(root, "celestial ballet");
            assertTrue(result.snippets().isEmpty());
            assertTrue(result.warnings().stream().anyMatch(value -> value.contains("Semantic retrieval unavailable")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cosineAndFusionAreBoundedDeterministicAndDeduplicateOverlaps() throws Exception {
        assertEquals(1.0, HybridEvidenceRetriever.cosine(List.of(1f, 0f), List.of(2f, 0f), 2), 1e-6);
        assertEquals(0.0, HybridEvidenceRetriever.cosine(List.of(1f, 0f), List.of(0f, 1f), 2), 1e-6);
        assertThrows(IOException.class, () -> HybridEvidenceRetriever.cosine(List.of(1f), List.of(1f, 2f), 2));
        assertThrows(IOException.class, () -> HybridEvidenceRetriever.cosine(List.of(Float.NaN), List.of(1f), 1));
        assertThrows(IOException.class, () -> HybridEvidenceRetriever.cosine(List.of(0f), List.of(1f), 1));
        var a = new EvidenceRetriever.Snippet("a.java", 1, 3, "a");
        var overlap = new EvidenceRetriever.Snippet("a.java", 2, 4, "overlap");
        var b = new EvidenceRetriever.Snippet("b.java", 1, 1, "b");
        var c = new EvidenceRetriever.Snippet("c.java", 1, 1, "c");
        var fused = HybridEvidenceRetriever.fuse(List.of(a, b), List.of(b, overlap, c));
        assertEquals(List.of(a, b, c), fused);
        assertEquals(List.of(b, a, c),
            HybridEvidenceRetriever.fuse(List.of(a, b), List.of(b, c, overlap)));
        assertEquals(List.of(a, b), HybridEvidenceRetriever.fuse(List.of(b), List.of(a)));
        List<EvidenceRetriever.Snippet> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(new EvidenceRetriever.Snippet("f" + i, 1, 1, "x"));
        assertEquals(6, HybridEvidenceRetriever.fuse(many, List.of()).size());
    }

    private Path project(String name) throws IOException {
        Path root = temp.resolve(name);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/A.java"), "class A { void openGate() {} }\n");
        Files.writeString(root.resolve("src/B.java"), "class B { void arrange() {} }\n");
        return root;
    }

    private void index(Path root, OllamaEmbeddingClient client) throws Exception {
        var indexed = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, indexed.getStatus());
        String id = indexed.getProjects().stream().filter(p -> !p.getFiles().isEmpty()).findFirst().orElseThrow().getId();
        new EmbeddingGenerationService(new EmbeddingStore(), new SourceChunker(), client)
            .index(root, id, ignored -> { });
    }

    private OllamaEmbeddingClient client(HttpServer server) {
        return new OllamaEmbeddingClient(new EmbeddingConfiguration("custom-local", 2),
            URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
            Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    private HttpServer mockServer(AtomicReference<String> query, AtomicBoolean installed) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tags", exchange -> {
            var models = installed.get() ? List.of(Map.of("name", "custom-local:latest", "size", 1,
                "digest", "a".repeat(64), "details", Map.of("format", "gguf"))) : List.of();
            byte[] data = mapper.writeValueAsBytes(Map.of("models", models));
            exchange.sendResponseHeaders(200, data.length);
            try (var out = exchange.getResponseBody()) { out.write(data); }
        });
        server.createContext("/api/embed", exchange -> {
            var body = mapper.readTree(exchange.getRequestBody());
            assertEquals("custom-local", body.path("model").stringValue());
            List<List<Integer>> vectors = new ArrayList<>();
            body.path("input").forEach(input -> {
                String value = input.stringValue();
                if (value.startsWith("search_query: ")) query.set(value);
                vectors.add(value.startsWith("search_query: ") || value.contains("File: src/A.java")
                    ? List.of(1, 0) : List.of(0, 1));
            });
            byte[] data = mapper.writeValueAsBytes(Map.of("model", "custom-local", "embeddings", vectors));
            exchange.sendResponseHeaders(200, data.length);
            try (var out = exchange.getResponseBody()) { out.write(data); }
        });
        server.start();
        return server;
    }
}
