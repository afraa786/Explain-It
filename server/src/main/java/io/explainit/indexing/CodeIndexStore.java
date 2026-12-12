package io.explainit.indexing;

import io.explainit.discovery.ProjectEcosystem;
import io.explainit.util.SensitiveFilePolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

/** Transactional, project-local storage for index snapshots, including ones with skipped files. */
final class CodeIndexStore {
    private static final String DIRECTORY = ".explainit";
    private static final String DATABASE = "code-index.sqlite";
    private static final int VERSION = 2;
    private static final List<String> TABLES = List.of("files", "symbols", "relationships", "issues");
    private final ObjectMapper mapper = new ObjectMapper();

    record Loaded(IndexedProject project, long generation) {
    }

    private record Row(String key, String payload) {
    }

    Loaded loadProject(Path root) throws IOException {
        Path database = database(root, false);
        if (database == null) return new Loaded(null, 0);
        List<ProjectData> projects = new ArrayList<>();
        try (Connection connection = open(database)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA query_only=ON");
            }
            connection.setAutoCommit(false);
            validateDatabase(connection, root);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT id,payload FROM snapshots ORDER BY id")) {
                while (rows.next()) {
                    ProjectData project = mapper.readValue(rows.getString(2), ProjectData.class);
                    if (project == null || !rows.getString(1).equals(project.id())
                        || project.relativePath() == null || project.status() == CodeIndexStatus.FAILED) {
                        throw new IOException("Stored project index metadata is invalid.");
                    }
                    projects.add(project);
                }
            }
        } catch (SQLException | RuntimeException e) {
            throw new IOException("Stored code index is corrupt, incompatible, or unreadable.", e);
        }
        if (projects.isEmpty()) return new Loaded(null, 0);
        List<ProjectData> direct = projects.stream().filter(project -> ".".equals(project.relativePath())).toList();
        if (direct.size() > 1 || (direct.isEmpty() && projects.size() > 1)) {
            throw new IOException("Several indexes exist for this project; run index on the project directory.");
        }
        ProjectData selected = direct.isEmpty() ? projects.get(0) : direct.get(0);
        Loaded loaded = load(root, selected.id());
        if (loaded.project() == null) throw new IOException("Stored project index changed while loading.");
        return loaded;
    }

    Loaded load(Path root, String projectId) throws IOException {
        Path database = database(root, false);
        if (database == null) return new Loaded(null, 0);
        try (Connection connection = open(database)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA query_only=ON");
            }
            connection.setAutoCommit(false);
            validateDatabase(connection, root);
            ProjectData project;
            long generation;
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT generation, payload FROM snapshots WHERE id=?")) {
                query.setString(1, projectId);
                try (ResultSet rows = query.executeQuery()) {
                    if (!rows.next()) return new Loaded(null, 0);
                    generation = rows.getLong(1);
                    project = mapper.readValue(rows.getString(2), ProjectData.class);
                }
            }
            if (generation < 1 || project == null || !projectId.equals(project.id())
                || project.status() == CodeIndexStatus.FAILED) {
                throw new IOException("Stored project index metadata is invalid.");
            }
            List<IndexedFile> files = new ArrayList<>();
            for (Row row : readRows(connection, "files", projectId)) {
                FileData data = mapper.readValue(row.payload(), FileData.class);
                if (!row.key().equals(data.path())) throw new IOException("Invalid file key.");
                List<IndexedImport> imports = new ArrayList<>();
                for (ImportData value : data.imports()) {
                    imports.add(new IndexedImport(value.module(), value.staticImport()));
                }
                files.add(new IndexedFile(data.id(), data.projectId(), data.path(), data.language(),
                    data.hash(), data.size(), data.packageDeclaration(), imports, data.symbolIds(), data.status()));
            }
            List<IndexedSymbol> symbols = new ArrayList<>();
            for (Row row : readRows(connection, "symbols", projectId)) {
                SymbolData data = mapper.readValue(row.payload(), SymbolData.class);
                if (!row.key().equals(data.id())) throw new IOException("Invalid symbol key.");
                symbols.add(new IndexedSymbol(data.id(), data.projectId(), data.fileId(), data.name(),
                    data.qualifiedName(), data.type(), data.startLine(), data.endLine(),
                    data.parentQualifiedName(), data.signature()));
            }
            List<IndexedRelationship> relationships = new ArrayList<>();
            for (Row row : readRows(connection, "relationships", projectId)) {
                RelationshipData data = mapper.readValue(row.payload(), RelationshipData.class);
                if (!row.key().equals(data.id())) throw new IOException("Invalid relationship key.");
                relationships.add(new IndexedRelationship(data.id(), data.projectId(), data.sourceSymbolId(),
                    data.sourceQualifiedName(), data.targetQualifiedName(), data.type()));
            }
            List<CodeIndexIssue> issues = new ArrayList<>();
            for (Row row : readRows(connection, "issues", projectId)) {
                if (!row.key().equals(String.format(Locale.ROOT, "%010d", issues.size()))) {
                    throw new IOException("Invalid issue key.");
                }
                IssueData data = mapper.readValue(row.payload(), IssueData.class);
                issues.add(new CodeIndexIssue(data.code(), data.severity(), data.relativePath(),
                    data.message(), data.canContinue(), data.relatedProjectId()));
            }
            IndexedProject result = new IndexedProject(project.id(), project.name(), project.relativePath(),
                project.ecosystem(), project.status(), project.container(), files, symbols, relationships, issues);
            if (project.fileCount() == null || project.symbolCount() == null
                || project.relationshipCount() == null || project.issueCount() == null
                || project.fileCount() != files.size() || project.symbolCount() != symbols.size()
                || project.relationshipCount() != relationships.size() || project.issueCount() != issues.size()) {
                throw new IOException("Stored code index is incomplete.");
            }
            validateProject(result, projectId);
            return new Loaded(result, generation);
        } catch (SQLException | RuntimeException e) {
            throw new IOException("Stored code index is corrupt, incompatible, or unreadable.", e);
        }
    }

    void save(Path root, IndexedProject project, long expectedGeneration) throws IOException {
        validateProject(project, project.getId());
        Path database = database(root, true);
        boolean created = false;
        if (!Files.exists(database, LinkOption.NOFOLLOW_LINKS)) {
            Files.createFile(database);
            created = true;
        }
        try (Connection connection = open(database)) {
            connection.setAutoCommit(false);
            try {
                if (created) initialize(connection, root);
                else {
                    validateDatabase(connection, root);
                    migrate(connection);
                }
                ProjectData meta = new ProjectData(project.getId(), project.getName(), project.getRelativePath(),
                    project.getEcosystem(), project.getStatus(), project.isContainer(),
                    project.getFiles().size(), project.getSymbols().size(),
                    project.getRelationships().size(), project.getIssues().size());
                if (expectedGeneration == 0) {
                    try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO snapshots(id,generation,payload) VALUES (?,1,?)")) {
                        statement.setString(1, project.getId());
                        statement.setString(2, mapper.writeValueAsString(meta));
                        statement.executeUpdate();
                    }
                } else {
                    try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE snapshots SET generation=generation+1,payload=? WHERE id=? AND generation=?")) {
                        statement.setString(1, mapper.writeValueAsString(meta));
                        statement.setString(2, project.getId());
                        statement.setLong(3, expectedGeneration);
                        if (statement.executeUpdate() != 1) {
                            throw new IOException("The stored index changed during indexing; retry the operation.");
                        }
                    }
                }
                Map<String, String> files = new LinkedHashMap<>();
                for (IndexedFile file : project.getFiles()) {
                    List<ImportData> imports = new ArrayList<>();
                    for (IndexedImport value : file.getImports()) {
                        imports.add(new ImportData(value.getModule(), value.isStaticImport()));
                    }
                    files.put(file.getRelativePath(), mapper.writeValueAsString(new FileData(
                        file.getId(), file.getProjectId(), file.getRelativePath(), file.getLanguage(),
                        file.getHash(), file.getSize(), file.getPackageDeclaration(), imports,
                        file.getSymbolIds(), file.getStatus())));
                }
                Map<String, String> symbols = new LinkedHashMap<>();
                for (IndexedSymbol symbol : project.getSymbols()) {
                    symbols.put(symbol.getId(), mapper.writeValueAsString(new SymbolData(
                        symbol.getId(), symbol.getProjectId(), symbol.getFileId(), symbol.getName(),
                        symbol.getQualifiedName(), symbol.getType(), symbol.getStartLine(), symbol.getEndLine(),
                        symbol.getParentQualifiedName(), symbol.getSignature())));
                }
                Map<String, String> relationships = new LinkedHashMap<>();
                for (IndexedRelationship relationship : project.getRelationships()) {
                    relationships.put(relationship.getId(), mapper.writeValueAsString(new RelationshipData(
                        relationship.getId(), relationship.getProjectId(), relationship.getSourceSymbolId(),
                        relationship.getSourceQualifiedName(), relationship.getTargetQualifiedName(),
                        relationship.getType())));
                }
                Map<String, String> issues = new LinkedHashMap<>();
                for (int i = 0; i < project.getIssues().size(); i++) {
                    CodeIndexIssue issue = project.getIssues().get(i);
                    issues.put(String.format(Locale.ROOT, "%010d", i), mapper.writeValueAsString(new IssueData(
                        issue.getCode(), issue.getSeverity(), issue.getRelativePath(), issue.getMessage(),
                        issue.canContinue(), issue.getRelatedProjectId())));
                }
                writeRows(connection, "files", project.getId(), files);
                writeRows(connection, "symbols", project.getId(), symbols);
                writeRows(connection, "relationships", project.getId(), relationships);
                writeRows(connection, "issues", project.getId(), issues);
                connection.commit();
            } catch (SQLException | RuntimeException | IOException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        } catch (SQLException | RuntimeException e) {
            throw new IOException("Code index could not be saved safely.", e);
        }
    }

    Path database(Path root, boolean createDirectory) throws IOException {
        Path directory = root.resolve(DIRECTORY);
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (!createDirectory) return null;
            Files.createDirectory(directory);
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The local index directory is not a safe directory.");
        }
        Path path = directory.resolve(DATABASE);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            && (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("The local index is not a safe regular file.");
        }
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            return createDirectory ? path : null;
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The local index cannot be read safely.");
        }
        return path;
    }

    Connection open(Path database) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA synchronous=FULL");
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    private void initialize(Connection connection, Path root) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE store_info (root TEXT NOT NULL)");
            statement.execute("CREATE TABLE snapshots (id TEXT PRIMARY KEY, generation INTEGER NOT NULL, payload TEXT NOT NULL)");
            for (String table : TABLES) {
                statement.execute("CREATE TABLE " + table + " (project_id TEXT NOT NULL, item_key TEXT NOT NULL, "
                    + "payload TEXT NOT NULL, PRIMARY KEY(project_id,item_key), "
                    + "FOREIGN KEY(project_id) REFERENCES snapshots(id) ON DELETE CASCADE)");
            }
            createEmbeddings(statement);
            statement.execute("PRAGMA user_version=" + VERSION);
        }
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO store_info(root) VALUES (?)")) {
            statement.setString(1, rootIdentity(root));
            statement.executeUpdate();
        }
    }

    void validateDatabase(Connection connection, Path root) throws SQLException, IOException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA quick_check")) {
            if (!result.next() || !"ok".equals(result.getString(1))) {
                throw new IOException("Stored code index failed its integrity check.");
            }
        }
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA user_version")) {
            if (!result.next() || (result.getInt(1) != 1 && result.getInt(1) != VERSION)) {
                throw new IOException("Stored code index has an unsupported format.");
            }
        }

        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA foreign_key_check")) {
            if (result.next()) {
                throw new IOException("Stored code index contains invalid references.");
            }
        }
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT root FROM store_info")) {
            if (!result.next() || !rootIdentity(root).equals(result.getString(1)) || result.next()) {
                throw new IOException("Stored code index belongs to a different project directory.");
            }
        }
    }

    void migrate(Connection connection) throws SQLException, IOException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA user_version")) {
            if (!result.next()) throw new IOException("Stored code index version is missing.");
            int version = result.getInt(1);
            if (version == VERSION) return;
            if (version != 1) throw new IOException("Stored code index has an unsupported format.");
        }
        try (Statement statement = connection.createStatement()) {
            createEmbeddings(statement);
            statement.execute("PRAGMA user_version=" + VERSION);
        }
    }

    private void createEmbeddings(Statement statement) throws SQLException {
        statement.execute("CREATE TABLE embeddings ("
            + "project_id TEXT NOT NULL, file_id TEXT NOT NULL, source_hash TEXT NOT NULL, "
            + "chunk_id TEXT NOT NULL, chunk_version INTEGER NOT NULL CHECK(chunk_version > 0), "
            + "start_line INTEGER NOT NULL CHECK(start_line > 0), "
            + "end_line INTEGER NOT NULL CHECK(end_line >= start_line), "
            + "model TEXT NOT NULL, model_digest TEXT, dimensions INTEGER NOT NULL "
            + "CHECK(dimensions > 0 AND dimensions <= 8192), vector BLOB NOT NULL "
            + "CHECK(length(vector) = dimensions * 4), snapshot_generation INTEGER NOT NULL "
            + "CHECK(snapshot_generation > 0), created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, "
            + "PRIMARY KEY(project_id,file_id,chunk_id), "
            + "FOREIGN KEY(project_id) REFERENCES snapshots(id) ON DELETE CASCADE)");
        statement.execute("CREATE INDEX embeddings_model ON embeddings(project_id,model,model_digest,dimensions,chunk_version)");
    }

    private String rootIdentity(Path root) {
        String identity = root.toAbsolutePath().normalize().toString();
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")
            ? identity.toLowerCase(Locale.ROOT) : identity;
    }

    private List<Row> readRows(Connection connection, String table, String projectId) throws SQLException {
        List<Row> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT item_key,payload FROM " + table + " WHERE project_id=? ORDER BY item_key")) {
            statement.setString(1, projectId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(new Row(rows.getString(1), rows.getString(2)));
            }
        }
        return result;
    }

    private void writeRows(Connection connection, String table, String projectId, Map<String, String> values)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TEMP TABLE IF NOT EXISTS current_index_keys (item_key TEXT PRIMARY KEY)");
            statement.execute("DELETE FROM current_index_keys");
        }
        try (PreparedStatement keys = connection.prepareStatement("INSERT INTO current_index_keys VALUES (?)");
             PreparedStatement upsert = connection.prepareStatement(
                 "INSERT INTO " + table + "(project_id,item_key,payload) VALUES (?,?,?) "
                     + "ON CONFLICT(project_id,item_key) DO UPDATE SET payload=excluded.payload "
                     + "WHERE payload<>excluded.payload")) {
            for (Map.Entry<String, String> entry : values.entrySet()) {
                keys.setString(1, entry.getKey());
                keys.addBatch();
                upsert.setString(1, projectId);
                upsert.setString(2, entry.getKey());
                upsert.setString(3, entry.getValue());
                upsert.addBatch();
            }
            keys.executeBatch();
            upsert.executeBatch();
        }
        try (PreparedStatement delete = connection.prepareStatement(
            "DELETE FROM " + table + " WHERE project_id=? AND item_key NOT IN (SELECT item_key FROM current_index_keys)")) {
            delete.setString(1, projectId);
            delete.executeUpdate();
        }
    }

    private void validateProject(IndexedProject project, String projectId) throws IOException {
        if (project == null || !projectId.equals(project.getId())
            || project.getStatus() == CodeIndexStatus.FAILED) {
            throw new IOException("The project index snapshot is not complete.");
        }
        Map<String, IndexedFile> files = new HashMap<>();
        Set<String> paths = new HashSet<>();
        for (IndexedFile file : project.getFiles()) {
            if (file == null || !projectId.equals(file.getProjectId()) || file.getSize() < 0
                || file.getHash() == null || !file.getHash().matches("[0-9a-f]{64}")
                || (file.getStatus() != IndexedFileStatus.NEW
                    && file.getStatus() != IndexedFileStatus.CHANGED
                    && file.getStatus() != IndexedFileStatus.UNCHANGED
                    && file.getStatus() != IndexedFileStatus.PARTIAL)
                || !safeRelativePath(file.getRelativePath())
                || files.put(file.getId(), file) != null || !paths.add(file.getRelativePath())) {
                throw new IOException("Stored index contains an invalid file.");
            }
        }
        Map<String, IndexedSymbol> symbols = new HashMap<>();
        for (IndexedSymbol symbol : project.getSymbols()) {
            if (symbol == null || !projectId.equals(symbol.getProjectId())
                || !files.containsKey(symbol.getFileId()) || symbol.getStartLine() < 1
                || symbol.getEndLine() < symbol.getStartLine()
                || symbols.put(symbol.getId(), symbol) != null) {
                throw new IOException("Stored index contains an invalid symbol.");
            }
        }
        for (IndexedFile file : files.values()) {
            Set<String> ids = new HashSet<>(file.getSymbolIds());
            if (ids.size() != file.getSymbolIds().size()) throw new IOException("Duplicate symbol reference.");
            for (String id : ids) {
                if (!symbols.containsKey(id) || !file.getId().equals(symbols.get(id).getFileId())) {
                    throw new IOException("Stored index contains a foreign symbol reference.");
                }
            }
        }
        for (IndexedSymbol symbol : symbols.values()) {
            if (!files.get(symbol.getFileId()).getSymbolIds().contains(symbol.getId())) {
                throw new IOException("Stored index has an unreferenced symbol.");
            }
        }
        Set<String> relationshipIds = new HashSet<>();
        for (IndexedRelationship relationship : project.getRelationships()) {
            if (relationship == null || !projectId.equals(relationship.getProjectId())
                || !relationshipIds.add(relationship.getId())
                || (relationship.getSourceSymbolId() != null
                    && !symbols.containsKey(relationship.getSourceSymbolId()))) {
                throw new IOException("Stored index contains an invalid relationship.");
            }
        }
    }

    private boolean safeRelativePath(String value) {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || value.contains("\\")) return false;
        try {
            Path path = Path.of(value.replace('/', java.io.File.separatorChar));
            if (path.isAbsolute() || !path.normalize().equals(path)
                || path.startsWith("..") || new SensitiveFilePolicy().isSensitive(path)) return false;
            for (Path part : path) {
                if (".explainit".equalsIgnoreCase(part.toString())) return false;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private record ProjectData(String id, String name, String relativePath, ProjectEcosystem ecosystem,
                               CodeIndexStatus status, boolean container, Integer fileCount,
                               Integer symbolCount, Integer relationshipCount, Integer issueCount) { }
    private record ImportData(String module, boolean staticImport) { }
    private record FileData(String id, String projectId, String path, IndexedLanguage language, String hash,
                            long size, String packageDeclaration, List<ImportData> imports,
                            List<String> symbolIds, IndexedFileStatus status) { }
    private record SymbolData(String id, String projectId, String fileId, String name, String qualifiedName,
                              IndexedSymbolType type, int startLine, int endLine,
                              String parentQualifiedName, String signature) { }
    private record RelationshipData(String id, String projectId, String sourceSymbolId,
                                    String sourceQualifiedName, String targetQualifiedName,
                                    IndexedRelationshipType type) { }
    private record IssueData(CodeIndexIssue.Code code, CodeIndexIssue.Severity severity,
                             String relativePath, String message, boolean canContinue,
                             String relatedProjectId) { }
}
