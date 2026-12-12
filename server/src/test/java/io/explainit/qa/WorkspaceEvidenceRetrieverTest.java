package io.explainit.qa;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceEvidenceRetrieverTest {
    private final EvidenceRetriever single = (directory, question) -> {
        String name = directory.getFileName().toString();
        if (name.equals("empty")) throw new IndexUnavailableException("none");
        return new EvidenceRetriever.Result(
            List.of(new EvidenceRetriever.Snippet("src/" + name + ".py", 1, 1, "1: x")), List.of());
    };
    private final WorkspaceEvidenceRetriever workspace =
        new WorkspaceEvidenceRetriever(single, root -> List.of("api", "web", "empty"));

    @Test
    void mergesProjectsWithPrefixedPathsAndSkipsUnindexedOnes() throws Exception {
        var result = workspace.retrieve(Path.of("root"), "what do these do?");
        assertEquals(List.of("api/src/api.py", "web/src/web.py"),
            result.snippets().stream().map(EvidenceRetriever.Snippet::path).toList());
        assertTrue(result.warnings().get(0).contains("1 project(s)"));
    }

    @Test
    void narrowsToTheNamedProject() throws Exception {
        assertEquals(List.of("web/src/web.py"), workspace.retrieve(Path.of("root"), "How does web work?")
            .snippets().stream().map(EvidenceRetriever.Snippet::path).toList());
    }

    @Test
    void refusesToAnswerAboutAnotherProjectWhenTheNamedOneIsNotIndexed(
        @org.junit.jupiter.api.io.TempDir Path folder) throws Exception {
        java.nio.file.Files.createDirectory(folder.resolve("pytool"));
        var error = assertThrows(IndexUnavailableException.class,
            () -> workspace.retrieve(folder, "How does pytool work?"));
        assertTrue(error.getMessage().contains("pytool"));
    }

    @Test
    void reportsWhenNothingIsIndexed() {
        var none = new WorkspaceEvidenceRetriever(single, root -> List.of("empty"));
        assertThrows(IndexUnavailableException.class, () -> none.retrieve(Path.of("root"), "q"));
    }
}
