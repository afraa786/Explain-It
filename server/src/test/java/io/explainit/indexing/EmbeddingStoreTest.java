package io.explainit.indexing;

import com.sun.net.httpserver.HttpServer;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaEmbeddingClient;
import io.explainit.util.FileTraversalPolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmbeddingStoreTest {
    @TempDir Path temp;
    private final EmbeddingStore store = new EmbeddingStore();
    private final EmbeddingStore.Model model = new EmbeddingStore.Model("nomic-embed-text", "a".repeat(64), 2);

    @Test
    void mockOllamaVectorsPersistAcrossStoreInstances() throws Exception {
        Path root = project("mock-workflow");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tags", exchange -> {
            byte[] data = ("{\"models\":[{\"name\":\"nomic-embed-text:latest\",\"size\":100,"
                + "\"digest\":\"" + "a".repeat(64) + "\",\"details\":{\"format\":\"gguf\"}}]}")
                .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.createContext("/api/embed", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(request.contains("search_document: class"));
            byte[] data = "{\"model\":\"nomic-embed-text\",\"embeddings\":[[0.1,0.2],[0.3,0.4]]}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) { output.write(data); }
        });
        server.start();
        try {
            LocalEmbedding client = new OllamaEmbeddingClient(new EmbeddingConfiguration(model.name(), 2),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                Duration.ofSeconds(2), Duration.ofSeconds(2));
            List<EmbeddingStore.Embedding> chunks = entries(snapshot);
            List<String> source = new java.util.ArrayList<>();
            for (EmbeddingStore.Embedding chunk : chunks) {
                IndexedFile file = snapshot.project().getFiles().stream()
                    .filter(value -> value.getId().equals(chunk.chunk().fileId())).findFirst().orElseThrow();
                source.add(VerifiedSource.read(root, file));
            }
            LocalEmbedding.Result result = client.embed(LocalEmbedding.Purpose.DOCUMENT, source);
            List<EmbeddingStore.Embedding> generated = List.of(
                new EmbeddingStore.Embedding(chunks.get(0).chunk(), result.vectors().get(0)),
                new EmbeddingStore.Embedding(chunks.get(1).chunk(), result.vectors().get(1)));
            EmbeddingStore.Model identity = new EmbeddingStore.Model(result.model(), result.digest(), result.dimensions());
            store.publishComplete(root, snapshot, identity, 1, chunks(generated), generated);
            assertEquals(generated, new EmbeddingStore().loadReusable(root, snapshot, identity, 1));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void migratesVersionOneTransactionallyWithoutLosingIndexData() throws Exception {
        Path root = project("migration");
        EmbeddingStore.Snapshot before = store.snapshot(root);
        try (var connection = connect(root); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE embeddings");
            statement.execute("PRAGMA user_version=1");
        }
        EmbeddingStore.Snapshot old = store.snapshot(root);
        assertEquals(before.project().getId(), old.project().getId());
        assertEquals(before.project().getFiles().size(), old.project().getFiles().size());
        assertEquals(before.project().getSymbols().size(), old.project().getSymbols().size());
        assertTrue(store.loadReusable(root, old, model, 1).isEmpty());
        List<EmbeddingStore.Embedding> entries = entries(old);
        store.publishComplete(root, old, model, 1, chunks(entries), entries);
        try (var connection = connect(root); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
        EmbeddingStore.Snapshot migrated = store.snapshot(root);
        assertEquals(before.generation(), migrated.generation());
        assertEquals(before.project().getSymbols().stream().map(IndexedSymbol::getId).toList(),
            migrated.project().getSymbols().stream().map(IndexedSymbol::getId).toList());
        assertEquals(entries, store.loadReusable(root, migrated, model, 1));
    }

    @Test
    void failedMigrationPreservesVersionOneSnapshot() throws Exception {
        Path root = project("migration-failure");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        try (var connection = connect(root); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE embeddings");
            statement.execute("CREATE TABLE embeddings (blocker TEXT)");
            statement.execute("PRAGMA user_version=1");
        }
        List<EmbeddingStore.Embedding> entries = entries(snapshot);
        assertThrows(java.io.IOException.class,
            () -> store.publishComplete(root, snapshot, model, 1, chunks(entries), entries));
        try (var connection = connect(root); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
        assertEquals(snapshot.project().getSymbols().size(), store.snapshot(root).project().getSymbols().size());
    }

    @Test
    void migrationRollsBackWhenSnapshotWriteFailsAfterSchemaCreation() throws Exception {
        Path root = project("migration-rollback");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        try (var connection = connect(root); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE embeddings");
            statement.execute("PRAGMA user_version=1");
        }
        assertThrows(java.io.IOException.class,
            () -> new CodeIndexStore().save(root, snapshot.project(), snapshot.generation() + 1));
        try (var connection = connect(root); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            try (var rows = statement.executeQuery(
                "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='embeddings'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
        assertEquals(snapshot.generation(), store.snapshot(root).generation());
    }

    @Test
    void normalIndexWriteMigratesExistingVersionOneDatabase() throws Exception {
        Path root = project("index-migration");
        EmbeddingStore.Snapshot before = store.snapshot(root);
        try (var connection = connect(root); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE embeddings");
            statement.execute("PRAGMA user_version=1");
        }
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        assertEquals(before.project().getSymbols().size(), store.snapshot(root).project().getSymbols().size());
        try (var connection = connect(root); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
    }

    @Test
    void reusesOnlyMatchingFilesModelAndChunkVersion() throws Exception {
        Path root = project("incremental");
        EmbeddingStore.Snapshot first = store.snapshot(root);
        List<EmbeddingStore.Embedding> initial = entries(first);
        store.publishComplete(root, first, model, 1, chunks(initial), initial);
        assertEquals(initial, new EmbeddingStore().loadReusable(root, first, model, 1));
        assertTrue(store.loadReusable(root, first,
            new EmbeddingStore.Model(model.name(), "b".repeat(64), 2), 1).isEmpty());
        assertTrue(store.loadReusable(root, first,
            new EmbeddingStore.Model("other", model.digest(), 2), 1).isEmpty());
        assertTrue(store.loadReusable(root, first,
            new EmbeddingStore.Model(model.name(), model.digest(), 3), 1).isEmpty());
        assertThrows(java.io.IOException.class, () -> store.loadReusable(root, first,
            new EmbeddingStore.Model(model.name(), null, 2), 1));
        assertTrue(store.loadReusable(root, first, model, 2).isEmpty());
        Files.writeString(root.resolve("src/A.java"), "class A { void changed() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        EmbeddingStore.Snapshot second = store.snapshot(root);
        List<EmbeddingStore.Embedding> reusable = store.loadReusable(root, second, model, 1);
        assertEquals(1, reusable.size());
        String unchangedFileId = first.project().getFiles().stream()
            .filter(file -> file.getRelativePath().equals("src/B.java")).findFirst().orElseThrow().getId();
        assertEquals(unchangedFileId, reusable.get(0).chunk().fileId());
        assertThrows(java.io.IOException.class,
            () -> store.publishComplete(root, first, model, 1, chunks(initial), initial));
        List<EmbeddingStore.Embedding> replacement = entries(second);
        store.publishComplete(root, second, model, 1, chunks(replacement), replacement);
        assertEquals(replacement, store.loadReusable(root, second, model, 1));
        Files.delete(root.resolve("src/B.java"));
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        EmbeddingStore.Snapshot third = store.snapshot(root);
        assertEquals(1, store.loadReusable(root, third, model, 1).size());
    }

    @Test
    void databaseFailureDuringReplacementRollsBackDeletedRows() throws Exception {
        Path root = project("replacement-rollback");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        List<EmbeddingStore.Embedding> initial = entries(snapshot);
        store.publishComplete(root, snapshot, model, 1, chunks(initial), initial);
        try (var connection = connect(root); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_embedding BEFORE INSERT ON embeddings "
                + "BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        }
        assertThrows(java.io.IOException.class,
            () -> store.publishComplete(root, snapshot, model, 1, chunks(initial), initial));
        assertEquals(initial, store.loadReusable(root, snapshot, model, 1));
    }

    @Test
    void interruptionDuringReplacementRollsBackDeletedRows() throws Exception {
        Path root = project("interrupted-replacement");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        List<EmbeddingStore.Embedding> initial = entries(snapshot);
        store.publishComplete(root, snapshot, model, 1, chunks(initial), initial);
        List<EmbeddingStore.Embedding> interrupted = new java.util.AbstractList<>() {
            private int reads;

            @Override
            public EmbeddingStore.Embedding get(int index) {
                if (++reads == initial.size() + 1) Thread.currentThread().interrupt();
                return initial.get(index);
            }

            @Override
            public int size() {
                return initial.size();
            }
        };
        try {
            assertThrows(java.io.IOException.class,
                () -> store.publishComplete(root, snapshot, model, 1, chunks(initial), interrupted));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(initial, store.loadReusable(root, snapshot, model, 1));
    }

    @Test
    void changedChunkVersionRequiresReplacementBeforeReuse() throws Exception {
        Path root = project("chunk-version");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        List<EmbeddingStore.Embedding> first = entries(snapshot);
        store.publishComplete(root, snapshot, model, 1, chunks(first), first);
        assertTrue(store.loadReusable(root, snapshot, model, 2).isEmpty());
        List<EmbeddingStore.Embedding> replacement = first.stream().map(entry -> {
            var chunk = entry.chunk();
            return new EmbeddingStore.Embedding(new EmbeddingStore.Chunk(chunk.fileId(), chunk.sourceHash(),
                chunk.chunkId(), 2, chunk.startLine(), chunk.endLine()), List.of(3f, 4f));
        }).toList();
        store.publishComplete(root, snapshot, model, 2, chunks(replacement), replacement);
        assertEquals(replacement, store.loadReusable(root, snapshot, model, 2));
        assertTrue(store.loadReusable(root, snapshot, model, 1).isEmpty());
    }

    @Test
    void incompleteOrInvalidGenerationPreservesPreviousVectors() throws Exception {
        Path root = project("failure");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        List<EmbeddingStore.Embedding> initial = entries(snapshot);
        store.publishComplete(root, snapshot, model, 1, chunks(initial), initial);
        assertThrows(java.io.IOException.class, () -> store.publishComplete(root, snapshot, model, 1,
            chunks(initial), List.of(initial.get(0))));
        EmbeddingStore.Embedding bad = new EmbeddingStore.Embedding(initial.get(0).chunk(),
            List.of(Float.NaN, 1f));
        assertThrows(java.io.IOException.class, () -> store.publishComplete(root, snapshot, model, 1,
            chunks(initial), List.of(bad, initial.get(1))));
        EmbeddingStore.Chunk original = initial.get(0).chunk();
        EmbeddingStore.Embedding outOfRange = new EmbeddingStore.Embedding(new EmbeddingStore.Chunk(
            original.fileId(), original.sourceHash(), original.chunkId(), 1, 1, 999), List.of(1f, 2f));
        List<EmbeddingStore.Embedding> invalidRange = List.of(outOfRange, initial.get(1));
        assertThrows(java.io.IOException.class, () -> store.publishComplete(root, snapshot, model, 1,
            chunks(invalidRange), invalidRange));
        assertEquals(initial, store.loadReusable(root, snapshot, model, 1));
        Files.writeString(root.resolve("src/A.java"), "class Broken {\n");
        assertEquals(CodeIndexStatus.PARTIAL, new CodeIndexService().index(root).getStatus());
        assertThrows(java.io.IOException.class, () -> store.loadReusable(root, store.snapshot(root), model, 1));
        assertThrows(java.io.IOException.class,
            () -> store.publishComplete(root, snapshot, model, 1, chunks(initial), initial));
        Files.writeString(root.resolve("src/A.java"), "class A { void run() {} }\n");
        assertEquals(initial, store.loadReusable(root, store.snapshot(root), model, 1));
    }

    @Test
    void failedDiscoveryPreservesPreviousGeneration() throws Exception {
        Path root = project("failed-discovery");
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        List<EmbeddingStore.Embedding> initial = entries(snapshot);
        store.publishComplete(root, snapshot, model, 1, chunks(initial), initial);
        ProjectDiscoveryService discovery = mock(ProjectDiscoveryService.class);
        when(discovery.getTraversalPolicy()).thenReturn(FileTraversalPolicy.defaults());
        when(discovery.discover(root)).thenReturn(new ProjectDiscoveryResult(
            DiscoveryStatus.FAILED, null, null, 0, 0, List.of(), List.of(), List.of()));
        assertEquals(CodeIndexStatus.FAILED, new CodeIndexService(discovery).index(root).getStatus());
        assertEquals(snapshot.generation(), store.snapshot(root).generation());
        assertEquals(initial, store.loadReusable(root, snapshot, model, 1));
    }

    @Test
    void rejectsOtherProjectAndCorruptVectors() throws Exception {
        Path firstRoot = project("one");
        Path secondRoot = project("two");
        EmbeddingStore.Snapshot first = store.snapshot(firstRoot);
        EmbeddingStore.Snapshot second = store.snapshot(secondRoot);
        List<EmbeddingStore.Embedding> entries = entries(first);
        store.publishComplete(firstRoot, first, model, 1, chunks(entries), entries);
        assertThrows(java.io.IOException.class, () -> store.loadReusable(secondRoot, first, model, 1));
        assertThrows(java.io.IOException.class,
            () -> store.publishComplete(secondRoot, second, model, 1, chunks(entries), entries));
        byte[] corrupt = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).putFloat(1f).array();
        try (var connection = connect(firstRoot);
             var statement = connection.prepareStatement("UPDATE embeddings SET vector=?")) {
            statement.setBytes(1, corrupt);
            statement.executeUpdate();
        }
        assertThrows(java.io.IOException.class, () -> store.loadReusable(firstRoot, first, model, 1));
    }

    private Path project(String name) throws Exception {
        Path root = temp.resolve(name);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/A.java"), "class A { void run() {} }\n");
        Files.writeString(root.resolve("src/B.java"), "class B { void run() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        return root;
    }

    private static List<EmbeddingStore.Embedding> entries(EmbeddingStore.Snapshot snapshot) {
        return snapshot.project().getFiles().stream()
            .map(file -> new EmbeddingStore.Embedding(
                new EmbeddingStore.Chunk(file.getId(), file.getHash(), "file", 1, 1, 1),
                List.of(1f, 2f)))
            .sorted(java.util.Comparator.comparing(value -> value.chunk().fileId())).toList();
    }

    private static Set<EmbeddingStore.Chunk> chunks(List<EmbeddingStore.Embedding> entries) {
        return entries.stream().map(EmbeddingStore.Embedding::chunk).collect(java.util.stream.Collectors.toSet());
    }

    private static java.sql.Connection connect(Path root) throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + root.resolve(".explainit").resolve("code-index.sqlite"));
    }
}
