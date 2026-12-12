package io.explainit.cli;

import io.explainit.service.ProjectScanService;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class BoundedScanTest {
    @TempDir
    Path temp;

    @Test
    void listsJavaNodeAndPythonAndNeverEntersNodeModules() throws Exception {
        write("japp/pom.xml", "<project/>");
        write("japp/server/src/Main.java", "class Main {}");
        write("napp/package.json", "{}");
        write("napp/node_modules/a/b/c/d/package.json", "{}");
        write("napp/node_modules/a/b/c/d/x.rb", "puts 1");
        write("papp/requirements.txt", "flask\n");
        BoundedScan.Outcome outcome = run(4, 50, Duration.ofSeconds(30));
        assertEquals(List.of("japp", "napp", "papp"),
            outcome.inventory().projects().stream().map(ProjectInventory.Project::path).toList());
        assertFalse(outcome.inventory().languages().containsKey("Ruby"));
        assertEquals(1, outcome.inventory().languages().get("Java"));
    }

    @Test
    void depthLimitAndMaxProjectsAreReported() throws Exception {
        write("a/b/c/d/e/deep/package.json", "{}");
        assertTrue(run(4, 50, Duration.ofSeconds(30)).skipped().toString().contains("--max-depth 4"));
        assertEquals(1, run(8, 50, Duration.ofSeconds(30)).inventory().projects().size());
        write("one/package.json", "{}");
        write("two/package.json", "{}");
        BoundedScan.Outcome limited = run(8, 1, Duration.ofSeconds(30));
        assertEquals(1, limited.inventory().projects().size());
        assertTrue(limited.skipped().toString().contains("Reached --max-projects 1"));
    }

    @Test
    void slowProjectIsSkippedAndTheOthersStillScan() throws Exception {
        write("fast/package.json", "{}");
        write("slow/package.json", "{}");
        var real = BoundedScan.analyzer(Duration.ofSeconds(30));
        BoundedScan.Outcome outcome = BoundedScan.run(temp, 4, 50, Duration.ofSeconds(3), real, root -> {
            if (root.endsWith("slow")) {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            return real.apply(root);
        }, new PrintWriter(new StringWriter()));
        assertEquals(List.of("fast"),
            outcome.inventory().projects().stream().map(ProjectInventory.Project::path).toList());
        assertTrue(outcome.skipped().contains("slow: timed out after 3s"));
    }

    @Test
    void linkLoopDoesNotHang() throws Exception {
        write("app/package.json", "{}");
        Files.createDirectories(temp.resolve("loose"));
        Path link = temp.resolve("loose/back");
        boolean created = System.getProperty("os.name").startsWith("Windows")
            ? new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), temp.toString()).start().waitFor() == 0
            : Files.createSymbolicLink(link, temp) != null;
        Assumptions.assumeTrue(created, "could not create a link or junction");
        try {
            assertEquals(1, run(20, 50, Duration.ofSeconds(30)).inventory().projects().size());
        } finally {
            Files.delete(link);
        }
    }

    @Test
    void jsonStdoutHasNoProgressText() throws Exception {
        write("app/package.json", "{}");
        write("other/requirements.txt", "flask\n");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        CommandLine command = new CommandLine(new ScanCommand(new ProjectScanService(),
            new ScanCacheService(temp.resolve("cache"))));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));
        assertEquals(0, command.execute("--json", temp.toString()), err.toString());
        JsonNode json = new ObjectMapper().readTree(out.toString());
        assertEquals(2, json.path("projects").size());
        assertTrue(json.path("skipped").isArray());
        assertTrue(out.toString().strip().startsWith("{"));
        assertTrue(err.toString().contains("[2/2]"));
    }

    @Test
    void oneFailingProjectDoesNotBlockFolderIndexing() throws Exception {
        write("good/package.json", "{}");
        write("good/app.js", "function a() {}\n");
        write("bad/package.json", "{ not json");
        write("bad/app.js", "function b() {}\n");
        StringWriter out = new StringWriter();
        CommandLine command = new CommandLine(new IndexCommand(new io.explainit.indexing.CodeIndexService(),
            () -> (root, project, progress) -> new io.explainit.indexing.SemanticIndexer.Progress(0, 0, 0)));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(out, true));
        assertEquals(1, command.execute(temp.toString()));
        assertTrue(Files.exists(temp.resolve("good/.explainit/code-index.sqlite")), out.toString());
        assertTrue(out.toString().contains("Folder summary: 2 project(s), 1 failed"), out.toString());
        assertTrue(out.toString().contains("Failed: bad"), out.toString());
    }

    private BoundedScan.Outcome run(int depth, int projects, Duration timeout) {
        var analyzer = BoundedScan.analyzer(timeout);
        return BoundedScan.run(temp, depth, projects, timeout, analyzer, analyzer,
            new PrintWriter(new StringWriter()));
    }

    private void write(String relative, String content) throws IOException {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
