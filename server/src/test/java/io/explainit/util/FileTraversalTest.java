package io.explainit.util;

import io.explainit.analyzer.ProjectAnalysisOrchestrator;
import io.explainit.dto.ProjectMetadata;
import io.explainit.dto.DetectionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class FileTraversalTest {

    @TempDir
    Path tempDirectory;

    @Test
    void traversesNormallyAndExcludesGeneratedDirectoriesCaseInsensitively() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("project"));
        Files.createDirectories(root.resolve("src/main/java"));
        Files.createDirectories(root.resolve("NODE_MODULES/pkg"));
        Files.createDirectories(root.resolve(".Git/objects"));
        Files.createDirectories(root.resolve("target/classes"));
        Files.createDirectories(root.resolve(".vscode/workspaceStorage/cache"));
        Files.createDirectories(root.resolve(".mvn/wrapper"));
        Files.createDirectories(root.resolve(".mvn"));
        Files.writeString(root.resolve(".gitignore"), "src/\n");
        Files.writeString(root.resolve("src/main/java/App.java"), "class App {}");
        Files.writeString(root.resolve("NODE_MODULES/pkg/index.js"), "ignored");
        Files.writeString(root.resolve(".Git/objects/object"), "ignored");
        Files.writeString(root.resolve("target/classes/App.class"), "ignored");
        Files.writeString(root.resolve(".vscode/settings.json"), "{\"java.home\":\"jdk\"}");
        Files.writeString(root.resolve(".vscode/workspaceStorage/cache/state"), "ignored");
        Files.writeString(root.resolve(".mvn/wrapper/maven-wrapper.jar"), "ignored");
        Files.writeString(root.resolve(".mvn/jvm.config"), "-Xmx1g");

        FileScanResult result = FileTraversal.defaults().scan(root);

        assertFalse(result.isPartial());
        assertTrue(result.findFilesByExtension("JAVA").stream()
            .anyMatch(path -> path.endsWith("App.java")));
        assertTrue(result.findFile("settings.json").isPresent());
        assertTrue(result.findFile("jvm.config").isPresent());
        assertTrue(result.findFile(".gitignore").isPresent());
        assertFalse(result.findFile("index.js").isPresent());
        assertFalse(result.findFile("object").isPresent());
        assertFalse(result.findFile("App.class").isPresent());
        assertFalse(result.findFile("state").isPresent());
        assertFalse(result.findFile("maven-wrapper.jar").isPresent());
    }

    @Test
    void scanRejectsPathsOutsideItsRoot() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("inside"));
        Path outside = tempDirectory.resolve("outside.txt");
        Files.writeString(outside, "do-not-read");
        ProjectAnalysisContext context = ProjectAnalysisContext.scan(root);

        assertEquals("", context.readFileAsString(outside));
        FileTraversalIssue issue = context.getScanResult().getIssues().stream()
            .filter(value -> value.getCode() == FileTraversalIssue.Code.OUTSIDE_ROOT)
            .findFirst()
            .orElseThrow();
        assertEquals("<outside-root>", issue.getRelativePath());
        assertFalse(issue.getMessage().contains("do-not-read"));
        assertTrue(context.getScanResult().isPartial());
    }

    @Test
    void doesNotFollowSymbolicLinksWhenSupported() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("selected"));
        Path outside = Files.createDirectory(tempDirectory.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "outside");
        Path link = root.resolve("linked");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symbolic links are unavailable in this environment.");
        }

        FileScanResult result = FileTraversal.defaults().scan(root);

        assertFalse(result.getFiles().stream().anyMatch(path -> path.endsWith("secret.txt")));
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.SYMBOLIC_LINK_SKIPPED));
        assertTrue(result.isPartial());
    }

    @Test
    void rejectsSymbolicLinkAsSelectedRootWhenSupported() throws Exception {
        Path target = Files.createDirectory(tempDirectory.resolve("root-target"));
        Path link = tempDirectory.resolve("root-link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symbolic links are unavailable in this environment.");
        }

        assertThrows(IOException.class, () -> FileTraversal.defaults().scan(link));
    }

    @Test
    void recordsMaximumDepthAndDirectoryLimitsAsPartial() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("depth"));
        Files.createDirectories(root.resolve("a/b"));
        Files.writeString(root.resolve("a/one.txt"), "one");
        Files.writeString(root.resolve("a/b/two.txt"), "two");

        FileScanResult depthResult = new FileTraversal(FileTraversalPolicy.builder()
            .maxDepth(1)
            .build()).scan(root);
        assertTrue(depthResult.findFile("one.txt").isPresent());
        assertFalse(depthResult.findFile("two.txt").isPresent());
        assertTrue(depthResult.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_DEPTH_REACHED));
        assertTrue(depthResult.isPartial());

        FileScanResult directoryResult = new FileTraversal(FileTraversalPolicy.builder()
            .maxDirectories(2)
            .build()).scan(root);
        assertTrue(directoryResult.getDirectoriesVisited() <= 2);
        assertTrue(directoryResult.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_DIRECTORIES_REACHED));
        assertTrue(directoryResult.isPartial());
    }

    @Test
    void recordsMaximumFileCountAsPartial() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("files"));
        Files.writeString(root.resolve("one.txt"), "one");
        Files.writeString(root.resolve("two.txt"), "two");
        Files.writeString(root.resolve("three.txt"), "three");

        FileScanResult result = new FileTraversal(FileTraversalPolicy.builder()
            .maxFiles(2)
            .build()).scan(root);

        assertEquals(2, result.getFilesVisited());
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_FILES_REACHED));
        assertTrue(result.isPartial());
    }

    @Test
    void enforcesIndividualAndCumulativeTextReadLimits() throws Exception {
        Path individualRoot = Files.createDirectory(tempDirectory.resolve("individual"));
        Path oversized = individualRoot.resolve("large.txt");
        Files.writeString(oversized, "12345");
        FileScanResult individual = new FileTraversal(FileTraversalPolicy.builder()
            .maxTextFileBytes(4)
            .build()).scan(individualRoot);

        assertTrue(individual.readTextFile(oversized).isEmpty());
        assertTrue(individual.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED));
        assertTrue(individual.isPartial());

        Path cumulativeRoot = Files.createDirectory(tempDirectory.resolve("cumulative"));
        Path first = cumulativeRoot.resolve("a.txt");
        Path second = cumulativeRoot.resolve("b.txt");
        Files.writeString(first, "abc");
        Files.writeString(second, "def");
        FileScanResult cumulative = new FileTraversal(FileTraversalPolicy.builder()
            .maxCumulativeTextBytes(4)
            .build()).scan(cumulativeRoot);

        assertEquals("abc", cumulative.readTextFile(first).orElseThrow());
        assertEquals("abc", cumulative.readTextFile(first).orElseThrow());
        assertTrue(cumulative.readTextFile(second).isEmpty());
        assertEquals(3, cumulative.getCumulativeTextBytesRead());
        assertTrue(cumulative.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED));
        assertTrue(cumulative.isPartial());
    }

    @Test
    void durationLimitProducesPartialResultDeterministically() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("timed"));
        AtomicLong ticker = new AtomicLong();
        FileTraversal traversal = new FileTraversal(
            FileTraversalPolicy.builder().maxDuration(Duration.ofSeconds(1)).build(),
            () -> ticker.getAndAdd(Duration.ofSeconds(2).toNanos())
        );

        FileScanResult result = traversal.scan(root);

        assertTrue(result.isPartial());
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_DURATION_REACHED));
    }

    @Test
    void recordsDurationOverrunAfterDirectoryEnumeration() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("timed-after-enumeration"));
        AtomicLong ticker = new AtomicLong();
        FileTraversal traversal = new FileTraversal(
            FileTraversalPolicy.builder().maxDuration(Duration.ofSeconds(1)).build(),
            ticker::get,
            directory -> {
                ticker.set(Duration.ofSeconds(2).toNanos());
                return Files.newDirectoryStream(directory);
            }
        );

        FileScanResult result = traversal.scan(root);

        assertTrue(result.isPartial());
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.MAX_DURATION_REACHED));
    }

    @Test
    void recordsFileReadFailureWithoutLosingAlreadyDiscoveredFiles() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("unreadable"));
        Path removed = root.resolve("removed.txt");
        Path retained = root.resolve("retained.txt");
        Files.writeString(removed, "first");
        Files.writeString(retained, "second");
        FileScanResult result = FileTraversal.defaults().scan(root);
        Files.delete(removed);

        assertTrue(result.readTextFile(removed).isEmpty());
        assertTrue(result.findFile("retained.txt").isPresent());
        assertTrue(result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.UNREADABLE_FILE));
        assertTrue(result.isPartial());
    }

    @Test
    void unreadableDirectoryDoesNotStopTraversalOfOtherDirectories() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("directory-access"));
        Path unreadable = Files.createDirectories(root.resolve("a-unreadable")).toRealPath();
        Path readable = Files.createDirectories(root.resolve("b-readable"));
        Files.writeString(readable.resolve("retained.txt"), "available");
        FileTraversal traversal = new FileTraversal(
            FileTraversalPolicy.defaults(),
            System::nanoTime,
            directory -> {
                if (directory.equals(unreadable)) {
                    throw new IOException("simulated access failure");
                }
                return Files.newDirectoryStream(directory);
            }
        );

        FileScanResult result = traversal.scan(root);

        assertTrue(result.findFile("retained.txt").isPresent());
        assertTrue(result.getIssues().stream().anyMatch(issue ->
            issue.getCode() == FileTraversalIssue.Code.UNREADABLE_DIRECTORY
                && "a-unreadable".equals(issue.getRelativePath())));
        assertTrue(result.isPartial());
    }

    @Test
    void sensitiveFilesAreNeverReadOrIncludedInAnalysisOutput() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("sensitive"));
        String sentinel = "never-serialize-this-secret";
        Path envFile = root.resolve(".env.local");
        Files.writeString(envFile, "API_TOKEN=" + sentinel);
        Files.writeString(root.resolve("server-token.txt"), sentinel);
        Files.writeString(root.resolve("id_rsa"), sentinel);
        Files.writeString(root.resolve("application.properties"),
            "spring.datasource.url=jdbc:postgresql://localhost/app\npassword=" + sentinel);

        ProjectAnalysisContext context = ProjectAnalysisContext.scan(root);
        assertEquals("", context.readFileAsString(envFile));
        assertFalse(context.getScanResult().isPartial());
        assertTrue(context.getScanResult().getIssues().stream()
            .filter(issue -> issue.getCode() == FileTraversalIssue.Code.SENSITIVE_FILE_SKIPPED)
            .allMatch(issue -> !issue.getMessage().contains(sentinel)));

        ProjectMetadata metadata = new ProjectAnalysisOrchestrator().analyzeProject(context);
        assertFalse(metadata.getSummary().contains(sentinel));
        assertFalse(metadata.getBuildInfo().getDependencies().toString().contains(sentinel));
        assertFalse(metadata.getConfigFiles().toString().contains(sentinel));
        assertFalse(metadata.getSecurityHints().toString().contains(sentinel));
        assertFalse(metadata.getDataLayerHints().toString().contains(sentinel));
        assertNoSecret(metadata.getSecurityDetections(), sentinel);
        assertNoSecret(metadata.getDataLayerDetections(), sentinel);
        assertTrue(context.getScanResult().getIssues().stream()
            .anyMatch(issue -> issue.getCode() == FileTraversalIssue.Code.SENSITIVE_FILE_SKIPPED));
    }

    @Test
    void projectSizeAndFileScannerUseTheSameExclusions() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("size"));
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("node_modules/pkg"));
        Files.createDirectories(root.resolve("TARGET/classes"));
        Files.writeString(root.resolve(".gitignore"), "src/\n");
        Files.writeString(root.resolve("src/App.java"), "1234");
        Files.writeString(root.resolve("node_modules/pkg/index.js"), "ignored-content");
        Files.writeString(root.resolve("TARGET/classes/App.class"), "ignored");

        long[] size = ProjectSizeCalculator.calculateProjectSize(root);

        assertEquals(FileScanner.countAllFiles(root), size[1]);
        assertEquals(FileScanner.calculateTotalSize(root), size[0]);
        assertEquals(2, size[1]);
        assertEquals(9, size[0]);
    }

    @Test
    void projectBoundariesPreventFilesFromLeakingBetweenAnalysisScopes() throws Exception {
        Path root = Files.createDirectory(tempDirectory.resolve("workspace"));
        Path frontend = Files.createDirectories(root.resolve("frontend/src"));
        Path backend = Files.createDirectories(root.resolve("backend/src/main/java"));
        Files.writeString(frontend.resolve("App.ts"), "export const app = true;");
        Files.writeString(root.resolve("frontend/package.json"), "{\"name\":\"frontend\"}");
        Files.writeString(backend.resolve("Server.java"), "class Server {}");
        Files.writeString(root.resolve("backend/pom.xml"),
            "<project><dependencies><dependency><groupId>org.springframework.boot</groupId>" +
                "<artifactId>spring-boot-starter-security</artifactId></dependency></dependencies></project>");

        ProjectAnalysisContext frontendContext = ProjectAnalysisContext.scan(
            root,
            FileTraversalPolicy.defaults(),
            List.of(Path.of("backend"))
        );
        ProjectAnalysisContext backendContext = ProjectAnalysisContext.scan(
            root,
            FileTraversalPolicy.defaults(),
            List.of(Path.of("frontend"))
        );
        ProjectAnalysisOrchestrator orchestrator = new ProjectAnalysisOrchestrator();

        ProjectMetadata frontendResult = orchestrator.analyzeProject(frontendContext);
        ProjectMetadata backendResult = orchestrator.analyzeProject(backendContext);

        assertTrue(frontendResult.getLanguages().contains("TypeScript"));
        assertFalse(frontendResult.getLanguages().contains("Java"));
        assertFalse(frontendResult.getBuildInfo().getDependencies().contains(
            "org.springframework.boot:spring-boot-starter-security"));
        assertTrue(backendResult.getLanguages().contains("Java"));
        assertFalse(backendResult.getLanguages().contains("TypeScript"));
        assertTrue(backendResult.getBuildInfo().getDependencies().contains(
            "org.springframework.boot:spring-boot-starter-security"));
    }

    private void assertNoSecret(List<DetectionResult> detections, String secret) {
        for (DetectionResult detection : detections) {
            assertFalse(String.valueOf(detection.getName()).contains(secret));
            assertFalse(String.valueOf(detection.getCategory()).contains(secret));
            assertFalse(String.valueOf(detection.getReason()).contains(secret));
            assertFalse(detection.getEvidence().toString().contains(secret));
            assertFalse(String.valueOf(detection.getVersion()).contains(secret));
        }
    }
}
