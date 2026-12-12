package io.explainit.indexing;

import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.indexing.parser.SourceParserFactory;
import io.explainit.util.FileTraversalPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CodeIndexServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void persistentSnapshotsRestoreAndIncrementallyReplaceChangedAndDeletedFiles() throws Exception {
        Path root = createRoot("persistent-incremental");
        createProject(root, "package.json", "{}", "src/App.java",
            "package example;\nimport java.util.List;\nclass App extends Base { void oldMethod() {} }\n");
        Files.writeString(root.resolve("src/Keep.java"), "package example; class Keep {}\n");
        CodeIndexResult first = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, first.getStatus());
        IndexedProject original = projectAt(first, ".");
        String oldId = original.getSymbols().stream()
            .filter(value -> value.getQualifiedName().equals("example.App.oldMethod"))
            .findFirst().orElseThrow().getId();
        assertTrue(Files.isRegularFile(root.resolve(".explainit/code-index.sqlite")));

        CodeIndexService restored = new CodeIndexService();
        CodeIndexResult unchanged = restored.index(root);
        assertEquals(CodeIndexStatus.COMPLETE, unchanged.getStatus());
        assertEquals(2, unchanged.getUnchangedFiles().size());
        assertEquals(oldId, restored.findSymbol(original.getId(), "example.App.oldMethod").orElseThrow().getId());
        assertEquals("java.util.List", restored.listImports(original.getId(), "src/App.java").get(0).getModule());
        assertTrue(restored.lookupRelationships(original.getId(), "example.App").stream()
            .anyMatch(value -> value.getTargetQualifiedName().equals("Base")));

        Files.writeString(root.resolve("src/App.java"),
            "package example;\nclass App extends Next { void newMethod() {} }\n");
        Files.delete(root.resolve("src/Keep.java"));
        Files.writeString(root.resolve("src/Added.java"), "package example; class Added {}\n");
        CodeIndexService updated = new CodeIndexService();
        CodeIndexResult changes = updated.index(root);
        assertEquals(CodeIndexStatus.COMPLETE, changes.getStatus());
        assertEquals(List.of("src/App.java"), changes.getChangedFiles());
        assertEquals(List.of("src/Added.java"), changes.getNewFiles());
        assertEquals(List.of("src/Keep.java"), changes.getDeletedFiles());
        assertTrue(updated.findSymbol(original.getId(), "example.App.oldMethod").isEmpty());
        assertTrue(updated.findSymbol(original.getId(), "example.App.newMethod").isPresent());
        assertTrue(updated.searchSymbols(original.getId(), "Keep").isEmpty());
        assertTrue(updated.lookupRelationships(original.getId(), "Base").isEmpty());
        CodeIndexService again = new CodeIndexService();
        CodeIndexResult repeated = again.index(root);
        assertEquals(2, repeated.getUnchangedFiles().size());
        assertTrue(again.findSymbol(original.getId(), "example.App.newMethod").isPresent());
        assertTrue(again.searchFiles(original.getId(), "Keep.java").isEmpty());
    }

    @Test
    void malformedFileIsSavedAsPartialAndRecoversToComplete() throws Exception {
        Path root = createRoot("persistent-partial");
        createProject(root, "pom.xml", "<project/>", "src/App.java",
            "package example;\nclass App extends Base { void run() {} }\n");
        Files.writeString(root.resolve("src/Keep.java"), "package example; class Keep {}\n");
        String id = projectAt(new CodeIndexService().index(root), ".").getId();
        Files.writeString(root.resolve("src/App.java"), "class Broken {\n");

        for (int attempt = 0; attempt < 2; attempt++) {
            CodeIndexResult partial = new CodeIndexService().index(root);
            assertEquals(CodeIndexStatus.PARTIAL, partial.getStatus());
            CodeIndexService restored = new CodeIndexService();
            IndexedProject saved = restored.restoreProject(root).orElseThrow();
            assertEquals(CodeIndexStatus.PARTIAL, saved.getStatus());
            assertEquals(1, saved.getSkippedFileCount());
            assertTrue(restored.findSymbol(id, "example.Keep").isPresent());
        }
        Files.writeString(root.resolve("src/App.java"), "package example; class Recovered {}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        CodeIndexService recovered = new CodeIndexService();
        assertEquals(CodeIndexStatus.COMPLETE, recovered.restoreProject(root).orElseThrow().getStatus());
        assertTrue(recovered.findSymbol(id, "example.Recovered").isPresent());
    }

    @Test
    void repeatedSymbolsFromTheHeuristicParserDoNotBlockTheSnapshot() throws Exception {
        Path root = createRoot("repeated-symbols");
        createProject(root, "pom.xml", "<project/>", "src/App.java",
            "class App {\n    Object[] p = {\n        compile(\"a\"),\n        compile(\"b\"),\n    };\n"
                + "    void run() {\n        compile(\"c\");\n        compile(\"d\");\n    }\n"
                + "    void run() {}\n}\n");
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus(), result.getIssues().toString());
        assertTrue(new CodeIndexService().restoreProject(root).isPresent());
    }

    @Test
    void crashPartWayThroughKeepsThePreviousSnapshot() throws Exception {
        Path root = createRoot("persistent-crash");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class Old {}\n");
        String id = projectAt(new CodeIndexService().index(root), ".").getId();
        Files.writeString(root.resolve("src/App.java"), "class New {}\n");
        CodeIndexService crashing = new CodeIndexService();
        crashing.beforeFile = relative -> {
            if (relative.endsWith("App.java")) throw new OutOfMemoryError("simulated");
        };
        assertThrows(OutOfMemoryError.class, () -> crashing.index(root));

        CodeIndexService interrupted = new CodeIndexService();
        interrupted.beforeFile = relative -> Thread.currentThread().interrupt();
        interrupted.index(root);
        Thread.interrupted();

        CodeIndexService restored = new CodeIndexService();
        assertTrue(restored.restoreProject(root).isPresent());
        assertTrue(restored.findSymbol(id, "Old").isPresent());
        assertTrue(restored.findSymbol(id, "New").isEmpty());
    }

    @Test
    void truncatedRunNeverReplacesASavedSnapshot() throws Exception {
        Path root = createRoot("persistent-truncated");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class Deep {}\n");
        String id = projectAt(new CodeIndexService().index(root), ".").getId();
        CodeIndexResult truncated = new CodeIndexService(new ProjectDiscoveryService(
            FileTraversalPolicy.builder().maxDepth(0).build())).index(root);
        assertEquals(CodeIndexStatus.PARTIAL, truncated.getStatus());
        assertTrue(truncated.getDeletedFiles().isEmpty());
        CodeIndexService restored = new CodeIndexService();
        restored.restoreProject(root);
        assertTrue(restored.findSymbol(id, "Deep").isPresent());
    }

    @Test
    void corruptAndIncompatibleStoresFailWithoutReplacingTheirContents() throws Exception {
        Path root = createRoot("persistent-corrupt");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        Path database = root.resolve(".explainit/code-index.sqlite");
        Files.writeString(database, "not a database");
        CodeIndexResult corrupt = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.FAILED, corrupt.getStatus());
        assertIssue(corrupt, CodeIndexIssue.Code.INDEX_STORAGE_FAILED);
        assertEquals("not a database", Files.readString(database));

        Path other = createRoot("persistent-version");
        createProject(other, "pom.xml", "<project/>", "App.java", "class App {}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(other).getStatus());
        Path versioned = other.resolve(".explainit/code-index.sqlite");
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + versioned);
             var statement = connection.createStatement()) {
            statement.execute("PRAGMA user_version=999");
        }
        CodeIndexResult incompatible = new CodeIndexService().index(other);
        assertEquals(CodeIndexStatus.FAILED, incompatible.getStatus());
        assertIssue(incompatible, CodeIndexIssue.Code.INDEX_STORAGE_FAILED);
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + versioned);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(999, rows.getInt(1));
        }
    }

    @Test
    void persistenceKeepsProjectsIsolatedAndSearchResultsDeterministic() throws Exception {
        Path root = createRoot("persistent-isolation");
        createProject(root.resolve("one"), "pom.xml", "<project/>", "src/App.java",
            "package one; class Alpha {}\n");
        createProject(root.resolve("two"), "pom.xml", "<project/>", "src/App.java",
            "package two; class Beta {}\n");
        CodeIndexResult first = new CodeIndexService().index(root);
        String one = projectAt(first, "one").getId();
        String two = projectAt(first, "two").getId();
        CodeIndexService service = new CodeIndexService();
        assertEquals(CodeIndexStatus.COMPLETE, service.index(root).getStatus());
        assertEquals(1, service.searchSymbols(one, "Alpha").size());
        assertTrue(service.searchSymbols(two, "Alpha").isEmpty());
        assertEquals(1, service.searchSymbols(two, "Beta").size());
        assertTrue(service.searchSymbols(one, "Beta").isEmpty());
        List<String> order = service.searchFiles(null, "App.java").stream()
            .map(IndexedFile::getProjectId).toList();
        assertEquals(order.stream().sorted().toList(), order);
        CodeIndexService again = new CodeIndexService();
        assertEquals(CodeIndexStatus.COMPLETE, again.index(root).getStatus());
        assertEquals(order, again.searchFiles(null, "App.java").stream()
            .map(IndexedFile::getProjectId).toList());
    }

    @Test
    void failedDatabaseUpdateRollsBackAndKeepsPreviousSnapshotSearchable() throws Exception {
        Path root = createRoot("persistent-rollback");
        createProject(root, "pom.xml", "<project/>", "src/App.java",
            "package example; class Old {}\n");
        CodeIndexResult first = new CodeIndexService().index(root);
        String id = projectAt(first, ".").getId();
        Path database = root.resolve(".explainit/code-index.sqlite");
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_update BEFORE UPDATE ON files "
                + "BEGIN SELECT RAISE(ABORT, 'test write failure'); END");
        }
        Files.writeString(root.resolve("src/App.java"), "package example; class New {}\n");
        for (int attempt = 0; attempt < 2; attempt++) {
            CodeIndexService service = new CodeIndexService();
            CodeIndexResult result = service.index(root);
            assertEquals(CodeIndexStatus.FAILED, result.getStatus());
            assertIssue(result, CodeIndexIssue.Code.INDEX_STORAGE_FAILED);
            assertTrue(service.findSymbol(id, "example.Old").isPresent());
            assertTrue(service.findSymbol(id, "example.New").isEmpty());
        }
        assertEquals(1, new CodeIndexStore().load(root.toRealPath(), id).generation());
    }

    @Test
    void staleWriterCannotReplaceNewerSnapshot() throws Exception {
        Path root = createRoot("persistent-concurrent");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        IndexedProject project = projectAt(new CodeIndexService().index(root), ".");
        CodeIndexStore store = new CodeIndexStore();
        Path canonical = root.toRealPath();
        CodeIndexStore.Loaded loaded = store.load(canonical, project.getId());
        store.save(canonical, loaded.project(), loaded.generation());
        IOException error = assertThrows(IOException.class,
            () -> store.save(canonical, loaded.project(), loaded.generation()));
        assertTrue(error.getMessage().contains("changed during indexing"));
        assertEquals(2, store.load(canonical, project.getId()).generation());
    }

    @Test
    void validSqliteWithMissingRowsIsRejectedAsIncomplete() throws Exception {
        Path root = createRoot("persistent-missing-rows");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        Path database = root.resolve(".explainit/code-index.sqlite");
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM symbols");
            statement.executeUpdate("DELETE FROM files");
        }
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.FAILED, result.getStatus());
        assertIssue(result, CodeIndexIssue.Code.INDEX_STORAGE_FAILED);
    }

    @Test
    void partialDiscoveryCannotReportOrPersistDeletions() throws Exception {
        Path root = createRoot("persistent-partial-discovery");
        createProject(root.resolve("one"), "pom.xml", "<project/>", "src/One.java", "class One {}\n");
        createProject(root.resolve("two"), "pom.xml", "<project/>", "src/Two.java", "class Two {}\n");
        CodeIndexResult first = new CodeIndexService().index(root);
        String two = projectAt(first, "two").getId();
        Files.writeString(root.resolve("one/pom.xml"), "<project>");
        Files.delete(root.resolve("two/src/Two.java"));
        for (int attempt = 0; attempt < 2; attempt++) {
            CodeIndexService service = new CodeIndexService();
            CodeIndexResult partial = service.index(root);
            assertEquals(CodeIndexStatus.PARTIAL, partial.getStatus());
            assertTrue(partial.getDeletedFiles().isEmpty());
            assertTrue(partial.getFileChanges().stream()
                .noneMatch(change -> change.getType() == CodeIndexFileChange.Type.DELETED));
            assertFalse(service.searchFiles(two, "Two.java").isEmpty());
        }
    }

    @Test
    void indexDirectoryIsExcludedEvenWithCustomTraversalExclusions() throws Exception {
        Path root = createRoot("persistent-exclusion");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        Files.createDirectories(root.resolve(".explainit/nested"));
        Files.writeString(root.resolve(".explainit/nested/Hidden.java"), "class Hidden {}\n");
        FileTraversalPolicy policy = FileTraversalPolicy.builder()
            .excludedDirectoryNames(Set.of()).excludedRelativePaths(Set.of()).build();
        CodeIndexService service = new CodeIndexService(new ProjectDiscoveryService(policy));
        CodeIndexResult result = service.index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus());
        assertTrue(service.searchSymbols(projectAt(result, ".").getId(), "Hidden").isEmpty());
        assertTrue(Files.isRegularFile(root.resolve(".explainit/code-index.sqlite")));
    }

    @Test
    void indexesEverySupportedLanguage() throws Exception {
        Path root = createRoot("languages");
        createProject(root.resolve("java"), "pom.xml", "<project/>",
            "src/App.java", "package example; class App {}");
        createProject(root.resolve("javascript"), "package.json", "{}",
            "src/app.js", "export function app() {}");
        createProject(root.resolve("typescript"), "package.json", "{}",
            "src/app.ts", "export function app(): void {}");
        createProject(root.resolve("python"), "pyproject.toml", "[project]",
            "app.py", "def app():\n    pass\n");
        createProject(root.resolve("go"), "go.mod", "module example.com/app",
            "app.go", "package app\nfunc App() {}");
        createProject(root.resolve("kotlin"), "pom.xml", "<project/>",
            "src/App.kt", "package example\nfun app() {}");
        createProject(root.resolve("csharp"), "App.csproj", "<Project/>",
            "App.cs", "namespace Example; public class App {}");

        CodeIndexResult result = new CodeIndexService().index(root);

        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus());
        assertEquals(Set.of(
            IndexedLanguage.JAVA,
            IndexedLanguage.JAVASCRIPT,
            IndexedLanguage.TYPESCRIPT,
            IndexedLanguage.PYTHON,
            IndexedLanguage.GO,
            IndexedLanguage.KOTLIN,
            IndexedLanguage.CSHARP
        ), result.getProjects().stream()
            .filter(project -> !project.isContainer())
            .flatMap(project -> project.getFiles().stream())
            .map(IndexedFile::getLanguage)
            .collect(Collectors.toSet()));
    }

    @Test
    void mixedLanguagesProduceEvidenceWhileUnsupportedTypesAreReported() throws Exception {
        Path root = createRoot("mixed-language-registry");
        createProject(root, "pom.xml", "<project/>", "src/App.java",
            "package sample;\nclass App { void javaSignal() {} }\n");
        var sources = java.util.Map.of(
            "worker.js", "export function javascriptSignal() { return 1; }\n",
            "worker.ts", "export function typescriptSignal(): number { return 1; }\n",
            "worker.py", "def pythonSignal():\n    return 1\n",
            "worker.go", "package sample\nfunc golangSignal() {}\n",
            "Worker.cs", "namespace Sample;\nclass Worker {\n  void csharpSignal() {}\n}\n",
            "Worker.kt", "package sample\nfun kotlinSignal() {}\n");
        for (var entry : sources.entrySet()) Files.writeString(root.resolve("src").resolve(entry.getKey()), entry.getValue());
        var unsupported = java.util.Map.ofEntries(
            java.util.Map.entry("native.c", "int main() { return 0; }"),
            java.util.Map.entry("native.cpp", "int main() { return 0; }"),
            java.util.Map.entry("lib.rs", "fn main() {}"),
            java.util.Map.entry("server.php", "<?php echo 'hello';"),
            java.util.Map.entry("page.html", "<main>Hello</main>"),
            java.util.Map.entry("style.css", "body { color: red; }"),
            java.util.Map.entry("page.vue", "<template>Hello</template>"),
            java.util.Map.entry("page.svelte", "<h1>Hello</h1>"),
            java.util.Map.entry("page.astro", "---\nconst x = 1;\n---\n<h1>{x}</h1>"));
        for (var entry : unsupported.entrySet()) Files.writeString(root.resolve("src").resolve(entry.getKey()), entry.getValue());
        Files.writeString(root.resolve("src/mystery.xyz"), "unknown");
        Files.writeString(root.resolve(".env"), "SYNTHETIC_SECRET_DO_NOT_INDEX=example\n");
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus(), () -> result.getIssues().stream()
            .map(issue -> issue.getCode() + ": " + issue.getRelativePath() + " " + issue.getMessage())
            .collect(Collectors.joining("\n")));
        IndexedProject project = projectAt(result, ".");
        assertEquals(7, project.getFiles().size());
        for (String file : unsupported.keySet()) {
            assertEquals(SourceParserFactory.FileType.UNSUPPORTED,
                SourceParserFactory.classify(Path.of(file)).type());
            assertTrue(result.getIssues().stream().anyMatch(issue -> issue.getRelativePath().equals("src/" + file)
                && issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE));
        }

        assertEquals(SourceParserFactory.FileType.UNKNOWN, SourceParserFactory.classify(Path.of("mystery.xyz")).type());
        assertTrue(result.getIssues().stream().anyMatch(issue -> issue.getRelativePath().equals("src/mystery.xyz")
            && issue.getMessage().contains("not recognized")));
        assertTrue(project.getFiles().stream().noneMatch(file -> file.getRelativePath().equals(".env")));
        var retriever = new IndexEvidenceRetriever(new CodeIndexService());
        for (String symbol : List.of("javaSignal", "javascriptSignal", "typescriptSignal", "pythonSignal",
            "golangSignal", "csharpSignal", "kotlinSignal")) {
            assertTrue(project.getSymbols().stream().anyMatch(value -> value.getName().equals(symbol)), symbol);
            assertTrue(retriever.retrieve(root, symbol).snippets().stream()
                .anyMatch(snippet -> snippet.content().contains(symbol)), symbol);
        }
    }

    @Test
    void registryClassifiesMetadataBeforeSourcesAndDistinguishesUnknownTypes() {
        assertEquals(SourceParserFactory.FileType.METADATA,
            SourceParserFactory.classify(Path.of("build.gradle.kts")).type());
        assertEquals(SourceParserFactory.FileType.METADATA,
            SourceParserFactory.classify(Path.of("package.json")).type());
        assertEquals(SourceParserFactory.FileType.SOURCE,
            SourceParserFactory.classify(Path.of("Feature.KTS")).type());
        assertEquals(IndexedLanguage.KOTLIN, SourceParserFactory.classify(Path.of("Feature.KTS")).language());
        assertEquals(SourceParserFactory.FileType.BINARY,
            SourceParserFactory.classify(Path.of("IMAGE.PNG")).type());
        assertEquals(SourceParserFactory.FileType.UNSUPPORTED,
            SourceParserFactory.classify(Path.of("view.vue")).type());
        assertEquals(SourceParserFactory.FileType.UNKNOWN,
            SourceParserFactory.classify(Path.of("view.unrecognized")).type());
    }

    @Test
    void extractsJavaPackageImportsNestedSymbolsAndRelationships() throws Exception {
        Path root = createRoot("java");
        createProject(root, "pom.xml", "<project/>",
            "src/example/App.java",
            "package example;\n"
                + "import java.util.List;\n"
                + "public class App extends Base implements Runnable {\n"
                + "  public void run() {}\n"
                + "  class Nested {\n"
                + "    void nested() {}\n"
                + "  }\n"
                + "}\n");

        CodeIndexService service = new CodeIndexService();
        CodeIndexResult result = service.index(root);
        IndexedProject project = projectAt(result, ".");

        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus());
        IndexedFile file = project.getFiles().stream()
            .filter(value -> value.getRelativePath().endsWith("App.java"))
            .findFirst().orElseThrow();
        assertEquals("example", file.getPackageDeclaration());
        assertEquals(List.of("java.util.List"),
            file.getImports().stream().map(IndexedImport::getModule).toList());
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App".equals(symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App.Nested".equals(symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App.run".equals(symbol.getQualifiedName())));
        assertTrue(project.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Base")
                    && relationship.getType() == IndexedRelationshipType.EXTENDS));
        assertTrue(service.findSymbol(project.getId(), "example.App.run").isPresent());
        assertEquals(List.of(file), service.searchFiles(project.getId(), "App.java"));
        assertEquals(2, service.searchSymbols(project.getId(), "Nested").size());
        assertEquals(List.of("java.util.List"),
            service.listImports(project.getId(), file.getRelativePath()).stream()
                .map(IndexedImport::getModule).toList());
        assertEquals(List.of(file),
            service.findFilesImporting(project.getId(), "java.util.List"));
    }

    @Test
    void malformedAndUnsupportedFilesArePreservedWithExplicitIssues() throws Exception {
        Path root = createRoot("malformed");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java", "public class App {");
        Files.writeString(root.resolve("notes.rb"), "puts 'hello'");

        CodeIndexResult result = new CodeIndexService().index(root);

        assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
        IndexedProject project = projectAt(result, ".");
        assertTrue(project.getFiles().stream()
            .noneMatch(file -> file.getRelativePath().equals("notes.rb")));
        assertTrue(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().endsWith("App.java")
                && file.getStatus() == IndexedFileStatus.PARTIAL));
        assertTrue(project.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == CodeIndexIssue.Code.MALFORMED_SOURCE));
        assertTrue(project.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE));
    }

    @Test
    void excludedSensitiveAndSymlinkFilesAreNotIndexed() throws Exception {
        Path root = createRoot("safety");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java", "class App {}");
        Files.createDirectories(root.resolve("node_modules/pkg"));
        Files.writeString(root.resolve("node_modules/pkg/index.js"), "secret");
        Files.writeString(root.resolve(".env"), "PASSWORD=secret");
        Path link = root.resolve("linked.java");
        try {
            Files.createSymbolicLink(link, root.resolve("src/App.java"));
        } catch (UnsupportedOperationException | SecurityException e) {
            link = null;
        }

        CodeIndexResult result = new CodeIndexService().index(root);

        IndexedProject project = projectAt(result, ".");
        assertFalse(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().contains("node_modules")));
        assertFalse(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals(".env")));
        if (link != null) {
            assertFalse(project.getFiles().stream()
                .anyMatch(file -> file.getRelativePath().equals("linked.java")));
            assertTrue(project.getIssues().stream()
                .anyMatch(issue -> issue.getCode()
                    == CodeIndexIssue.Code.SYMBOLIC_LINK_SKIPPED));
        }
    }

    @Test
    void ownershipBoundariesExcludeNestedProjectFiles() throws Exception {
        Path root = createRoot("ownership");
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("tools/child"));
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        Files.writeString(root.resolve("tools/child/go.mod"), "module example.com/child");
        Files.writeString(root.resolve("tools/child/main.go"), "package main");

        CodeIndexResult result = new CodeIndexService().index(root);

        IndexedProject parent = projectAt(result, ".");
        assertTrue(parent.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("src/Main.java")));
        assertFalse(parent.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().startsWith("tools/child")));
        assertTrue(projectAt(result, "tools/child").getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("main.go")));
    }

    @Test
    void incrementalIndexTracksNewChangedUnchangedAndDeletedFiles() throws Exception {
        Path root = createRoot("incremental");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java",
            "package example;\n"
                + "class App extends Base {\n"
                + "  void old() {}\n"
                + "}\n");
        CodeIndexService service = new CodeIndexService();

        CodeIndexResult first = service.index(root);
        String projectId = projectAt(first, ".").getId();
        assertTrue(service.findSymbol(projectId, "example.App.old").isPresent());
        assertTrue(service.lookupRelationships(projectId, "example.App").stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Base")));
        assertEquals(1, first.getNewFiles().size());
        assertEquals(0, first.getChangedFiles().size());

        CodeIndexResult unchanged = service.index(root);
        assertEquals(1, unchanged.getUnchangedFiles().size());
        assertEquals(0, unchanged.getNewFiles().size());
        assertEquals(1, projectAt(unchanged, ".").getFiles().stream()
            .filter(file -> file.getStatus() == IndexedFileStatus.UNCHANGED)
            .count());

        Files.writeString(
            root.resolve("src/App.java"),
            "package example;\n"
                + "class App extends Other {\n"
                + "  void newDeclaration() {}\n"
                + "}\n"
        );
        CodeIndexResult changed = service.index(root);
        assertEquals(1, changed.getChangedFiles().size());
        assertEquals(0, changed.getNewFiles().size());
        assertTrue(service.findSymbol(projectId, "example.App.old").isEmpty());
        assertTrue(service.findSymbol(projectId, "example.App.newDeclaration")
            .isPresent());
        assertTrue(service.searchSymbols(projectId, "old").isEmpty());
        assertTrue(service.searchSymbols(projectId, "newDeclaration").stream()
            .anyMatch(symbol ->
                symbol.getQualifiedName().equals("example.App.newDeclaration")));
        assertTrue(service.lookupRelationships(projectId, "example.App").stream()
            .noneMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Base")));
        assertTrue(service.lookupRelationships(projectId, "example.App").stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Other")));

        Files.delete(root.resolve("src/App.java"));
        CodeIndexResult deleted = service.index(root);
        assertEquals(1, deleted.getDeletedFiles().size());
        assertFalse(projectAt(deleted, ".").getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("src/App.java")));
        assertTrue(service.searchFiles(projectId, "App.java").isEmpty());
        assertTrue(service.findSymbol(projectId, "example.App.newDeclaration")
            .isEmpty());
        assertTrue(service.lookupRelationships(projectId, "example.App").isEmpty());
    }

    @Test
    void stableIdsAndHashesRemainStableAcrossRepeatedScans() throws Exception {
        Path root = createRoot("stable");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java", "class App {}");
        CodeIndexService service = new CodeIndexService();

        CodeIndexResult first = service.index(root);
        CodeIndexResult second = service.index(root);

        IndexedFile firstFile = projectAt(first, ".").getFiles().stream()
            .filter(file -> file.getRelativePath().endsWith("App.java"))
            .findFirst().orElseThrow();
        IndexedFile secondFile = projectAt(second, ".").getFiles().stream()
            .filter(file -> file.getRelativePath().endsWith("App.java"))
            .findFirst().orElseThrow();
        assertEquals(firstFile.getId(), secondFile.getId());
        assertEquals(firstFile.getHash(), secondFile.getHash());
        assertEquals(firstFile.getHash(), secondFile.getHash());
    }

    @Test
    void traversalLimitMakesIndexPartialAndKeepsSafeMetadata() throws Exception {
        Path root = createRoot("partial");
        createProject(root, "pom.xml", "<project/>",
            "App.java", "class App {}");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/Other.java"), "class Other {}");
        CodeIndexService service = new CodeIndexService(
            new ProjectDiscoveryService(
                FileTraversalPolicy.builder().maxDepth(0).build()
            )
        );

        CodeIndexResult result = service.index(root);

        assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
        assertTrue(projectAt(result, ".").getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("App.java")));
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == CodeIndexIssue.Code.MAX_DEPTH_REACHED));
    }

    @Test
    void oversizedFileIsSkippedAndTheRestIsSaved() throws Exception {
        Path root = createRoot("partial-preserve");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java",
            "package example;\n"
                + "public class App extends Base {\n"
                + "  void run() {}\n"
                + "}\n");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/Helper.java"), "class Helper {}");
        CodeIndexService service = new CodeIndexService();
        CodeIndexResult complete = service.index(root);
        String projectId = projectAt(complete, ".").getId();
        assertTrue(service.searchFiles(projectId, "App.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/App.java")));
        assertTrue(service.searchFiles(projectId, "Helper.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/Helper.java")));
        assertTrue(service.findSymbol(projectId, "example.App.run").isPresent());
        assertTrue(service.lookupRelationships(projectId, "example.App").stream()
            .anyMatch(relationship ->
                relationship.getType() == IndexedRelationshipType.EXTENDS));

        Files.writeString(
            root.resolve("src/App.java"),
            "class Changed {}\n" + " ".repeat(6 * 1024 * 1024)
        );
        CodeIndexResult partial = service.index(root);

        assertEquals(CodeIndexStatus.PARTIAL, partial.getStatus());
        assertEquals(CodeIndexStatus.PARTIAL,
            projectAt(partial, ".").getStatus());
        assertTrue(partial.getDeletedFiles().isEmpty());
        CodeIndexService restored = new CodeIndexService();
        assertEquals(1, restored.restoreProject(root).orElseThrow().getSkippedFileCount());
        assertTrue(restored.searchFiles(projectId, "Helper.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/Helper.java")));
        assertTrue(restored.findSymbol(projectId, "example.App.run").isEmpty());
        assertIssue(partial, CodeIndexIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED);
    }

    @Test
    void malformedAndUnsupportedStatesSurviveRepeatedUnchangedScans() throws Exception {
        Path root = createRoot("repeated-state");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java", "public class App {");
        Files.writeString(root.resolve("notes.rb"), "puts 'hello'");
        CodeIndexService service = new CodeIndexService();

        CodeIndexResult first = service.index(root);
        CodeIndexResult second = service.index(root);

        for (CodeIndexResult result : List.of(first, second)) {
            IndexedProject project = projectAt(result, ".");
            assertEquals(CodeIndexStatus.PARTIAL, project.getStatus());
            assertTrue(project.getFiles().stream()
                .anyMatch(file -> file.getRelativePath().endsWith("App.java")
                    && file.getStatus() == IndexedFileStatus.PARTIAL));
            assertTrue(project.getFiles().stream()
                .noneMatch(file -> file.getRelativePath().equals("notes.rb")));
            assertIssue(result, CodeIndexIssue.Code.MALFORMED_SOURCE);
            assertIssue(result, CodeIndexIssue.Code.UNSUPPORTED_FILE);
        }
    }

    @Test
    void callRelationshipsAreNotEmittedFromIdentifierNameMatches() throws Exception {
        Path root = createRoot("no-speculative-calls");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java",
            "package example;\n"
                + "class App {\n"
                + "  void caller() { other.helper(); }\n"
                + "  void helper() {}\n"
                + "}\n");

        CodeIndexResult result = new CodeIndexService().index(root);
        IndexedProject project = projectAt(result, ".");

        assertTrue(project.getRelationships().stream()
            .noneMatch(relationship ->
                relationship.getType() == IndexedRelationshipType.CALLS));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App.helper".equals(
                symbol.getQualifiedName())));
    }

    @Test
    void overloadsHaveDistinctStableIdsAndSignatures() throws Exception {
        Path root = createRoot("overloads");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java",
            "package example;\n"
                + "class App {\n"
                + "  App(int value) {}\n"
                + "  App(String value) {}\n"
                + "  void run(int value) {}\n"
                + "  void run(String value) {}\n"
                + "  <T> T generic(T value) { return value; }\n"
                + "}\n");
        CodeIndexService service = new CodeIndexService();

        CodeIndexResult first = service.index(root);
        CodeIndexResult second = service.index(root);
        IndexedProject project = projectAt(first, ".");
        List<IndexedSymbol> overloads = project.getSymbols().stream()
            .filter(symbol -> "example.App.run".equals(symbol.getQualifiedName()))
            .toList();

        assertEquals(2, overloads.size());
        assertNotEquals(overloads.get(0).getId(), overloads.get(1).getId());
        assertEquals(Set.of("(int)", "(String)"),
            overloads.stream().map(IndexedSymbol::getSignature)
                .collect(Collectors.toSet()));
        List<IndexedSymbol> repeated = projectAt(second, ".").getSymbols().stream()
            .filter(symbol -> "example.App.run".equals(symbol.getQualifiedName()))
            .toList();
        assertEquals(
            overloads.stream().map(IndexedSymbol::getId).collect(Collectors.toSet()),
            repeated.stream().map(IndexedSymbol::getId).collect(Collectors.toSet())
        );

        List<IndexedSymbol> constructors = project.getSymbols().stream()
            .filter(symbol -> "example.App.App".equals(symbol.getQualifiedName()))
            .toList();
        assertEquals(2, constructors.size());
        assertNotEquals(constructors.get(0).getId(), constructors.get(1).getId());
        assertEquals(Set.of("(int)", "(String)"),
            constructors.stream().map(IndexedSymbol::getSignature)
                .collect(Collectors.toSet()));
        List<IndexedSymbol> repeatedConstructors =
            projectAt(second, ".").getSymbols().stream()
                .filter(symbol -> "example.App.App".equals(
                    symbol.getQualifiedName()))
                .toList();
        assertEquals(
            constructors.stream().map(IndexedSymbol::getId)
                .collect(Collectors.toSet()),
            repeatedConstructors.stream().map(IndexedSymbol::getId)
                .collect(Collectors.toSet())
        );

        IndexedSymbol generic = project.getSymbols().stream()
            .filter(symbol -> "example.App.generic".equals(symbol.getQualifiedName()))
            .findFirst().orElseThrow();
        assertEquals("(T)", generic.getSignature());
        assertEquals(IndexedSymbolType.METHOD, generic.getType());

        Path sameSignatureRoot = createRoot("same-signature");
        createProject(sameSignatureRoot, "pom.xml", "<project/>",
            "src/Types.java",
            "package example;\n"
                + "class A { void run(int value) {} }\n"
                + "class B { void run(int value) {} }\n");
        CodeIndexResult sameSignature = new CodeIndexService().index(sameSignatureRoot);
        IndexedProject sameSignatureProject = projectAt(sameSignature, ".");
        IndexedSymbol aRun = sameSignatureProject.getSymbols().stream()
            .filter(symbol -> "example.A.run".equals(symbol.getQualifiedName()))
            .findFirst().orElseThrow();
        IndexedSymbol bRun = sameSignatureProject.getSymbols().stream()
            .filter(symbol -> "example.B.run".equals(symbol.getQualifiedName()))
            .findFirst().orElseThrow();
        assertNotEquals(aRun.getId(), bRun.getId());
    }

    @Test
    void incompleteDiscoveryPreservesProjectsAndCompleteDiscoveryRemovesMissing() throws Exception {
        Path root = createRoot("reconcile");
        createProject(root.resolve("one"), "pom.xml", "<project/>",
            "src/App.java", "class App {}");
        createProject(root.resolve("two"), "pom.xml", "<project/>",
            "src/App.java", "class App {}");
        CodeIndexService service = new CodeIndexService();
        CodeIndexResult complete = service.index(root);
        String oneId = projectAt(complete, "one").getId();
        String twoId = projectAt(complete, "two").getId();

        CodeIndexResult failed = service.index(tempDir.resolve("missing"));
        assertEquals(CodeIndexStatus.FAILED, failed.getStatus());
        assertTrue(service.searchFiles(oneId, "App.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/App.java")));

        Files.writeString(root.resolve("one/pom.xml"), "<project>");
        CodeIndexResult partialDiscovery = service.index(root);
        assertEquals(CodeIndexStatus.PARTIAL, partialDiscovery.getStatus());
        assertTrue(service.searchFiles(oneId, "App.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/App.java")));

        Files.delete(root.resolve("one/pom.xml"));
        Files.delete(root.resolve("one/src/App.java"));
        Files.delete(root.resolve("one/src"));
        Files.delete(root.resolve("one/.explainit/code-index.sqlite"));
        Files.delete(root.resolve("one/.explainit"));
        Files.delete(root.resolve("one"));
        CodeIndexResult removed = service.index(root);
        assertEquals(CodeIndexStatus.COMPLETE, removed.getStatus());
        assertTrue(service.searchFiles(oneId, "App.java").isEmpty());
        assertFalse(service.searchFiles(twoId, "App.java").isEmpty());
    }

    @Test
    void failedRootCanonicalizationPreservesPreviousProjectIndex() throws Exception {
        Path root = createRoot("canonicalization");
        createProject(root, "pom.xml", "<project/>",
            "src/App.java", "class App {}");
        AtomicInteger attempts = new AtomicInteger();
        CodeIndexService service = new CodeIndexService(
            new ProjectDiscoveryService(),
            Clock.systemUTC(),
            path -> {
                if (attempts.incrementAndGet() == 1) {
                    return path.toRealPath();
                }
                throw new IOException("fixture canonicalization failure");
            }
        );
        CodeIndexResult complete = service.index(root);
        String projectId = projectAt(complete, ".").getId();

        CodeIndexResult failed = service.index(root);

        assertEquals(CodeIndexStatus.FAILED, failed.getStatus());
        assertTrue(service.searchFiles(projectId, "App.java").stream()
            .anyMatch(file -> file.getRelativePath().equals("src/App.java")));
        assertTrue(service.searchSymbols(projectId, "App").stream()
            .anyMatch(symbol -> symbol.getQualifiedName().equals("App")));
    }

    @Test
    void searchIsDeterministicProjectScopedAndHandlesBlankQueries() throws Exception {
        Path root = createRoot("search");
        createProject(root.resolve("zeta"), "pom.xml", "<project/>",
            "src/App.java", "package zeta;\nimport java.util.List;\nclass App {}");
        createProject(root.resolve("alpha"), "pom.xml", "<project/>",
            "src/App.java", "package alpha;\nimport java.util.List;\nclass App {}");
        CodeIndexService service = new CodeIndexService();
        CodeIndexResult result = service.index(root);
        String zetaId = projectAt(result, "zeta").getId();
        String alphaId = projectAt(result, "alpha").getId();
        assertTrue(result.getFileChanges().stream()
            .anyMatch(change ->
                change.getProjectId().equals(alphaId)
                    && change.getRelativePath().equals("src/App.java")
                    && change.getType() == CodeIndexFileChange.Type.NEW));
        List<String> expected = List.of(alphaId, zetaId).stream().sorted().toList();

        assertEquals(expected,
            service.searchFiles(null, "App.java").stream()
                .map(IndexedFile::getProjectId).toList());
        assertEquals(expected,
            service.searchSymbols(null, "App").stream()
                .map(IndexedSymbol::getProjectId).toList());
        assertEquals(expected,
            service.findFilesImporting(null, "java.util.List").stream()
                .map(IndexedFile::getProjectId).toList());
        assertTrue(service.searchFiles(alphaId, "App.java").stream()
            .allMatch(file -> file.getProjectId().equals(alphaId)));
        assertTrue(service.searchFiles(alphaId, null).isEmpty());
        assertTrue(service.searchSymbols(alphaId, " ").isEmpty());
        assertTrue(service.listImports(null, "src/App.java").isEmpty());
        assertTrue(service.findFilesImporting(alphaId, " ").isEmpty());
    }

    @Test
    void javaExtractionHandlesMultipleInterfacesCommentsAndNestedTypes() throws Exception {
        Path root = createRoot("java-parser");
        createProject(root, "pom.xml", "<project/>",
            "src/example/App.java",
            "/* class Fake {} */\n"
                + "package example;\n"
                + "public class App\n"
                + "    extends Base\n"
                + "    implements Runnable, Serializable {\n"
                + "  public void run()\n"
                + "  {\n"
                + "  }\n"
                + "  class Nested\n"
                + "  {\n"
                + "    void nested() {}\n"
                + "  }\n"
                + "}\n");

        CodeIndexResult result = new CodeIndexService().index(root);
        IndexedProject project = projectAt(result, ".");

        assertTrue(project.getSymbols().stream()
            .noneMatch(symbol -> symbol.getName().equals("Fake")));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App.Nested".equals(
                symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "example.App.run".equals(
                symbol.getQualifiedName())));
        assertLineRange(project, "example.App", 3, 13);
        assertLineRange(project, "example.App.run", 6, 8);
        assertLineRange(project, "example.App.Nested", 9, 12);
        assertLineRange(project, "example.App.Nested.nested", 11, 11);
        assertTrue(project.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Runnable")
                    && relationship.getType() == IndexedRelationshipType.IMPLEMENTS));
        assertTrue(project.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Serializable")
                    && relationship.getType() == IndexedRelationshipType.IMPLEMENTS));
    }

    @Test
    void javascriptAndTypescriptExtractMethodsImportsAndNestedOwnership() throws Exception {
        Path root = createRoot("js-parser");
        createProject(root, "package.json", "{}",
            "src/app.ts",
            "import {Thing} from './thing';\n"
                + "export class Outer {\n"
                + "  run() {}\n"
                + "  nested = class Inner { ping() {} };\n"
                + "}\n"
                + "const text = `class Fake {}`;\n");

        CodeIndexResult result = new CodeIndexService().index(root);
        IndexedProject project = projectAt(result, ".");
        IndexedFile file = project.getFiles().stream()
            .filter(value -> value.getRelativePath().endsWith("app.ts"))
            .findFirst().orElseThrow();

        assertEquals(List.of("./thing"),
            file.getImports().stream().map(IndexedImport::getModule).toList());
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "src.app.Outer.run".equals(
                symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "src.app.Outer.Inner.ping".equals(
                symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .noneMatch(symbol -> symbol.getName().equals("Fake")));
    }

    @Test
    void javascriptDelimitersHandleRegexTemplatesStringsAndComments() throws Exception {
        Path root = createRoot("javascript-delimiters");
        createProject(root, "package.json", "{}", "src/app.ts",
            "const regex = /[/'\"{}()\\[\\]]+\\/x/gi;\n"
                + "const quotient = 10 / 2;\n"
                + "if (quotient) /[{}]/.test('x');\n"
                + "const template = `outer ${`inner ${format({ value: 1 })}`}`;\n"
                + "const text = '})]'; // } ] )\n"
                + "/* { [( */\n"
                + "export function format(value: unknown) { return value; }\n");
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus(), () -> result.getIssues().stream()
            .map(issue -> issue.getCode() + ": " + issue.getRelativePath()).collect(Collectors.joining(", ")));
        assertTrue(projectAt(result, ".").getSymbols().stream()
            .anyMatch(symbol -> symbol.getName().equals("format")));
    }

    @Test
    void javascriptUnbalancedSourceIsSavedAsPartial() throws Exception {
        Path root = createRoot("javascript-unbalanced");
        createProject(root, "package.json", "{}", "src/app.js",
            "const pattern = /[\\/{}]/;\n"
                + "const quotient = (10) / 2 / (5);\n".repeat(10)
                + "function broken() {\n");
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
        assertIssue(result, CodeIndexIssue.Code.MALFORMED_SOURCE);
        assertEquals(CodeIndexStatus.PARTIAL,
            new CodeIndexService().restoreProject(root).orElseThrow().getStatus());
    }

    @Test
    void pythonExtractsMethodsNestedFunctionsRelativeImportsAndTripleStrings() throws Exception {
        Path root = createRoot("python-parser");
        createProject(root, "pyproject.toml", "[project]",
            "pkg/app.py",
            "from .models import Thing\n"
                + "class Outer:\n"
                + "    def run(self):\n"
                + "        pass\n"
                + "    def nested(self):\n"
                + "        def inner():\n"
                + "            pass\n"
                + "\"\"\"class Fake: pass\"\"\"\n");

        CodeIndexResult result = new CodeIndexService().index(root);
        IndexedProject project = projectAt(result, ".");
        IndexedFile file = project.getFiles().stream()
            .filter(value -> value.getRelativePath().endsWith("app.py"))
            .findFirst().orElseThrow();

        assertEquals(List.of(".models"),
            file.getImports().stream().map(IndexedImport::getModule).toList());
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "pkg.app.Outer.run".equals(
                symbol.getQualifiedName())
                && symbol.getType() == IndexedSymbolType.METHOD));
        assertTrue(project.getSymbols().stream()
            .anyMatch(symbol -> "pkg.app.Outer.nested.inner".equals(
                symbol.getQualifiedName())));
        assertTrue(project.getSymbols().stream()
            .noneMatch(symbol -> symbol.getName().equals("Fake")));
    }

    @Test
    void goKotlinAndCSharpExtractReceiverNestedAndContainingTypeSymbols() throws Exception {
        Path goRoot = createRoot("go-parser");
        createProject(goRoot, "go.mod", "module example.com/app",
            "app.go",
            "package app\nimport \"fmt\"\ntype Receiver struct{}\n"
                + "func (r *Receiver) Run() {}\n");
        CodeIndexResult go = new CodeIndexService().index(goRoot);
        IndexedProject goProject = projectAt(go, ".");
        assertTrue(goProject.getSymbols().stream()
            .anyMatch(symbol -> "app.Receiver.Run".equals(
                symbol.getQualifiedName())
                && symbol.getType() == IndexedSymbolType.METHOD));
        assertEquals(List.of("fmt"),
            goProject.getFiles().stream()
                .filter(file -> file.getRelativePath().equals("app.go"))
                .findFirst().orElseThrow().getImports().stream()
                .map(IndexedImport::getModule).toList());

        Path kotlinRoot = createRoot("kotlin-parser");
        createProject(kotlinRoot, "pom.xml", "<project/>",
            "src/App.kt",
            "package example\n"
                + "open class Base\n"
                + "interface Marker\n"
                +                 "class Outer {\n"
                    + "  class Nested\n"
                    + "  fun <T> generic(value:T) {}\n"
                    + "}\n"
                + "class Child : Base(), Marker\n");
        CodeIndexResult kotlin = new CodeIndexService().index(kotlinRoot);
        IndexedProject kotlinProject = projectAt(kotlin, ".");
        assertTrue(kotlinProject.getSymbols().stream()
            .anyMatch(symbol -> "example.Outer.Nested".equals(
                symbol.getQualifiedName())));
        assertTrue(kotlinProject.getSymbols().stream()
            .anyMatch(symbol -> "example.Outer.generic".equals(
                symbol.getQualifiedName())
                && symbol.getType() == IndexedSymbolType.METHOD));
        assertTrue(kotlinProject.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Base")
                    && relationship.getType() == IndexedRelationshipType.EXTENDS));
        assertTrue(kotlinProject.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Marker")
                    && relationship.getType() == IndexedRelationshipType.IMPLEMENTS));

        Path csharpRoot = createRoot("csharp-parser");
        createProject(csharpRoot, "App.csproj", "<Project/>",
            "App.cs",
            "namespace Example;\n"
                + "public class Base {}\n"
                + "public interface Marker {}\n"
                + "public class App : Base, Marker {\n"
                + "  public App() {}\n"
                + "  public void Run() {}\n"
                + "}\n");
        CodeIndexResult csharp = new CodeIndexService().index(csharpRoot);
        IndexedProject csharpProject = projectAt(csharp, ".");
        assertTrue(csharpProject.getSymbols().stream()
            .anyMatch(symbol -> "Example.App.Run".equals(
                symbol.getQualifiedName())
                && symbol.getType() == IndexedSymbolType.METHOD));
        assertTrue(csharpProject.getSymbols().stream()
            .anyMatch(symbol -> "Example.App.App".equals(
                symbol.getQualifiedName())
                && symbol.getType() == IndexedSymbolType.CONSTRUCTOR));
        assertTrue(csharpProject.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Base")
                    && relationship.getType() == IndexedRelationshipType.EXTENDS));
        assertTrue(csharpProject.getRelationships().stream()
            .anyMatch(relationship ->
                relationship.getTargetQualifiedName().equals("Marker")
                    && relationship.getType() == IndexedRelationshipType.IMPLEMENTS));
    }

    @Test
    void setupPyGeneratedDirectoriesAndBinaryContentAreHandledSafely() throws Exception {
        Path root = createRoot("safety-corrections");
        createProject(root, "pyproject.toml", "[project]",
            "setup.py", "def setup_source():\n    pass\n");
        Files.createDirectories(root.resolve("generated"));
        Files.writeString(root.resolve("generated/Generated.java"), "class Generated {}");
        Files.createDirectories(root.resolve("src/generated"));
        Files.writeString(root.resolve("src/generated/Owned.java"), "class Owned {}");
        Files.writeString(root.resolve("Binary.java"), "class Binary \u0000 {}");

        CodeIndexResult result = new CodeIndexService().index(root);
        IndexedProject project = projectAt(result, ".");

        assertTrue(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("setup.py")
                && file.getLanguage() == IndexedLanguage.PYTHON));
        assertTrue(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("src/generated/Owned.java")));
        assertFalse(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("generated/Generated.java")));
        assertFalse(project.getFiles().stream()
            .anyMatch(file -> file.getRelativePath().equals("Binary.java")));
        assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
        assertIssue(result, CodeIndexIssue.Code.FILE_UNREADABLE);
    }

    @Test
    void skipsAssetsAndUnsupportedFilesWithoutAffectingCompleteIncrementalSnapshots() throws Exception {
        Path root = createRoot("mixed-assets");
        createProject(root, "package.json", "{\"name\":\"mixed\"}", "src/main.js",
            "import { run } from './worker';\nrun();\n");
        Files.writeString(root.resolve("src/worker.ts"), "export function run() { return 1; }\n");
        Files.writeString(root.resolve("src/Page.astro"), "---\nimport Widget from './Widget.astro';\n---\n<Widget />\n");
        for (String name : List.of("logo.svg", "style.css", "server.php", "guide.mdoc", "unknown.xyz")) {
            Files.writeString(root.resolve("src").resolve(name), "unsupported");
        }
        for (String name : List.of("image.png", "photo.avif", "image.webp", "font.woff2", "movie.mp4", "icon.ico")) {
            Files.write(root.resolve("src").resolve(name), new byte[] {(byte) 0xff, 0, (byte) 0xfe});
        }
        Files.write(root.resolve("src/movie.mp4"), new byte[6 * 1024 * 1024]);

        CodeIndexResult first = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, first.getStatus());
        IndexedProject project = projectAt(first, ".");
        assertEquals(Set.of("src/main.js", "src/worker.ts"),
            project.getFiles().stream().map(IndexedFile::getRelativePath).collect(Collectors.toSet()));
        assertEquals(6, project.getIssues().stream()
            .filter(issue -> issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE).count());
        assertEquals(6, project.getIssues().stream()
            .filter(issue -> issue.getCode() == CodeIndexIssue.Code.BINARY_FILE_SKIPPED).count());
        assertTrue(new SourceChunker().chunk(root, project).stream()
            .allMatch(chunk -> chunk.relativePath().endsWith(".js") || chunk.relativePath().endsWith(".ts")));
        assertTrue(new CodeIndexService().restoreProject(root).isPresent());

        Files.write(root.resolve("src/image.png"), new byte[] {(byte) 0x80});
        Files.writeString(root.resolve("src/Page.astro"), "<main>Changed</main>\n");
        CodeIndexResult second = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, second.getStatus());
        assertEquals(2, second.getUnchangedFiles().size());
        assertTrue(second.getChangedFiles().isEmpty());
        assertTrue(second.getDeletedFiles().isEmpty());
    }

    @Test
    void invalidUtf8SourceIsSkippedInASavedPartialSnapshot() throws Exception {
        Path root = createRoot("unreadable-source");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        CodeIndexResult complete = new CodeIndexService().index(root);
        String id = projectAt(complete, ".").getId();
        Files.write(root.resolve("src/App.java"), new byte[] {(byte) 0xff, (byte) 0xfe});

        CodeIndexResult partial = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.PARTIAL, partial.getStatus());
        assertIssue(partial, CodeIndexIssue.Code.FILE_UNREADABLE);
        CodeIndexService restored = new CodeIndexService();
        assertEquals(CodeIndexStatus.PARTIAL, restored.restoreProject(root).orElseThrow().getStatus());
        assertTrue(restored.findSymbol(id, "App").isEmpty());
    }

    @Test
    void inaccessibleSourceIsReportedAsPartialWhenPermissionsAreEnforced() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
            Files.getFileStore(tempDir).supportsFileAttributeView("posix"));
        Path root = createRoot("inaccessible-source");
        createProject(root, "pom.xml", "<project/>", "src/App.java", "class App {}\n");
        Path source = root.resolve("src/App.java");
        Set<java.nio.file.attribute.PosixFilePermission> original = Files.getPosixFilePermissions(source);
        try {
            Files.setPosixFilePermissions(source, Set.of());
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(source));
            CodeIndexResult result = new CodeIndexService().index(root);
            assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
            assertIssue(result, CodeIndexIssue.Code.FILE_UNREADABLE);
        } finally {
            Files.setPosixFilePermissions(source, original);
        }
    }

    private Path createRoot(String name) throws Exception {
        Path root = tempDir.resolve(name);
        Files.createDirectories(root);
        return root;
    }

    private void createProject(
        Path projectRoot,
        String marker,
        String markerContent,
        String sourcePath,
        String sourceContent
    ) throws Exception {
        Files.createDirectories(projectRoot);
        Files.writeString(projectRoot.resolve(marker), markerContent);
        Path source = projectRoot.resolve(sourcePath);
        Files.createDirectories(source.getParent());
        Files.writeString(source, sourceContent);
    }

    private IndexedProject projectAt(CodeIndexResult result, String relativePath) {
        return result.getProjects().stream()
            .filter(project -> relativePath.equals(project.getRelativePath()))
            .findFirst()
            .orElseThrow();
    }

    private void assertIssue(CodeIndexResult result, CodeIndexIssue.Code code) {
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == code),
            "Missing issue " + code);
    }

    private void assertLineRange(
        IndexedProject project,
        String qualifiedName,
        int startLine,
        int endLine
    ) {
        IndexedSymbol symbol = project.getSymbols().stream()
            .filter(value -> qualifiedName.equals(value.getQualifiedName()))
            .findFirst().orElseThrow();
        assertEquals(startLine, symbol.getStartLine());
        assertEquals(endLine, symbol.getEndLine());
    }
}
