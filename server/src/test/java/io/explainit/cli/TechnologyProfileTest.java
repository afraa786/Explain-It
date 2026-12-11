package io.explainit.cli;

import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectEcosystem;
import io.explainit.discovery.ProjectRole;
import io.explainit.dto.DetectionResult;
import io.explainit.dto.ProjectMetadata;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.service.ProjectScanService;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TechnologyProfileTest {
    @TempDir Path temp;

    @Test
    void realScansPersistAndAggregateEvidenceAcrossSeparateInvocations() throws Exception {
        Path root = temp.resolve("projects");
        for (String name : List.of("alpha", "beta")) {
            Path project = root.resolve(name);
            Files.createDirectories(project.resolve("src"));
            Files.writeString(project.resolve("src/Main.java"), "class Main { /* SECRET_SOURCE */ }");
            Files.writeString(project.resolve("pom.xml"), """
                <project><dependencies>
                  <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
                  <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-security</artifactId></dependency>
                  <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId></dependency>
                </dependencies></project>
                """);
        }
        Files.writeString(root.resolve("alpha/Dockerfile"), "FROM secret-image");
        Files.writeString(root.resolve("alpha/application.properties"),
            "spring.datasource.url=jdbc:postgresql://localhost/db\npassword=SECRET_VALUE");
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        StringWriter errors = new StringWriter();
        assertEquals(0, cli(new ProjectScanService(), cache, new StringWriter(), errors)
            .execute("scan", root.toString()), errors.toString());

        String json = Files.readString(cache.getCacheFile());
        assertFalse(json.contains("SECRET_SOURCE"));
        assertFalse(json.contains("SECRET_VALUE"));
        assertFalse(json.contains("secret-image"));
        StringWriter output = new StringWriter();
        errors = new StringWriter();
        assertEquals(0, cli(new ProjectScanService(), new ScanCacheService(temp.resolve("cache")),
            output, errors).execute("profile"), errors.toString());
        String text = output.toString();
        assertTrue(text.contains("Java - 2 project(s)"), text);
        assertTrue(text.contains("Spring Boot - 2 project(s)"), text);
        assertTrue(text.contains("PostgreSQL - 2 project(s)"), text);
        assertTrue(text.contains("Spring Security - 2 project(s)"), text);
        assertTrue(text.contains("Docker - 1 project(s)"), text);
        assertTrue(text.contains("org.postgresql:postgresql - 2 project(s)"), text);
        assertTrue(text.contains("source file extensions"), text);
        assertTrue(text.contains("manifest heuristic"), text);
        assertTrue(text.contains("configuration heuristic"), text);
        assertTrue(text.contains("configuration file: Dockerfile"), text);
        assertTrue(text.contains("configuration file: application.properties"), text);
        assertTrue(text.contains("alpha [alpha]"), text);
        assertTrue(text.contains("beta [beta]"), text);
        assertTrue(text.contains("not proof of usage or proficiency"), text);
    }

    @Test
    void partialEvidenceIsIncludedOnceAndFailedEvidenceIsExcluded() throws Exception {
        ProjectMetadata meta = new ProjectMetadata();
        DetectionResult db = new DetectionResult("PostgreSQL", "Database",
            DetectionResult.Confidence.HIGH, "test",
            List.of("Dependency: driver", "Config: application.properties"));
        meta.setDataLayerDetections(List.of(db, db));
        ProjectScanProjectResult partial = project("partial", ProjectScanProjectStatus.PARTIAL, meta);
        ProjectScanProjectResult failed = project("failed", ProjectScanProjectStatus.FAILED, meta);
        ProjectScanService scan = mock(ProjectScanService.class);
        when(scan.scan(any(Path.class))).thenReturn(result(ProjectScanStatus.PARTIAL, List.of(partial, failed)));
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter())
            .execute("scan", temp.toString()));
        StringWriter output = new StringWriter();
        assertEquals(0, cli(scan, cache, output, new StringWriter()).execute("profile"));
        String text = output.toString();
        assertTrue(text.contains("PostgreSQL - 1 project(s)"), text);
        assertTrue(text.contains("partial [partial]: configuration heuristic, manifest heuristic"), text);
        assertFalse(text.contains("failed [failed]:"), text);
        assertTrue(text.contains("failed [failed] - FAILED"), text);
        assertTrue(text.contains("Profile is incomplete"), text);
    }

    @Test
    void oldMissingMalformedAndEmptyCachesAreHonest() throws Exception {
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        StringWriter error = new StringWriter();
        assertEquals(1, cli(new ProjectScanService(), cache, new StringWriter(), error).execute("profile"));
        assertTrue(error.toString().contains("No previous scan"));
        Files.createDirectories(cache.getCacheFile().getParent());
        Files.writeString(cache.getCacheFile(), "{bad");
        error = new StringWriter();
        assertEquals(1, cli(new ProjectScanService(), cache, new StringWriter(), error).execute("profile"));
        assertTrue(error.toString().contains("malformed or unreadable"));
        Files.writeString(cache.getCacheFile(), """
            {"schemaVersion":1,"scanStatus":"COMPLETE","discoveryStatus":"COMPLETE",
             "scanRootName":"old","scanRootIdentity":null,
             "summary":{"discoveredCount":1,"analyzableCount":1,"succeededCount":1,
               "partialCount":0,"failedCount":0,"skippedCount":0,"containerCount":0},
             "projects":[{"name":"old-project","relativePath":".","status":"SUCCEEDED"}]}
            """);
        StringWriter output = new StringWriter();
        error = new StringWriter();
        assertEquals(0, cli(new ProjectScanService(), cache, output, error).execute("profile"), error.toString());
        assertTrue(output.toString().contains("Profile is incomplete"), output.toString());
        assertTrue(output.toString().contains("No technology evidence"), output.toString());

        ProjectMetadata empty = new ProjectMetadata();
        ProjectScanService scan = mock(ProjectScanService.class);
        when(scan.scan(any(Path.class))).thenReturn(result(ProjectScanStatus.COMPLETE,
            List.of(project("empty", ProjectScanProjectStatus.SUCCEEDED, empty))));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        output = new StringWriter();
        assertEquals(0, cli(scan, cache, output, new StringWriter()).execute("profile"));
        assertTrue(output.toString().contains("No technology evidence"), output.toString());
        assertFalse(output.toString().contains("Profile is incomplete"), output.toString());
    }

    @Test
    void failedScanPreservesPreviouslyPersistedProfile() throws Exception {
        ProjectMetadata meta = new ProjectMetadata();
        meta.setLanguages(List.of("Java"));
        ProjectScanService scan = mock(ProjectScanService.class);
        when(scan.scan(any(Path.class))).thenReturn(
            result(ProjectScanStatus.COMPLETE,
                List.of(project("good", ProjectScanProjectStatus.SUCCEEDED, meta))),
            result(ProjectScanStatus.FAILED, List.of()));
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        assertEquals(1, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        StringWriter output = new StringWriter();
        assertEquals(0, cli(scan, cache, output, new StringWriter()).execute("profile"));
        assertTrue(output.toString().contains("Java - 1 project(s)"), output.toString());
        assertTrue(output.toString().contains("good [good]"), output.toString());
    }

    private ProjectScanProjectResult project(String name, ProjectScanProjectStatus status, ProjectMetadata metadata) {
        return new ProjectScanProjectResult(name, name, name, ProjectEcosystem.JVM,
            ProjectRole.PROJECT, null, List.of(), DiscoveryStatus.COMPLETE, status, metadata, List.of());
    }

    private ProjectScanResult result(ProjectScanStatus status, List<ProjectScanProjectResult> projects) {
        return new ProjectScanResult(status, status == ProjectScanStatus.COMPLETE
            ? DiscoveryStatus.COMPLETE : DiscoveryStatus.PARTIAL, "test", null,
            Instant.now(), Instant.now(), 0, new ProjectScanSummary(projects.size(), projects.size(),
            0, 0, 0, 0, 0), projects, List.of());
    }

    private CommandLine cli(ProjectScanService scan, ScanCacheService cache, StringWriter out, StringWriter err) {
        CommandLine cli = ExplainItCli.commandLine(scan, cache);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));
        return cli;
    }
}
