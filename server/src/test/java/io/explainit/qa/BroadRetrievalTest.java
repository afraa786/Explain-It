package io.explainit.qa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.explainit.indexing.CodeIndexService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BroadRetrievalTest {
    @TempDir Path root;

    private void write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<String> paths(String question) throws Exception {
        return new IndexEvidenceRetriever(new CodeIndexService()).retrieve(root, question).snippets().stream()
            .map(EvidenceRetriever.Snippet::path).toList();
    }

    @Test
    void noiseIsExcludedAndTestsOnlyWhenAsked() {
        for (String path : List.of(".github/hook.mjs", "a/.bolt/x.json", "package-lock.json", "dist/app.js",
            "mvnw", "mvnw.cmd", "web/app.min.js", "src/test/java/AppTest.java", "test/a.test.js")) {
            assertTrue(EvidenceFilter.excluded(path, "what is the architecture"), path);
        }
        for (String path : List.of("src/main/java/App.java", "package.json", "src/attest/Latest.java")) {
            assertFalse(EvidenceFilter.excluded(path, "what is the architecture"), path);
        }
        assertFalse(EvidenceFilter.excluded("src/test/java/AppTest.java", "how does the test setup work"));
        assertTrue(EvidenceFilter.isBroad("how does login work"));
        assertFalse(EvidenceFilter.isBroad("where is the password hashed"));
    }

    @Test
    void broadQuestionsLeadWithReadmeAndEntryFilesNotNoise() throws Exception {
        write("pom.xml", "<project/>");
        write("README.md", "# Shop\n\nThe shop sells things.\n");
        write("src/main/java/a/ShopApplication.java", "package a;\nclass ShopApplication { void start() {} }\n");
        write("src/test/java/a/ArchitectureTest.java", "package a;\nclass ArchitectureTest { void architecture() {} }\n");
        write(".github/modernize/hook.mjs", "export function architecture() {}\n");
        assertEquals(io.explainit.indexing.CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());

        List<String> broad = paths("what is the architecture used");
        assertEquals("README.md", broad.get(0), broad.toString());
        assertTrue(broad.contains("src/main/java/a/ShopApplication.java"), broad.toString());
        assertFalse(broad.stream().anyMatch(path -> path.startsWith(".github") || path.contains("Test")), broad.toString());
        // A specific question still searches everything, as before.
        assertTrue(paths("architecture test").stream().anyMatch(path -> path.contains("ArchitectureTest"))
            || paths("where is ArchitectureTest").stream().anyMatch(path -> path.contains("ArchitectureTest")));
    }
}
