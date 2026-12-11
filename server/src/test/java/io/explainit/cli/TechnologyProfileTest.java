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
import io.explainit.analyzer.ProjectAnalysisOrchestrator;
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
        assertTrue(text.contains("filename/extension inference: Language inferred from file extensions."), text);
        assertTrue(text.contains("dependency manifest: Analyzer matched a dependency or package marker"), text);
        assertTrue(text.contains("configuration: Database URL/config found in application.properties"), text);
        assertTrue(text.contains("filename/extension inference: Infrastructure configuration filename detected."), text);
        assertTrue(text.contains("configuration: Security settings in application.properties"), text);
        assertTrue(text.contains("alpha [alpha]"), text);
        assertTrue(text.contains("beta [beta]"), text);
        assertTrue(text.contains("not proof of usage or proficiency"), text);
        text = text.replace("\r\n", "\n");
        assertTrue(text.contains("Java - 2 project(s)\n  - alpha [alpha]: filename/extension inference: Language inferred"), text);
        assertTrue(text.contains("Spring Boot - 2 project(s)\n  - alpha [alpha]: dependency manifest:"), text);
        assertTrue(text.contains("org.postgresql:postgresql - 2 project(s)\n  - alpha [alpha]: dependency manifest:"), text);
        assertTrue(text.contains("PostgreSQL - 2 project(s)\n  - alpha [alpha]: configuration:"), text);
        assertTrue(text.contains("Spring Security - 2 project(s)\n  - alpha [alpha]: dependency manifest: Spring Security dependency"), text);
        assertTrue(text.contains("Docker - 1 project(s)\n  - alpha [alpha]: filename/extension inference:"), text);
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
        assertTrue(text.contains("partial [partial]: configuration: Analyzer matched configuration text"), text);
        assertTrue(text.contains("dependency manifest: Analyzer matched a dependency or package marker"), text);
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

    @Test
    void unsafeMixedManifestValuesNeverReachMetadataCacheOrOutput() throws Exception {
        Path root = temp.resolve("mixed");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        Files.writeString(root.resolve("pom.xml"), """
            <project><dependencies>
            <dependency><groupId>org.example</groupId><artifactId>safe-library</artifactId></dependency>
            <dependency><groupId>org.example</groupId><artifactId>property-version</artifactId><version>${library.version}</version></dependency>
            <dependency><groupId>org.example</groupId><artifactId>environment-version</artifactId><version>${env.PRIVATE_TOKEN}</version></dependency>
            <dependency><groupId>password</groupId><artifactId>privatevalue</artifactId></dependency>
            </dependencies></project>
            """);
        Files.writeString(root.resolve("requirements.txt"),
            "requests==2.31.0\npassword:privatevalue\nhttps://user:privatevalue@example.org/pkg\nTOKEN=privatevalue\n");
        Files.writeString(root.resolve("package.json"), """
            {"scripts":{"credential:privatevalue":"run"},
             "dependencies":{"react":"18.0.0","password:privatevalue":"1.0",
             "bad":"https://user:privatevalue@example.org/pkg"}}
            """);
        Files.writeString(root.resolve("build.gradle"),
            "implementation 'org.example:good-lib:1.0'\nimplementation 'password:privatevalue:1.0'\n");
        var metadata = new ProjectAnalysisOrchestrator().analyzeProject(root);
        String dependencies = metadata.getBuildInfo().getDependencies().toString();
        assertTrue(dependencies.contains("org.example:safe-library"), dependencies);
        assertTrue(dependencies.contains("org.example:property-version"), dependencies);
        assertFalse(dependencies.contains("org.example:environment-version"), dependencies);
        assertTrue(dependencies.contains("org.example:good-lib"), dependencies);
        assertTrue(dependencies.contains("requests"), dependencies);
        assertTrue(dependencies.contains("react"), dependencies);
        assertFalse(dependencies.contains("privatevalue"), dependencies);
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        assertEquals(0, cli(new ProjectScanService(), cache, new StringWriter(), new StringWriter())
            .execute("scan", root.toString()));
        StringWriter output = new StringWriter();
        assertEquals(0, cli(new ProjectScanService(), cache, output, new StringWriter()).execute("profile"));
        assertFalse(Files.readString(cache.getCacheFile()).contains("privatevalue"));
        assertFalse(output.toString().contains("privatevalue"));
        assertTrue(output.toString().contains("org.example:safe-library"));
        assertTrue(output.toString().contains("requests"));
    }

    @Test
    void dependencyCollectorReadsSupportedDeclarationsAndIgnoresMetadataAndSecrets() throws Exception {
        Path root = temp.resolve("formats");
        Files.createDirectories(root);
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("build.gradle.kts"), "implementation(\"org.example:kotlin-lib:1.0\")");
        Files.writeString(root.resolve("yarn.lock"), "yarn-library@^1.0:\n");
        Files.writeString(root.resolve("Pipfile"),
            "[requires]\nmetadata = \"1.0\"\n[packages]\nflask = \"*\"\ntoken = \"privatevalue\"\n");
        Files.writeString(root.resolve("requirements.txt"), "requests>=2,<3\npassword:privatevalue\n");
        Files.writeString(root.resolve("setup.py"), "install_requires = [\"python-lib>=1.0\"]");
        Files.writeString(root.resolve("Cargo.toml"),
            "[package]\nname = \"not-a-dependency\"\n[dependencies]\nserde = \"1.0\"\n");
        Files.writeString(root.resolve("build.sbt"),
            "libraryDependencies += \"org.example\" %% \"scala-lib\" % \"1.0\"\n");
        Files.writeString(root.resolve("Gemfile"), "gem 'rack'\n# gem 'fake-gem'\n");
        String result = new ProjectAnalysisOrchestrator().analyzeProject(root)
            .getBuildInfo().getDependencies().toString();
        for (String expected : List.of("org.example:kotlin-lib", "yarn-library", "flask", "requests",
            "python-lib", "serde", "org.example:scala-lib", "rack")) {
            assertTrue(result.contains(expected), result);
        }
        for (String excluded : List.of("metadata", "not-a-dependency", "privatevalue", "fake-gem")) {
            assertFalse(result.contains(excluded), result);
        }
    }

    @Test
    void allFailedPreservesCacheMixedResultReplacesItAndEmptyScanIsExplicit() throws Exception {
        ProjectMetadata old = new ProjectMetadata();
        old.setLanguages(List.of("Java"));
        ProjectMetadata newer = new ProjectMetadata();
        newer.setLanguages(List.of("Python"));
        var good = project("good", ProjectScanProjectStatus.SUCCEEDED, old);
        var failed = project("failed", ProjectScanProjectStatus.FAILED, null);
        var success = project("new", ProjectScanProjectStatus.SUCCEEDED, newer);
        ProjectScanService scan = mock(ProjectScanService.class);
        when(scan.scan(any(Path.class))).thenReturn(
            result(ProjectScanStatus.COMPLETE, List.of(good)),
            result(ProjectScanStatus.PARTIAL, List.of(failed)),
            result(ProjectScanStatus.PARTIAL, List.of(success, failed)),
            result(ProjectScanStatus.COMPLETE, List.of()));
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        StringWriter scanOutput = new StringWriter();
        assertEquals(1, cli(scan, cache, scanOutput, new StringWriter()).execute("scan", temp.toString()));
        assertTrue(scanOutput.toString().contains("previous scan cache was preserved"));
        StringWriter profile = new StringWriter();
        assertEquals(0, cli(scan, cache, profile, new StringWriter()).execute("profile"));
        assertTrue(profile.toString().contains("Java - 1 project(s)"));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        profile = new StringWriter();
        assertEquals(0, cli(scan, cache, profile, new StringWriter()).execute("profile"));
        assertTrue(profile.toString().contains("Python - 1 project(s)"));
        assertTrue(profile.toString().contains("Profile is incomplete"));
        scanOutput = new StringWriter();
        assertEquals(0, cli(scan, cache, scanOutput, new StringWriter()).execute("scan", temp.toString()));
        assertTrue(scanOutput.toString().contains("No analyzable projects"));
        profile = new StringWriter();
        assertEquals(0, cli(scan, cache, profile, new StringWriter()).execute("profile"));
        assertTrue(profile.toString().contains("No technology evidence"));
    }

    @Test
    void inconsistentDuplicateForeignAndFutureCacheDataAreRejected() throws Exception {
        ProjectMetadata metadata = new ProjectMetadata();
        metadata.setLanguages(List.of("Java"));
        ProjectScanService scan = mock(ProjectScanService.class);
        when(scan.scan(any(Path.class))).thenReturn(result(ProjectScanStatus.COMPLETE,
            List.of(project("good", ProjectScanProjectStatus.SUCCEEDED, metadata))));
        ScanCacheService cache = new ScanCacheService(temp.resolve("cache"));
        assertEquals(0, cli(scan, cache, new StringWriter(), new StringWriter()).execute("scan", temp.toString()));
        String valid = Files.readString(cache.getCacheFile());
        assertTrue(valid.contains("\"projectPath\":\"good\""), valid);
        assertTrue(valid.contains("\"succeededCount\":1"), valid);
        List<String> invalid = List.of(
            valid.replace("\"succeededCount\":1", "\"succeededCount\":0"),
            valid.replace("\"projectPath\":\"good\"", "\"projectPath\":\"other\""),
            valid.replace("\"schemaVersion\":2", "\"schemaVersion\":99"),
            valid.replaceAll("\"technologyEvidence\":\\[[^\\]]*\\]", "\"technologyEvidence\":null"),
            valid.replace("\"name\":\"Java\"", "\"name\":\"password-secret\"")
        );
        for (String value : invalid) {
            assertNotEquals(valid, value);
            Files.writeString(cache.getCacheFile(), value);
            StringWriter error = new StringWriter();
            assertEquals(1, cli(scan, cache, new StringWriter(), error).execute("profile"), error.toString());
            assertTrue(error.toString().contains("cache"), error.toString());
        }
        String duplicate = """
            {"schemaVersion":2,"scanStatus":"COMPLETE","discoveryStatus":"COMPLETE","scanRootName":"root",
             "summary":{"discoveredCount":2,"analyzableCount":2,"succeededCount":2,"partialCount":0,
             "failedCount":0,"skippedCount":0,"containerCount":0},
             "projects":[{"name":"one","relativePath":"same","status":"SUCCEEDED","technologyEvidence":[]},
             {"name":"two","relativePath":"same","status":"SUCCEEDED","technologyEvidence":[]}]}
            """;
        Files.writeString(cache.getCacheFile(), duplicate);
        StringWriter error = new StringWriter();
        assertEquals(1, cli(scan, cache, new StringWriter(), error).execute("profile"));
        assertTrue(error.toString().contains("inconsistent"), error.toString());
    }

    private ProjectScanProjectResult project(String name, ProjectScanProjectStatus status, ProjectMetadata metadata) {
        return new ProjectScanProjectResult(name, name, name, ProjectEcosystem.JVM,
            ProjectRole.PROJECT, null, List.of(), DiscoveryStatus.COMPLETE, status, metadata, List.of());
    }

    private ProjectScanResult result(ProjectScanStatus status, List<ProjectScanProjectResult> projects) {
        int succeeded = 0, partial = 0, failed = 0, skipped = 0, containers = 0;
        for (ProjectScanProjectResult project : projects) {
            switch (project.getStatus()) {
                case SUCCEEDED: succeeded++; break;
                case PARTIAL: partial++; break;
                case FAILED: failed++; break;
                case SKIPPED: skipped++; break;
                case CONTAINER: containers++; break;
            }
        }
        return new ProjectScanResult(status, status == ProjectScanStatus.FAILED
            ? DiscoveryStatus.FAILED : DiscoveryStatus.COMPLETE, "test", null,
            Instant.now(), Instant.now(), 0, new ProjectScanSummary(projects.size(), projects.size() - containers,
            succeeded, partial, failed, skipped, containers), projects, List.of());
    }

    private CommandLine cli(ProjectScanService scan, ScanCacheService cache, StringWriter out, StringWriter err) {
        CommandLine cli = ExplainItCli.commandLine(scan, cache);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));
        return cli;
    }
}
