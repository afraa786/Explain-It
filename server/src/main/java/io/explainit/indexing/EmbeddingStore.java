package io.explainit.indexing;

import io.explainit.inference.LocalInference;
import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Storage for complete embedding generations associated with a complete code index. */
public final class EmbeddingStore {
    private final CodeIndexStore store = new CodeIndexStore();
    private final Map<String, String> environment;

    public EmbeddingStore() {
        this(System.getenv());
    }

    public EmbeddingStore(Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
    }

    public record Snapshot(IndexedProject project, long generation) {
        public Snapshot {
            Objects.requireNonNull(project, "project");
            if (project.getStatus() != CodeIndexStatus.COMPLETE || generation < 1) {
                throw new IllegalArgumentException("A complete indexed snapshot is required.");
            }
        }
    }

    public record Model(String name, String digest, int dimensions) {
        public Model {
            LocalInference.validateModelName(name);
            if (digest != null && !digest.matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("Invalid local model digest.");
            }
            if (dimensions < 1 || dimensions > 8192) {
                throw new IllegalArgumentException("Invalid embedding dimensions.");
            }
        }
    }

    public record Chunk(String fileId, String sourceHash, String chunkId, int version,
                        int startLine, int endLine) {
        public Chunk {
            if (fileId == null || fileId.isBlank() || sourceHash == null
                || !sourceHash.matches("[0-9a-f]{64}") || chunkId == null || chunkId.isBlank()
                || version < 1 || startLine < 1 || endLine < startLine) {
                throw new IllegalArgumentException("Invalid embedding chunk metadata.");
            }
        }
    }

    public record Embedding(Chunk chunk, List<Float> vector) {
        public Embedding {
            Objects.requireNonNull(chunk, "chunk");
            vector = List.copyOf(vector);
        }
    }

    public Snapshot snapshot(Path projectDirectory) throws IOException {
        Path root = root(projectDirectory);
        CodeIndexStore.Loaded loaded = store.loadProject(root);
        if (loaded.project() == null) throw new IOException("No complete project index exists.");
        return new Snapshot(loaded.project(), loaded.generation());
    }

    public Snapshot snapshot(Path projectDirectory, String projectId) throws IOException {
        Objects.requireNonNull(projectId, "projectId");
        CodeIndexStore.Loaded loaded = store.load(root(projectDirectory), projectId);
        if (loaded.project() == null) throw new IOException("No complete project index exists for this project.");
        return new Snapshot(loaded.project(), loaded.generation());
    }

    public List<Embedding> loadReusable(Path projectDirectory, Snapshot snapshot, Model model, int chunkVersion)
        throws IOException {
        return load(projectDirectory, snapshot, model, chunkVersion, false);
    }

    public List<Embedding> loadPublished(Path projectDirectory, Snapshot snapshot, Model model, int chunkVersion)
        throws IOException {
        return load(projectDirectory, snapshot, model, chunkVersion, true);
    }

