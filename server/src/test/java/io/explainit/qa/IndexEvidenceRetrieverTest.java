package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class IndexEvidenceRetrieverTest {
    @TempDir Path tempDir;

    @Test
    void retrievesIndexedSourceWithExactLinesAndRejectsIrrelevantQueries() throws Exception {
        Path root = project("project", "AuthController.java",
            "package sample;\n"
                + "class AuthController {\n"
                + "    void login() {\n"
                + "        verifyPassword();\n"
                + "    }\n"
                + "}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        EvidenceRetriever retriever = new IndexEvidenceRetriever(new CodeIndexService());
        EvidenceRetriever.Result result = retriever.retrieve(root, "How does authentication work?");
        assertFalse(result.snippets().isEmpty());
        EvidenceRetriever.Snippet snippet = result.snippets().get(0);
        assertEquals("src/AuthController.java", snippet.path());
        assertEquals("src/AuthController.java:1-6", snippet.citation());
        assertTrue(snippet.content().contains("3:     void login() {"));
        assertTrue(snippet.content().contains("4:         verifyPassword();"));
        assertTrue(retriever.retrieve(root, "quantum banana").snippets().isEmpty());
    }

    @Test
    void detectsSourceBodyMatchesEvenWithoutMatchingSymbols() throws Exception {
        Path root = project("body", "Worker.java",
            "class Worker {\n    void run() {\n        setupDatabase();\n    }\n}\n");
        new CodeIndexService().index(root);
        EvidenceRetriever.Result result = new IndexEvidenceRetriever(new CodeIndexService())
            .retrieve(root, "Where is the database configured?");
        assertEquals(1, result.snippets().size());
        assertTrue(result.snippets().get(0).content().contains("setupDatabase"));
    }

    @Test
    void architectureQuestionRetrievesVerifiedStructuralEvidence() throws Exception {
        Path root = project("architecture", "Controller.java",
            "import sample.Service;\nclass Controller {\n    Service service;\n}\n");
        Files.writeString(root.resolve("src/Service.java"), "package sample;\nclass Service {}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        EvidenceRetriever retriever = new IndexEvidenceRetriever(new CodeIndexService());
        EvidenceRetriever.Result result = retriever.retrieve(root, "what is the architecture of this project?");
        assertTrue(result.snippets().stream().anyMatch(snippet ->
            snippet.path().equals("src/Controller.java") && snippet.content().contains("import sample.Service;")));
        Files.writeString(root.resolve("src/Controller.java"), "class Changed {}\n");
        EvidenceRetriever.Result stale = retriever.retrieve(root, "what is the architecture of this project?");
        assertTrue(stale.snippets().stream().noneMatch(snippet -> snippet.path().equals("src/Controller.java")));
        assertTrue(stale.warnings().stream().anyMatch(warning -> warning.contains("changed")));
    }

    @Test
    void structureQuestionsIncludeManifestAndEntryEvidenceWithoutIndexingAstro() throws Exception {
        Path root = tempDir.resolve("site");
        Files.createDirectories(root.resolve("src/pages"));
        Files.writeString(root.resolve("package.json"), "{\n  \"scripts\": { \"dev\": \"astro dev\" }\n}\n");
        Files.writeString(root.resolve("astro.config.mjs"), "export default {};\n");
        Files.writeString(root.resolve("src/pages/index.astro"), "---\nimport Home from '../Home.js';\n---\n<Home />\n");
        Files.writeString(root.resolve("src/Home.js"), "export default function Home() {}\n");
        Files.writeString(root.resolve(".env"), "SECRET=do-not-expose\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        var result = new IndexEvidenceRetriever(new CodeIndexService())
            .retrieve(root, "What are the entry points of this project?");
        assertTrue(result.snippets().stream().anyMatch(s -> s.path().equals("package.json")
            && s.content().contains("\"scripts\"")));
        assertTrue(result.snippets().stream().anyMatch(s -> s.path().equals("astro.config.mjs")));
        assertTrue(result.snippets().stream().anyMatch(s -> s.path().equals("src/pages/index.astro")
            && s.content().contains("import Home")));
        assertTrue(result.snippets().stream().noneMatch(s -> s.content().contains("do-not-expose")));
        assertTrue(result.warnings().stream().anyMatch(s -> s.contains("not indexed")));
    }

    @Test
    void excludesChangedAndMissingFilesAndReportsStaleness() throws Exception {
        Path root = project("stale", "Login.java", "class Login { void login() {} }\n");
        new CodeIndexService().index(root);
        Files.writeString(root.resolve("src/Login.java"), "class Login { void changed() {} }\n");
        EvidenceRetriever.Result stale = new IndexEvidenceRetriever(new CodeIndexService())
            .retrieve(root, "login");
        assertTrue(stale.snippets().isEmpty());
        assertTrue(stale.warnings().stream().anyMatch(value -> value.contains("changed")));
        Files.delete(root.resolve("src/Login.java"));
        EvidenceRetriever.Result missing = new IndexEvidenceRetriever(new CodeIndexService())
            .retrieve(root, "login");
        assertTrue(missing.snippets().isEmpty());
        assertFalse(missing.warnings().isEmpty());
    }

    @Test
    void reportsMissingAndPartialIndexes() throws Exception {
        Path root = project("missing", "App.java", "class App {}\n");
        EvidenceRetriever retriever = new IndexEvidenceRetriever(new CodeIndexService());
        assertThrows(IndexUnavailableException.class, () -> retriever.retrieve(root, "app"));
        Files.writeString(root.resolve("src/App.java"), "class App {\n");
        assertEquals(CodeIndexStatus.PARTIAL, new CodeIndexService().index(root).getStatus());
        assertTrue(retriever.retrieve(root, "app").warnings()
            .contains("Index is partial (1 files skipped)"));
    }

    @Test
    void isolatesProjectsEvenWhenIndexedTogether() throws Exception {
        Path root = tempDir.resolve("portfolio");
        Path one = project("portfolio/one", "Login.java", "class Login { void auth() {} }\n");
        Path two = project("portfolio/two", "Login.java", "class Login { void authOther() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        EvidenceRetriever retriever = new IndexEvidenceRetriever(new CodeIndexService());
        EvidenceRetriever.Result first = retriever.retrieve(one, "auth");
        EvidenceRetriever.Result second = retriever.retrieve(two, "auth");
        assertTrue(first.snippets().get(0).content().contains("void auth()"));
        assertFalse(first.snippets().get(0).content().contains("authOther"));
        assertTrue(second.snippets().get(0).content().contains("authOther"));
    }

    @Test
    void excludesAProjectCreatedAfterTheSnapshot() throws Exception {
        Path root = project("ownership", "Parent.java", "class Parent {}\n");
        Files.createDirectories(root.resolve("nested"));
        Files.writeString(root.resolve("nested/Login.java"), "class Login { void auth() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        Files.writeString(root.resolve("nested/pom.xml"), "<project/>");
        EvidenceRetriever.Result result = new IndexEvidenceRetriever(new CodeIndexService()).retrieve(root, "auth");
        assertTrue(result.snippets().isEmpty());
        assertTrue(result.warnings().stream().anyMatch(value -> value.contains("ownership changed")));
    }

    @Test
    void multipleScanRootsRequireAnUnambiguousProjectSnapshot() throws Exception {
        Path root = project("group/one", "Login.java", "class Login { void login() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(tempDir).getStatus());
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(tempDir.resolve("group")).getStatus());
        EvidenceRetriever retriever = new IndexEvidenceRetriever(new CodeIndexService());
        assertThrows(IndexUnavailableException.class, () -> retriever.retrieve(root, "login"));
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        assertFalse(retriever.retrieve(root, "login").snippets().isEmpty());
    }

    @Test
    void rejectsCorruptStoredIndexes() throws Exception {
        Path root = project("corrupt", "Login.java", "class Login { void login() {} }\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        Files.writeString(root.resolve(".explainit/code-index.sqlite"), "corrupt");
        assertThrows(IndexUnavailableException.class, () ->
            new IndexEvidenceRetriever(new CodeIndexService()).retrieve(root, "login"));
    }

    private Path project(String name, String file, String source) throws Exception {
        Path root = tempDir.resolve(name);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src").resolve(file), source);
        return root;
    }
}
