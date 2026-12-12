package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.SemanticIndexer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class IndexOutputTest {
    @TempDir Path root;

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private int index(String... options) {
        CommandLine command = new CommandLine(new IndexCommand(new CodeIndexService(),
            () -> (directory, project, progress) -> {
                progress.accept(new SemanticIndexer.Progress(4, 0, 2));
                progress.accept(new SemanticIndexer.Progress(4, 0, 4));
                return new SemanticIndexer.Progress(4, 0, 4);
            }));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));
        String[] args = java.util.Arrays.copyOf(options, options.length + 1);
        args[options.length] = root.toString();
        return command.execute(args);
    }

    private void project() throws Exception {
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("App.java"), "class App {}\n");
        Files.writeString(root.resolve("run.ps1"), "echo\n");
        Files.writeString(root.resolve("style.css"), "a{}\n");
    }

    @Test
    void unsupportedFilesAreOneLineAndProgressGoesToStandardError() throws Exception {
        project();
        assertEquals(0, index());
        String text = out.toString();
        assertFalse(text.contains("[UNSUPPORTED_FILE]"), text);
        assertTrue(text.contains("2 files not indexed (unsupported types: .ps1, .css). Use --verbose"), text);
        assertTrue(text.contains("Index COMPLETE: 1 projects, 1 files, 1 symbols, 0 problems."), text);
        assertFalse(text.contains("Embedding "), text);
        assertTrue(err.toString().contains("files"), err.toString());
        assertTrue(err.toString().contains("Embedding 1 files... 50%"), err.toString());
        assertTrue(err.toString().contains("Embedding 1 files... 100%"), err.toString());
    }

    @Test
    void verboseListsThemAndProblemsComeFirst() throws Exception {
        project();
        Files.writeString(root.resolve("Broken.java"), "class Broken {\n");
        index("--verbose");
        String text = out.toString();
        assertTrue(text.contains("[UNSUPPORTED_FILE] run.ps1"), text);
        int problem = text.indexOf("[MALFORMED_SOURCE] Broken.java");
        assertTrue(problem > 0 && problem < text.indexOf("[UNSUPPORTED_FILE]"), text);
        assertTrue(text.strip().endsWith("1 problems."), text);
        assertTrue(text.contains("Index PARTIAL:"), text);
    }
}