    public Model publishedModel(Path projectDirectory, Snapshot snapshot, int chunkVersion) throws IOException {
        Path root = root(projectDirectory);
        checkRetrievalLimit(current(root, snapshot).project());
        Path database = store.database(root, false);
        Model model;
        try (Connection connection = store.open(database)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA query_only=ON");
            }
            connection.setAutoCommit(false);
            store.validateDatabase(connection, root);
            requireGeneration(connection, snapshot);
            try (Statement statement = connection.createStatement();
                 ResultSet version = statement.executeQuery("PRAGMA user_version")) {
                if (!version.next() || version.getInt(1) == 1) {
                    throw new IOException("No complete embedding generation exists; retry indexing.");
                }
            }
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT DISTINCT model,model_digest,dimensions,chunk_version FROM embeddings WHERE project_id=?")) {
                query.setString(1, snapshot.project().getId());
                try (ResultSet rows = query.executeQuery()) {
                    if (!rows.next()) throw new IOException("No complete embedding generation exists; retry indexing.");
                    model = new Model(rows.getString(1), rows.getString(2), rows.getInt(3));
                    if (model.digest() == null || rows.getInt(4) != chunkVersion || rows.next()) {
                        throw new IOException("Stored embedding model or chunk version is invalid; retry indexing.");
                    }
                }
            }
        } catch (SQLException | IllegalArgumentException e) {
            throw new IOException("Stored embeddings are corrupt or unreadable.", e);
        }
        loadPublished(root, snapshot, model, chunkVersion);
        return model;
    }

    private List<Embedding> load(Path projectDirectory, Snapshot snapshot, Model model, int chunkVersion,
                                 boolean published) throws IOException {
        Objects.requireNonNull(model, "model");
        if (model.digest() == null) {
            throw new IOException("Embedding model digest is unavailable; cached vectors cannot be safely reused.");
        }
        if (chunkVersion < 1) throw new IllegalArgumentException("Invalid chunking version.");
        Path root = root(projectDirectory);
        CodeIndexStore.Loaded loaded = current(root, snapshot);
        Map<String, IndexedFile> files = files(loaded.project());
        if (published) checkRetrievalLimit(loaded.project());
        Map<String, Integer> lineCounts = verifySources(root, loaded.project());
        Path database = store.database(root, false);
        try (Connection connection = store.open(database)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA query_only=ON");
            }
            connection.setAutoCommit(false);
            store.validateDatabase(connection, root);
            requireGeneration(connection, snapshot);
            try (Statement statement = connection.createStatement();
                 ResultSet version = statement.executeQuery("PRAGMA user_version")) {
                if (!version.next()) throw new IOException("Stored code index version is missing.");
                if (version.getInt(1) == 1) {
                    if (published) throw new IOException("No complete embedding generation exists; retry indexing.");
                    return List.of();
                }
            }
            List<Embedding> result = new ArrayList<>();
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT file_id,source_hash,chunk_id,chunk_version,start_line,end_line,vector,snapshot_generation "
                    + "FROM embeddings WHERE project_id=? AND model=? AND model_digest IS ? "
                    + "AND dimensions=? AND chunk_version=? ORDER BY file_id,chunk_id"
                    + (published ? " LIMIT 10001" : ""))) {
                query.setString(1, snapshot.project().getId());
                query.setString(2, model.name());
                query.setString(3, model.digest());
                query.setInt(4, model.dimensions());
                query.setInt(5, chunkVersion);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        IndexedFile file = files.get(rows.getString(1));
                        if (file == null || !file.getHash().equals(rows.getString(2))) {
                            if (published) throw new IOException("Embedding generation is stale; retry indexing.");
                            continue;
                        }
                        if (rows.getLong(8) < 1 || rows.getLong(8) > snapshot.generation()) {
                            throw new IOException("Stored embedding has an invalid snapshot generation.");
                        }
                        if (published && rows.getLong(8) != snapshot.generation()) {
                            throw new IOException("Embedding generation is stale; retry indexing.");
                        }
                        Chunk chunk = new Chunk(rows.getString(1), rows.getString(2), rows.getString(3),
                            rows.getInt(4), rows.getInt(5), rows.getInt(6));
                        if (chunk.endLine() > lineCounts.get(chunk.fileId())) {
                            throw new IOException("Stored embedding chunk exceeds the indexed source.");
                        }
                        result.add(new Embedding(chunk, decode(rows.getBytes(7), model.dimensions())));
                        if (published && result.size() > 10000) {
                            throw new IOException("Semantic retrieval exceeds the local chunk limit.");
                        }
                    }
                }
            }
            if (published) {
                Set<Chunk> expected = new HashSet<>();
                for (SourceChunker.SourceChunk chunk : new SourceChunker().chunk(root, loaded.project())) {
                    expected.add(chunk.chunk());
                }
                Set<Chunk> actual = new HashSet<>();
                for (Embedding embedding : result) actual.add(embedding.chunk());
                if (expected.isEmpty() || !actual.equals(expected) || actual.size() != result.size()) {
                    throw new IOException("No complete embedding generation exists; retry indexing.");
                }
            }
            return List.copyOf(result);
        } catch (SQLException | IllegalArgumentException e) {
            throw new IOException("Stored embeddings are corrupt or unreadable.", e);
        }
    }

    public void publishComplete(Path projectDirectory, Snapshot snapshot, Model model, int chunkVersion,
                                Set<Chunk> expectedChunks, List<Embedding> embeddings) throws IOException {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(expectedChunks, "expectedChunks");
        Objects.requireNonNull(embeddings, "embeddings");
        if (chunkVersion < 1) throw new IllegalArgumentException("Invalid chunking version.");
        Path root = root(projectDirectory);
        CodeIndexStore.Loaded loaded = current(root, snapshot);
        Map<String, IndexedFile> files = files(loaded.project());
        Set<Chunk> actual = new HashSet<>();
        Set<String> keys = new HashSet<>();
        Set<String> coveredFiles = new HashSet<>();
        for (Embedding embedding : embeddings) {
            Chunk chunk = embedding.chunk();
            IndexedFile file = files.get(chunk.fileId());
            if (file == null || !file.getHash().equals(chunk.sourceHash()) || chunk.version() != chunkVersion
                || !actual.add(chunk) || !keys.add(chunk.fileId() + "\0" + chunk.chunkId())) {
                throw new IOException("Embedding chunk does not match the complete project index.");
            }
            encode(embedding.vector(), model.dimensions());
            coveredFiles.add(chunk.fileId());
        }
        if (!actual.equals(expectedChunks) || !coveredFiles.equals(files.keySet())) {
            throw new IOException("Embedding generation is incomplete; the previous generation was preserved.");
        }
        Map<String, Integer> lineCounts = verifySources(root, loaded.project());
        for (Chunk chunk : actual) {
            if (chunk.endLine() > lineCounts.get(chunk.fileId())) {
                throw new IOException("Embedding chunk range exceeds the indexed source.");
            }
        }
        Path database = store.database(root, false);
        try (Connection connection = store.open(database)) {
            connection.setAutoCommit(false);
            try {
                store.validateDatabase(connection, root);
                store.migrate(connection);
                checkInterrupted();
                try (PreparedStatement lock = connection.prepareStatement(
                    "UPDATE snapshots SET generation=generation WHERE id=? AND generation=?")) {
                    lock.setString(1, snapshot.project().getId());
                    lock.setLong(2, snapshot.generation());
                    if (lock.executeUpdate() != 1) throw new IOException("The project index changed; retry embedding.");
                }
                try (PreparedStatement delete = connection.prepareStatement("DELETE FROM embeddings WHERE project_id=?")) {
                    delete.setString(1, snapshot.project().getId());
                    delete.executeUpdate();
                }
                long now = Instant.now().toEpochMilli();
                try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO embeddings(project_id,file_id,source_hash,chunk_id,chunk_version,start_line,end_line,"
                        + "model,model_digest,dimensions,vector,snapshot_generation,created_at,updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    for (Embedding embedding : embeddings) {
                        checkInterrupted();
                        Chunk chunk = embedding.chunk();
                        insert.setString(1, snapshot.project().getId());
                        insert.setString(2, chunk.fileId());
                        insert.setString(3, chunk.sourceHash());
                        insert.setString(4, chunk.chunkId());
                        insert.setInt(5, chunk.version());
                        insert.setInt(6, chunk.startLine());
                        insert.setInt(7, chunk.endLine());
                        insert.setString(8, model.name());
                        insert.setString(9, model.digest());
                        insert.setInt(10, model.dimensions());
                        insert.setBytes(11, encode(embedding.vector(), model.dimensions()));
                        insert.setLong(12, snapshot.generation());
                        insert.setLong(13, now);
                        insert.setLong(14, now);
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
                checkInterrupted();
                connection.commit();
            } catch (SQLException | IOException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new IOException("Embedding generation could not be saved safely.", e);
        }
    }

    private CodeIndexStore.Loaded current(Path root, Snapshot snapshot) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot");
        CodeIndexStore.Loaded loaded = store.load(root, snapshot.project().getId());
        if (loaded.project() == null || !loaded.project().getId().equals(snapshot.project().getId())
            || loaded.generation() != snapshot.generation()) {
            throw new IOException("The complete project index changed; obtain a new snapshot.");
        }
        return loaded;
    }

    private void requireGeneration(Connection connection, Snapshot snapshot) throws SQLException, IOException {
        try (PreparedStatement query = connection.prepareStatement("SELECT generation FROM snapshots WHERE id=?")) {
            query.setString(1, snapshot.project().getId());
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != snapshot.generation()) {
                    throw new IOException("The project index changed; obtain a new snapshot.");
                }
            }
        }
    }

    private Map<String, IndexedFile> files(IndexedProject project) {
        Map<String, IndexedFile> result = new HashMap<>();
        for (IndexedFile file : project.getFiles()) result.put(file.getId(), file);
        return result;
    }

    private void checkRetrievalLimit(IndexedProject project) throws IOException {
        String configured = environment.getOrDefault("EXPLAINIT_SEMANTIC_MAX_FILES", "1000");
        int maxFiles;
        try {
            maxFiles = Integer.parseInt(configured);
            if (maxFiles < 1) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            throw new IOException("EXPLAINIT_SEMANTIC_MAX_FILES must be a positive integer.", e);
        }
        if (project.getFiles().size() > maxFiles
            || project.getFiles().stream().mapToLong(IndexedFile::getSize).sum() > 16L * 1024 * 1024) {
            throw new IOException("Semantic retrieval exceeds the local project size limit.");
        }
    }

    private Map<String, Integer> verifySources(Path root, IndexedProject project) throws IOException {
        ProjectDiscoveryResult discovery = new ProjectDiscoveryService().discover(root);
        if (discovery.getStatus() != DiscoveryStatus.COMPLETE) {
            throw new IOException("Project ownership could not be verified; reindex before using embeddings.");
        }
        DiscoveredProject current = discovery.getProjects().stream()
            .filter(value -> ".".equals(value.getRelativePath()) && value.isAnalyzable())
            .findFirst().orElseThrow(() -> new IOException("The indexed project root is no longer valid."));
        List<Path> boundaries = current.getOwnedFileScopeBoundaries().stream().map(Path::of).toList();
        Map<String, Integer> lineCounts = new HashMap<>();
        try {
            for (IndexedFile file : project.getFiles()) {
                Path relative = Path.of(file.getRelativePath().replace('/', java.io.File.separatorChar));
                if (boundaries.stream().anyMatch(relative::startsWith)) {
                    throw new IOException("Project ownership changed; reindex before using embeddings.");
                }
                String[] lines = VerifiedSource.read(root, file).split("\n", -1);
                lineCounts.put(file.getId(), lines.length > 1 && lines[lines.length - 1].isEmpty()
                    ? lines.length - 1 : lines.length);
            }
        } catch (SecurityException e) {
            throw new IOException("Indexed source could not be verified safely.", e);
        }
        return lineCounts;
    }

    private static Path root(Path projectDirectory) throws IOException {
        if (projectDirectory == null) throw new IOException("Project directory is required.");
        Path root = projectDirectory.toAbsolutePath().normalize().toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid project directory.");
        return root;
    }

    private static byte[] encode(List<Float> vector, int dimensions) throws IOException {
        if (vector == null || vector.size() != dimensions) throw new IOException("Invalid embedding dimensions.");
        ByteBuffer bytes = ByteBuffer.allocate(dimensions * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (Float value : vector) {
            if (value == null || !Float.isFinite(value)) throw new IOException("Embedding contains a non-finite value.");
            bytes.putFloat(value);
        }

        return bytes.array();
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Embedding publication was interrupted; the previous generation was preserved.");
        }
    }

    private static List<Float> decode(byte[] value, int dimensions) throws IOException {
        if (value == null || value.length != dimensions * Float.BYTES) {
            throw new IOException("Stored embedding has invalid dimensions.");
        }
        ByteBuffer bytes = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);
        List<Float> result = new ArrayList<>(dimensions);
        while (bytes.hasRemaining()) {
            float number = bytes.getFloat();
            if (!Float.isFinite(number)) throw new IOException("Stored embedding contains a non-finite value.");
            result.add(number);
        }
        return List.copyOf(result);
    }
}
