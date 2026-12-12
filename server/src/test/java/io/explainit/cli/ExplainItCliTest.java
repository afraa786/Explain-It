package io.explainit.cli;

import io.explainit.discovery.DiscoveryStatus;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.service.ProjectScanService;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.SemanticIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExplainItCliTest {

    @TempDir
    Path tempDir;

    @Test
    void indexCommandPersistsAcrossCliInstancesAndReportsStorageFailures() throws Exception {
        Path root = tempDir.resolve("indexed");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}\n");
        StringWriter first = new StringWriter();
        StringWriter errors = new StringWriter();
        assertEquals(0, commandLine(first, errors).execute("index", root.toString()));
        assertTrue(first.toString().contains("Index status: COMPLETE"));
        assertTrue(first.toString().contains("new=1"));
        StringWriter second = new StringWriter();
        assertEquals(0, commandLine(second, new StringWriter()).execute("index", root.toString()));
        assertTrue(second.toString().contains("unchanged=1"));
        assertTrue(Files.isRegularFile(root.resolve(".explainit/code-index.sqlite")));

        Files.writeString(root.resolve(".explainit/code-index.sqlite"), "corrupt");
        StringWriter failed = new StringWriter();
        assertEquals(1, commandLine(failed, new StringWriter()).execute("index", root.toString()));
        assertTrue(failed.toString().contains("INDEX_STORAGE_FAILED"));
        assertEquals(2, commandLine(new StringWriter(), new StringWriter())
            .execute("index", tempDir.resolve("missing").toString()));
    }

    @Test
    void indexCommandReturnsFailureWhenOneProjectFails() throws Exception {
        Path root = tempDir.resolve("portfolio");
        for (String name : List.of("one", "two")) {
            Path project = root.resolve(name);
            Files.createDirectories(project);
            Files.writeString(project.resolve("pom.xml"), "<project/>");
            Files.writeString(project.resolve("App.java"), "class App {}\n");
        }
        assertEquals(0, commandLine(new StringWriter(), new StringWriter()).execute("index", root.toString()));
        Files.writeString(root.resolve("one/.explainit/code-index.sqlite"), "corrupt");
        StringWriter output = new StringWriter();
        assertEquals(1, commandLine(output, new StringWriter()).execute("index", root.toString()));
        assertTrue(output.toString().contains("Index status: PARTIAL"));
        assertTrue(output.toString().contains("INDEX_STORAGE_FAILED"));
    }

    @Test
    void scanCommandAnalyzesAValidDirectory() throws Exception {
        Path root = tempDir.resolve("project");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        StringWriter output = new StringWriter();
        StringWriter errors = new StringWriter();

        int exitCode = commandLine(output, errors).execute("scan", root.toString());

        assertEquals(0, exitCode);
        assertTrue(output.toString().contains("Scanning:"));
        assertTrue(output.toString().contains("Scan status: COMPLETE"));
        assertTrue(output.toString().contains("Projects: discovered=1"));
        assertTrue(output.toString().contains("project"));
        assertTrue(errors.toString().contains("Discovering projects..."));
    }

    @Test
    void scanCommandRejectsMissingAndNonDirectoryPaths() throws Exception {
        StringWriter missingOutput = new StringWriter();
        StringWriter missingErrors = new StringWriter();
        int missingExit = commandLine(missingOutput, missingErrors).execute(
            "scan",
            tempDir.resolve("missing").toString()
        );

        assertEquals(2, missingExit);
        assertTrue(missingErrors.toString().contains("Directory does not exist"));

        Path file = tempDir.resolve("file.txt");
        Files.writeString(file, "not a directory");
        StringWriter fileOutput = new StringWriter();
        StringWriter fileErrors = new StringWriter();
        int fileExit = commandLine(fileOutput, fileErrors).execute(
            "scan",
            file.toString()
        );

        assertEquals(2, fileExit);
        assertTrue(fileErrors.toString().contains("Path is not a directory"));
    }

    @Test
    void cliShowsHelpWhenRequested() {
        StringWriter output = new StringWriter();
        StringWriter errors = new StringWriter();

        int exitCode = commandLine(output, errors).execute("--help");

        assertEquals(0, exitCode);
        assertTrue(output.toString().contains("Usage: explainit"));
        assertTrue(output.toString().contains("scan"));
        assertTrue(output.toString().contains("projects"));
        assertTrue(output.toString().contains("doctor"));
        assertTrue(output.toString().contains("ask"));
        assertEquals("", errors.toString());
    }

    @Test
    void cliVersionUsesFilteredProjectMetadata() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = ExplainItCli.class.getResourceAsStream("version.properties")) {
            assertNotNull(input);
            properties.load(input);
        }
        String version = properties.getProperty("version");
        assertNotNull(version);
        assertFalse(version.contains("@"));
        StringWriter output = new StringWriter();
        assertEquals(0, commandLine(output, new StringWriter()).execute("--version"));
        assertEquals("explainit " + version, output.toString().trim());
    }

    @Test
    void cliCanUseLauncherSelectedLocalScanCache() throws Exception {
        Path root = tempDir.resolve("project");
        Files.createDirectories(root);
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Path cache = root.resolve(".explainit");
        String old = System.getProperty("explainit.cache.directory");
        try {
            System.setProperty("explainit.cache.directory", cache.toString());
            assertEquals(0, ExplainItCli.run(new String[] { "scan", root.toString() },
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())));
            assertTrue(Files.isRegularFile(cache.resolve("latest-scan.json")));
            StringWriter output = new StringWriter();
            assertEquals(0, ExplainItCli.run(new String[] { "projects" },
                new PrintWriter(output), new PrintWriter(new StringWriter())));
            assertTrue(output.toString().contains("project"));
        } finally {
            if (old == null) System.clearProperty("explainit.cache.directory");
            else System.setProperty("explainit.cache.directory", old);
        }
    }

    @Test
    void separateCliInstancesPersistAndListLatestProjects() throws Exception {
        Path root = tempDir.resolve("cached-project");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        ScanCacheService cache = new ScanCacheService(
            tempDir.resolve(".explainit")
        );

        StringWriter scanOutput = new StringWriter();
        StringWriter scanErrors = new StringWriter();
        int scanExit = ExplainItCli.commandLine(
            new ProjectScanService(),
            cache
        ).execute("scan", root.toString());

        assertEquals(0, scanExit);
        assertTrue(Files.exists(cache.getCacheFile()));

        StringWriter projectsOutput = new StringWriter();
        StringWriter projectsErrors = new StringWriter();
        CommandLine projectsCli = ExplainItCli.commandLine(
            new ProjectScanService(),
            cache
        );
        projectsCli.setOut(new PrintWriter(projectsOutput));
        projectsCli.setErr(new PrintWriter(projectsErrors));
        int projectsExit = projectsCli.execute("projects");

        assertEquals(0, projectsExit, projectsErrors.toString());
        assertTrue(projectsOutput.toString().contains("Latest scan: cached-project"));
        assertTrue(projectsOutput.toString().contains("Projects: discovered=1"));
        assertTrue(projectsOutput.toString().contains(
            "- cached-project [.]" 
        ));
        assertEquals("", projectsErrors.toString());
    }

    @Test
    void failedScanDoesNotDestroyPreviousSuccessfulCache() throws Exception {
        Path root = tempDir.resolve("successful");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        ScanCacheService cache = new ScanCacheService(
            tempDir.resolve(".explainit")
        );
        assertEquals(
            0,
            ExplainItCli.commandLine(new ProjectScanService(), cache)
                .execute("scan", root.toString())
        );

        ProjectScanService failingScan = mock(ProjectScanService.class);
        ProjectScanResult failed = new ProjectScanResult(
            ProjectScanStatus.FAILED,
            DiscoveryStatus.FAILED,
            "failed",
            null,
            Instant.now(),
            Instant.now(),
            0,
            new ProjectScanSummary(0, 0, 0, 0, 0, 0, 0),
            List.of(),
            List.of()
        );
        when(failingScan.scan(any(Path.class))).thenReturn(failed);
        StringWriter failedOutput = new StringWriter();
        StringWriter failedErrors = new StringWriter();
        CommandLine failedCli = ExplainItCli.commandLine(failingScan, cache);
        failedCli.setOut(new PrintWriter(failedOutput));
        failedCli.setErr(new PrintWriter(failedErrors));

        assertEquals(1, failedCli.execute("scan", root.toString()));

        StringWriter projectsOutput = new StringWriter();
        StringWriter projectsErrors = new StringWriter();
        CommandLine projectsCli = ExplainItCli.commandLine(
            new ProjectScanService(),
            cache
        );
        projectsCli.setOut(new PrintWriter(projectsOutput));
        projectsCli.setErr(new PrintWriter(projectsErrors));
        assertEquals(
            0,
            projectsCli.execute("projects"),
            projectsErrors.toString()
        );
        assertTrue(projectsOutput.toString().contains("Latest scan: successful"));
    }

    @Test
    void missingAndMalformedCachesProduceUsefulMessages() throws Exception {
        ScanCacheService missingCache = new ScanCacheService(
            tempDir.resolve("missing-cache")
        );
        StringWriter missingOutput = new StringWriter();
        StringWriter missingErrors = new StringWriter();
        CommandLine missingCli = ExplainItCli.commandLine(
            new ProjectScanService(),
            missingCache
        );
        missingCli.setOut(new PrintWriter(missingOutput));
        missingCli.setErr(new PrintWriter(missingErrors));

        assertEquals(1, missingCli.execute("projects"));
        assertTrue(missingErrors.toString().contains("No previous scan"));

        ScanCacheService malformedCache = new ScanCacheService(
            tempDir.resolve("malformed-cache")
        );
        Files.createDirectories(malformedCache.getCacheFile().getParent());
        Files.writeString(malformedCache.getCacheFile(), "{not-json");
        StringWriter malformedOutput = new StringWriter();
        StringWriter malformedErrors = new StringWriter();
        CommandLine malformedCli = ExplainItCli.commandLine(
            new ProjectScanService(),
            malformedCache
        );
        malformedCli.setOut(new PrintWriter(malformedOutput));
        malformedCli.setErr(new PrintWriter(malformedErrors));

        assertEquals(1, malformedCli.execute("projects"));
        assertTrue(malformedErrors.toString().contains("malformed or unreadable"));
    }

    private CommandLine commandLine(StringWriter output, StringWriter errors) {
        CommandLine commandLine = ExplainItCli.commandLine(
            new ProjectScanService(),
            new ScanCacheService(tempDir.resolve(".explainit"))
        );
        commandLine.getCommandSpec().removeSubcommand("index");
        commandLine.addSubcommand("index", new IndexCommand(new CodeIndexService(),
            () -> (root, project, progress) -> new SemanticIndexer.Progress(0, 0, 0)));
        commandLine.setOut(new PrintWriter(output));
        commandLine.setErr(new PrintWriter(errors));
        return commandLine;
    }
}
