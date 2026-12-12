package io.explainit.indexing;

import com.sun.net.httpserver.HttpServer;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaEmbeddingClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingGenerationServiceTest {
    @TempDir Path root;

    @Test
    void mockOllamaGeneratesAndPersistsAcrossRepeatedRuns() throws Exception {
        project();
        String id = index();
        AtomicInteger requests = new AtomicInteger();
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tags", exchange -> {
            byte[] data = mapper.writeValueAsBytes(Map.of("models", List.of(Map.of(
                "name", "nomic-embed-text:latest", "size", 1000, "digest", "a".repeat(64),
                "details", Map.of("format", "gguf")))));
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.createContext("/api/embed", exchange -> {
            requests.incrementAndGet();
            var body = mapper.readTree(exchange.getRequestBody());
            assertFalse(body.path("truncate").booleanValue());
            var vectors = new ArrayList<List<Float>>();
            body.path("input").forEach(input -> {
                assertTrue(input.stringValue().startsWith("search_document: File: "));
                vectors.add(List.of(0.1f, 0.2f, 0.3f));
            });
            byte[] data = mapper.writeValueAsBytes(Map.of("model", "nomic-embed-text", "embeddings", vectors));
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.start();
        try {
            LocalEmbedding client = new OllamaEmbeddingClient(new EmbeddingConfiguration("nomic-embed-text", 3),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                Duration.ofSeconds(2), Duration.ofSeconds(2));
            EmbeddingGenerationService service = new EmbeddingGenerationService(
                new EmbeddingStore(), new SourceChunker(), client);
            SemanticIndexer.Progress first = service.index(root, id, ignored -> { });
            assertTrue(first.generated() >= 2);
            int calls = requests.get();
            SemanticIndexer.Progress second = service.index(root, id, ignored -> { });
            assertEquals(0, second.generated());
            assertEquals(first.generated(), second.reused());
            assertEquals(calls, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void generatesReusesInvalidatesAndRemovesDeletedChunks() throws Exception {
        project();
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        String id = index();
        List<SemanticIndexer.Progress> progress = new ArrayList<>();
        SemanticIndexer.Progress first = service.index(root, id, progress::add);
        assertTrue(first.generated() >= 2);
        assertEquals(0, first.reused());
        assertTrue(progress.size() >= 2);
        int requests = client.requests;
        id = index();
        SemanticIndexer.Progress unchanged = service.index(root, id, ignored -> { });
        assertEquals(0, unchanged.generated());
        assertEquals(first.chunks(), unchanged.reused());
        assertEquals(requests, client.requests);
        Files.writeString(root.resolve("src/A.java"), "class A { void changed() {} }\n");
        id = index();
        SemanticIndexer.Progress changed = service.index(root, id, ignored -> { });
        assertTrue(changed.generated() > 0);
        assertTrue(changed.reused() > 0);
        Files.delete(root.resolve("src/B.java"));
        id = index();
        SemanticIndexer.Progress deleted = service.index(root, id, ignored -> { });
        assertEquals(0, deleted.generated());
        assertTrue(deleted.reused() > 0);
        EmbeddingStore.Snapshot snapshot = store.snapshot(root, id);
        assertEquals(deleted.chunks(), store.loadReusable(root, snapshot, client.model(), SourceChunker.VERSION).size());
        client.digest = "b".repeat(64);
        SemanticIndexer.Progress newModel = service.index(root, id, ignored -> { });
        assertEquals(0, newModel.reused());
        assertEquals(newModel.chunks(), newModel.generated());
    }

    @Test
    void embedsOnlySupportedSourceWhenAssetsAreSkipped() throws Exception {
        project();
        Files.write(root.resolve("src/picture.webp"), new byte[] {(byte) 0xff, 0});
        Files.writeString(root.resolve("src/Page.astro"), "<main>Do not embed this</main>");
        String id = index();
        FakeEmbedding client = new FakeEmbedding();
        SemanticIndexer.Progress progress = new EmbeddingGenerationService(
            new EmbeddingStore(), new SourceChunker(), client).index(root, id, ignored -> { });
        assertTrue(progress.generated() > 0);
        assertTrue(client.inputs.stream().allMatch(text ->
            text.contains("File: src/A.java") || text.contains("File: src/B.java")));
        assertTrue(client.inputs.stream().noneMatch(text -> text.contains("Do not embed this")));
    }

    @Test
    void batchesRequestsAndPreservesPreviousGenerationAfterLaterBatchFails() throws Exception {
        project();
        StringBuilder text = new StringBuilder("class Many {\n");
        for (int i = 0; i < 40; i++) text.append("  void method").append(i).append("() {}\n");
        text.append("}\n");
        Files.writeString(root.resolve("src/A.java"), text);
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        String id = index();
        SemanticIndexer.Progress first = service.index(root, id, ignored -> { });
        assertTrue(first.chunks() > 16);
        assertTrue(client.requests > 1);
        EmbeddingStore.Snapshot snapshot = store.snapshot(root, id);
        List<EmbeddingStore.Embedding> previous = store.loadReusable(root, snapshot, client.model(), SourceChunker.VERSION);
        client.digest = "b".repeat(64);
        client.failAt = client.requests + 2;
        assertThrows(InferenceException.class, () -> service.index(root, id, ignored -> { }));
        client.digest = "a".repeat(64);
        assertEquals(previous, store.loadReusable(root, snapshot, client.model(), SourceChunker.VERSION));
    }

    @Test
    void renamedFileIsRegeneratedAndItsOldChunksAreRemoved() throws Exception {
        project();
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        String id = index();
        service.index(root, id, ignored -> { });
        String oldFileId = store.snapshot(root, id).project().getFiles().stream()
            .filter(file -> file.getRelativePath().equals("src/A.java"))
            .findFirst().orElseThrow().getId();
        Files.move(root.resolve("src/A.java"), root.resolve("src/Renamed.java"));
        id = index();
        SemanticIndexer.Progress result = service.index(root, id, ignored -> { });
        assertTrue(result.generated() > 0);
        assertTrue(result.reused() > 0);
        var stored = store.loadReusable(root, store.snapshot(root, id), client.model(), SourceChunker.VERSION);
        assertEquals(result.chunks(), stored.size());
        assertTrue(stored.stream().noneMatch(entry -> entry.chunk().fileId().equals(oldFileId)));
    }

    @Test
    void failedOrInterruptedBatchesPreservePreviousGeneration() throws Exception {
        project();
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        String id = index();
        service.index(root, id, ignored -> { });
        EmbeddingStore.Snapshot before = store.snapshot(root, id);
        List<EmbeddingStore.Embedding> original = store.loadReusable(root, before, client.model(), SourceChunker.VERSION);
        client.digest = "b".repeat(64);
        client.failure = true;
        assertThrows(InferenceException.class, () -> service.index(root, id, ignored -> { }));
        client.digest = "a".repeat(64);
        client.failure = false;
        assertEquals(original, store.loadReusable(root, before, client.model(), SourceChunker.VERSION));
        client.digest = "b".repeat(64);
        client.interrupt = true;
        assertThrows(InterruptedException.class, () -> service.index(root, id, ignored -> { }));
        client.digest = "a".repeat(64);
        assertEquals(original, store.loadReusable(root, before, client.model(), SourceChunker.VERSION));
    }

    @Test
    void refusesToPublishIfSourceChangesOrModelIdentityChanges() throws Exception {
        project();
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingGenerationService service = new EmbeddingGenerationService(
            new EmbeddingStore(), new SourceChunker(), client);
        String id = index();
        client.changeIdentity = true;
        assertThrows(IOException.class, () -> service.index(root, id, ignored -> { }));
        client.changeIdentity = false;
        client.digest = "a".repeat(64);
        Files.writeString(root.resolve("src/A.java"), "class Changed {}\n");
        assertThrows(IOException.class, () -> service.index(root, id, ignored -> { }));
    }

    @Test
    void nestedProjectsUseTheirOwnSnapshotsEvenAfterDirectIndexing() throws Exception {
        Path one = root.resolve("one");
        Path two = root.resolve("two");
        for (Path project : List.of(one, two)) {
            Files.createDirectories(project);
            Files.writeString(project.resolve("pom.xml"), "<project/>");
            Files.writeString(project.resolve("App.java"), "class App {}\n");
        }
        CodeIndexResult portfolio = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, portfolio.getStatus());
        IndexedProject first = portfolio.getProjects().stream()
            .filter(project -> project.getRelativePath().equals("one")).findFirst().orElseThrow();
        IndexedProject second = portfolio.getProjects().stream()
            .filter(project -> project.getRelativePath().equals("two")).findFirst().orElseThrow();
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(one).getStatus());
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        assertTrue(service.index(one, first.getId(), ignored -> { }).generated() > 0);
        assertTrue(service.index(two, second.getId(), ignored -> { }).generated() > 0);
        var savedFirst = store.loadReusable(one, store.snapshot(one, first.getId()), client.model(), SourceChunker.VERSION);
        var savedSecond = store.loadReusable(two, store.snapshot(two, second.getId()), client.model(), SourceChunker.VERSION);
        assertTrue(savedFirst.stream().allMatch(value -> first.getFiles().stream()
            .anyMatch(file -> file.getId().equals(value.chunk().fileId()))));
        assertTrue(savedSecond.stream().noneMatch(value -> first.getFiles().stream()
            .anyMatch(file -> file.getId().equals(value.chunk().fileId()))));
    }

    @Test
    void interruptionBeforeChunkingLeavesPreviousGenerationUntouched() throws Exception {
        project();
        String id = index();
        FakeEmbedding client = new FakeEmbedding();
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        service.index(root, id, ignored -> { });
        EmbeddingStore.Snapshot snapshot = store.snapshot(root, id);
        var original = store.loadReusable(root, snapshot, client.model(), SourceChunker.VERSION);
        try {
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, () -> service.index(root, id, ignored -> { }));
        } finally {
            Thread.interrupted();
        }
        assertEquals(original, store.loadReusable(root, snapshot, client.model(), SourceChunker.VERSION));
    }

    private void project() throws IOException {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/A.java"), "class A { void run() {} }\n");
        Files.writeString(root.resolve("src/B.java"), "class B { void run() {} }\n");
    }

    private String index() {
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus());
        return result.getProjects().stream().filter(project -> !project.getFiles().isEmpty())
            .findFirst().orElseThrow().getId();
    }

    private static final class FakeEmbedding implements LocalEmbedding {
        String digest = "a".repeat(64);
        int requests;
        boolean failure;
        boolean interrupt;
        boolean changeIdentity;
        int failAt = -1;
        final List<String> inputs = new ArrayList<>();

        @Override
        public Identity identity() {
            return new Identity("nomic-embed-text", digest, 3);
        }

        EmbeddingStore.Model model() {
            return new EmbeddingStore.Model("nomic-embed-text", digest, 3);
        }

        @Override
        public Result embed(Purpose purpose, List<String> texts) throws InferenceException, InterruptedException {
            requests++;
            inputs.addAll(texts);
            assertEquals(Purpose.DOCUMENT, purpose);
            assertTrue(texts.size() <= 16);
            assertTrue(texts.stream().mapToInt(text ->
                (Purpose.DOCUMENT.prefix() + text).getBytes(StandardCharsets.UTF_8).length).sum()
                <= OllamaEmbeddingClient.MAX_BATCH_BYTES);
            if (interrupt) throw new InterruptedException("test");
            if (failure || requests == failAt) {
                throw new InferenceException(InferenceException.Reason.UNAVAILABLE, "test failure");
            }
            String usedDigest = digest;
            if (changeIdentity) digest = "b".repeat(64);
            return new Result("nomic-embed-text", usedDigest, 3,
                texts.stream().map(text -> List.of((float) text.length(), 1f, 2f)).toList());
        }
    }
}
