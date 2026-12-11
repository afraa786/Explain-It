package io.explainit.discovery;

import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ProjectDiscoveryServiceTest {

    @TempDir
    Path tempDirectory;

    @Test
    void discoversIndependentProjectsAndCreatesNonAnalyzableMonorepoContainer() throws Exception {
        Path root = createRoot("independent");
        Path javaProject = Files.createDirectories(root.resolve("java-app"));
        Path webProject = Files.createDirectories(root.resolve("web-app/src"));
        Files.writeString(javaProject.resolve("pom.xml"), "<project/>");
        Files.writeString(webProject.getParent().resolve("package.json"), "{\"name\":\"web-app\"}");
        Files.writeString(webProject.resolve("App.ts"), "export const app = true;");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(2, result.getCandidates().size());
        assertEquals(3, result.getProjects().size());
        DiscoveredProject container = projectAt(result, ".");
        assertEquals(ProjectRole.MONOREPO, container.getRole());
        assertTrue(container.isContainer());
        assertFalse(container.isAnalyzable());
        assertEquals(2, container.getChildProjectIds().size());
        assertTrue(result.getProjects().stream()
            .filter(project -> !".".equals(project.getRelativePath()))
            .allMatch(project -> ProjectRole.WORKSPACE_MEMBER == project.getRole()));
    }

    @Test
    void emptyDirectoriesAndSupportingMarkersAloneDoNotCreateProjects() throws Exception {
        Path root = createRoot("empty");
        Files.createDirectories(root.resolve("empty-directory"));
        Files.writeString(root.resolve("requirements.txt"), "requests==2.31.0");
        Files.writeString(root.resolve("package-lock.json"), "{}");
        Files.writeString(root.resolve("Dockerfile"), "FROM scratch");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertTrue(result.getCandidates().isEmpty());
        assertTrue(result.getProjects().isEmpty());
        assertTrue(result.getIssues().isEmpty());
    }

    @Test
    void recognizesAllSupportedEcosystemsAndSupportingEvidence() throws Exception {
        Path root = createRoot("ecosystems");
        Path jvm = projectDir(root, "jvm");
        Path javascript = projectDir(root, "javascript");
        Path python = projectDir(root, "python");
        Path rust = projectDir(root, "rust");
        Path go = projectDir(root, "go");
        Path ruby = projectDir(root, "ruby");
        Path php = projectDir(root, "php");
        Path dotnet = projectDir(root, "dotnet");
        Path elixir = projectDir(root, "elixir");
        Path dart = projectDir(root, "dart");
        Files.writeString(jvm.resolve("pom.xml"), "<project/>");
        Files.writeString(javascript.resolve("package.json"), "{\"name\":\"js\"}");
        Files.writeString(javascript.resolve("package-lock.json"), "{}");
        Files.writeString(python.resolve("pyproject.toml"), "[project]\nname='py'");
        Files.writeString(python.resolve("requirements.txt"), "requests");
        Files.writeString(rust.resolve("Cargo.toml"), "[package]\nname='rs'");
        Files.writeString(go.resolve("go.mod"), "module example.com/go-app");
        Files.writeString(ruby.resolve("Gemfile"), "source 'https://rubygems.org'");
        Files.writeString(php.resolve("composer.json"), "{}");
        Files.writeString(dotnet.resolve("App.csproj"), "<Project/>");
        Files.writeString(elixir.resolve("mix.exs"), "defmodule Example.MixProject do end");
        Files.writeString(dart.resolve("pubspec.yaml"), "name: example");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        Map<String, ProjectEcosystem> ecosystems = result.getCandidates().stream()
            .collect(Collectors.toMap(ProjectCandidate::getRelativePath, ProjectCandidate::getEcosystem));
        assertEquals(10, ecosystems.size());
        assertEquals(ProjectEcosystem.JVM, ecosystems.get("jvm"));
        assertEquals(ProjectEcosystem.JAVASCRIPT, ecosystems.get("javascript"));
        assertEquals(ProjectEcosystem.PYTHON, ecosystems.get("python"));
        assertEquals(ProjectEcosystem.RUST, ecosystems.get("rust"));
        assertEquals(ProjectEcosystem.GO, ecosystems.get("go"));
        assertEquals(ProjectEcosystem.RUBY, ecosystems.get("ruby"));
        assertEquals(ProjectEcosystem.PHP, ecosystems.get("php"));
        assertEquals(ProjectEcosystem.DOTNET, ecosystems.get("dotnet"));
        assertEquals(ProjectEcosystem.ELIXIR, ecosystems.get("elixir"));
        assertEquals(ProjectEcosystem.DART, ecosystems.get("dart"));
        assertTrue(candidateAt(result, "javascript").getMarkers().stream().anyMatch(marker ->
            marker.getType() == ProjectMarker.Type.PACKAGE_LOCK
                && marker.getStrength() == ProjectMarker.Strength.SUPPORTING));
        assertTrue(candidateAt(result, "python").getMarkers().stream().anyMatch(marker ->
            marker.getType() == ProjectMarker.Type.REQUIREMENTS
                && marker.getStrength() == ProjectMarker.Strength.SUPPORTING));
    }

    @Test
    void multipleManifestsInOneDirectoryProduceOneExplicitlyAmbiguousCandidate() throws Exception {
        Path root = createRoot("multiple-manifests");
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("package.json"), "{\"name\":\"mixed\"}");
        Files.writeString(root.resolve("App.java"), "class App {}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(1, result.getCandidates().size());
        ProjectCandidate candidate = result.getCandidates().get(0);
        assertEquals(".", candidate.getRelativePath());
        assertEquals(ProjectEcosystem.MIXED, candidate.getEcosystem());
        assertTrue(candidate.isAmbiguous());
        assertTrue(candidate.isAnalyzable());
        assertIssue(result, ProjectDiscoveryIssue.Code.AMBIGUOUS_PROJECT_MARKERS);
        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
    }

    @Test
    void discoversMavenMultiModuleRelationshipsAndParentOwnershipBoundaries() throws Exception {
        Path root = createRoot("maven-workspace");
        Files.createDirectories(root.resolve("app/src/main/java"));
        Files.createDirectory(root.resolve("shared"));
        Files.writeString(root.resolve("pom.xml"),
            "<project><packaging>pom</packaging><modules><module>app</module><module>shared</module></modules></project>");
        Files.writeString(root.resolve("app/pom.xml"), "<project/>");
        Files.writeString(root.resolve("app/src/main/java/App.java"), "class App {}");
        Files.writeString(root.resolve("shared/pom.xml"), "<project/>");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        DiscoveredProject parent = projectAt(result, ".");
        DiscoveredProject app = projectAt(result, "app");
        DiscoveredProject shared = projectAt(result, "shared");
        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(ProjectRole.WORKSPACE, parent.getRole());
        assertTrue(parent.isContainer());
        assertFalse(parent.isAnalyzable());
        assertEquals(List.of("app", "shared"), parent.getOwnedFileScopeBoundaries());
        assertEquals(parent.getId(), app.getParentProjectId());
        assertEquals(parent.getId(), shared.getParentProjectId());
        assertTrue(app.isAnalyzable());
        assertEquals(ProjectRole.WORKSPACE_MEMBER, app.getRole());
        assertEquals(List.of(), app.getOwnedFileScopeBoundaries());
    }

    @Test
    void recognizesGradleMultiProjectBuilds() throws Exception {
        Path root = createRoot("gradle-workspace");
        Files.createDirectories(root.resolve("app/src/main/java"));
        Files.createDirectory(root.resolve("lib"));
        Files.writeString(root.resolve("settings.gradle"), "include(\":app\", \":lib\")");
        Files.writeString(root.resolve("build.gradle"), "allprojects { repositories {} }");
        Files.writeString(root.resolve("app/build.gradle"), "plugins { id 'java' }");
        Files.writeString(root.resolve("lib/build.gradle"), "plugins { id 'java-library' }");
        Files.writeString(root.resolve("app/src/main/java/App.java"), "class App {}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        DiscoveredProject parent = projectAt(result, ".");
        assertEquals(ProjectRole.WORKSPACE, parent.getRole());
        assertTrue(parent.isAnalyzable());
        assertEquals(Set.of("app", "lib"), Set.copyOf(parent.getOwnedFileScopeBoundaries()));
        assertEquals(parent.getId(), projectAt(result, "app").getParentProjectId());
        assertEquals(parent.getId(), projectAt(result, "lib").getParentProjectId());
    }

    @Test
    void recognizesNpmWorkspaceDeclarations() throws Exception {
        Path root = createRoot("npm-workspace");
        Files.createDirectories(root.resolve("packages/one/src"));
        Files.createDirectory(root.resolve("packages/two"));
        Files.writeString(root.resolve("package.json"), "{\"private\":true,\"workspaces\":[\"packages/*\"]}");
        Files.writeString(root.resolve("packages/one/package.json"), "{\"name\":\"one\"}");
        Files.writeString(root.resolve("packages/one/src/index.js"), "module.exports = true;");
        Files.writeString(root.resolve("packages/two/package.json"), "{\"name\":\"two\"}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        DiscoveredProject workspace = projectAt(result, ".");
        assertEquals(ProjectRole.WORKSPACE, workspace.getRole());
        assertFalse(workspace.isAnalyzable());
        assertEquals(Set.of("packages/one", "packages/two"),
            Set.copyOf(workspace.getOwnedFileScopeBoundaries()));
        assertEquals(2, workspace.getChildProjectIds().size());
        assertTrue(projectAt(result, "packages/one").isAnalyzable());
    }

    @Test
    void recognizesPnpmWorkspaceDeclarations() throws Exception {
        Path root = createRoot("pnpm-workspace");
        Files.createDirectories(root.resolve("apps/web"));
        Files.writeString(root.resolve("pnpm-workspace.yaml"), "packages: ['apps/*'] # workspace packages\n");
        Files.writeString(root.resolve("apps/web/package.json"), "{\"name\":\"web\"}");
        Files.writeString(root.resolve("apps/web/index.ts"), "export {};");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(ProjectRole.WORKSPACE, projectAt(result, ".").getRole());
        assertEquals(projectAt(result, ".").getId(), projectAt(result, "apps/web").getParentProjectId());
    }

    @Test
    void recognizesYarnWorkspaceObjectDeclarations() throws Exception {
        Path root = createRoot("yarn-workspace");
        Files.createDirectories(root.resolve("modules/ui"));
        Files.writeString(root.resolve("package.json"),
            "{\"private\":true,\"workspaces\":{\"packages\":[\"modules/*\"]}}");
        Files.writeString(root.resolve("modules/ui/package.json"), "{\"name\":\"ui\"}");
        Files.writeString(root.resolve("modules/ui/index.tsx"), "export default null;");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(ProjectRole.WORKSPACE, projectAt(result, ".").getRole());
        assertEquals(projectAt(result, ".").getId(), projectAt(result, "modules/ui").getParentProjectId());
    }

    @Test
    void treatsFrontendAndBackendAsSeparateProjectsUnderMonorepoContainer() throws Exception {
        Path root = createRoot("frontend-backend");
        Files.createDirectories(root.resolve("frontend/src"));
        Files.createDirectories(root.resolve("backend/src/main/java"));
        Files.writeString(root.resolve("frontend/package.json"), "{\"name\":\"frontend\"}");
        Files.writeString(root.resolve("frontend/src/App.tsx"), "export default null;");
        Files.writeString(root.resolve("backend/pom.xml"), "<project/>");
        Files.writeString(root.resolve("backend/src/main/java/Server.java"), "class Server {}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(3, result.getProjects().size());
        assertEquals(ProjectRole.MONOREPO, projectAt(result, ".").getRole());
        assertEquals(ProjectEcosystem.JAVASCRIPT, projectAt(result, "frontend").getEcosystem());
        assertEquals(ProjectEcosystem.JVM, projectAt(result, "backend").getEcosystem());
        assertNotEquals(projectAt(result, "frontend").getId(), projectAt(result, "backend").getId());
    }

    @Test
    void discoversUndeclaredNestedProjectsAndKeepsParentOwnedSourceSeparate() throws Exception {
        Path root = createRoot("nested-projects");
        Files.createDirectories(root.resolve("src/main/java"));
        Files.createDirectories(root.resolve("tools/child/src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/main/java/ParentApp.java"), "class ParentApp {}");
        Files.writeString(root.resolve("tools/child/pyproject.toml"), "[project]\nname='child'");
        Files.writeString(root.resolve("tools/child/src/main.py"), "print('child')");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        DiscoveredProject parent = projectAt(result, ".");
        DiscoveredProject child = projectAt(result, "tools/child");
        assertEquals(ProjectRole.MONOREPO, parent.getRole());
        assertTrue(parent.isAnalyzable());
        assertEquals(List.of("tools/child"), parent.getOwnedFileScopeBoundaries());
        assertEquals(parent.getId(), child.getParentProjectId());
        assertTrue(child.isAnalyzable());
        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
    }

    @Test
    void sourceBackedScanRootCanBeBothAnalyzableAndAContainer() throws Exception {
        Path root = createRoot("source-backed-container");
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("tools/child"));
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        Files.writeString(root.resolve("tools/child/go.mod"), "module example.com/child");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        DiscoveredProject parent = projectAt(result, ".");
        assertEquals(ProjectRole.MONOREPO, parent.getRole());
        assertTrue(parent.isContainer());
        assertTrue(parent.isAnalyzable());
        assertEquals(List.of("tools/child"), parent.getOwnedFileScopeBoundaries());
        assertEquals(ProjectEcosystem.JVM, parent.getEcosystem());
        assertEquals(parent.getId(), projectAt(result, "tools/child").getParentProjectId());
    }

    @Test
    void recordsMissingAndUnsupportedWorkspaceReferencesWithoutFollowingOutsidePaths() throws Exception {
        Path root = createRoot("workspace-errors");
        Files.createDirectories(root.resolve("apps/web"));
        Files.writeString(root.resolve("package.json"),
            "{\"workspaces\":[\"apps/*\",\"packages/missing\",\"../outside\"]}");
        Files.writeString(root.resolve("apps/web/package.json"), "{\"name\":\"web\"}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
        assertNotNull(projectAt(result, "apps/web"));
        assertIssue(result, ProjectDiscoveryIssue.Code.WORKSPACE_MEMBER_MISSING);
        assertIssue(result, ProjectDiscoveryIssue.Code.UNSUPPORTED_WORKSPACE_PATTERN);
        assertTrue(result.getIssues().stream().allMatch(issue ->
            !issue.getMessage().contains(root.toString())));
    }

    @Test
    void malformedManifestDoesNotPreventDiscoveryOfUnrelatedProjects() throws Exception {
        Path root = createRoot("malformed-manifest");
        Path broken = Files.createDirectories(root.resolve("broken"));
        Path good = Files.createDirectories(root.resolve("good"));
        Files.writeString(broken.resolve("pom.xml"), "<project><modules>");
        Files.writeString(good.resolve("go.mod"), "module example.com/good");
        Files.writeString(good.resolve("main.go"), "package main");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
        assertIssue(result, ProjectDiscoveryIssue.Code.MALFORMED_MANIFEST);
        assertFalse(candidateAt(result, "broken").isAnalyzable());
        assertEquals(DiscoveryStatus.PARTIAL, candidateAt(result, "broken").getStatus());
        assertTrue(candidateAt(result, "good").isAnalyzable());
        assertEquals(DiscoveryStatus.COMPLETE, candidateAt(result, "good").getStatus());
    }

    @Test
    void unreadableDirectoryIsReportedAndOtherProjectsAreStillDiscovered() throws Exception {
        Path root = createRoot("unreadable-child");
        Path unreadable = Files.createDirectories(root.resolve("a-denied")).toRealPath();
        Path good = Files.createDirectories(root.resolve("b-good"));
        Files.writeString(good.resolve("go.mod"), "module example.com/good");
        FileTraversal traversal = new FileTraversal(
            FileTraversalPolicy.defaults(),
            System::nanoTime,
            directory -> {
                if (directory.equals(unreadable)) {
                    throw new IOException("simulated permission denial");
                }
                return Files.newDirectoryStream(directory);
            }
        );

        ProjectDiscoveryResult result = new ProjectDiscoveryService(traversal).discover(root);

        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
        assertIssue(result, ProjectDiscoveryIssue.Code.UNREADABLE_DIRECTORY);
        assertNotNull(candidateAt(result, "b-good"));
        assertTrue(result.getIssues().stream().allMatch(issue ->
            !issue.getMessage().contains(unreadable.toString())));
    }

    @Test
    void skipsSymlinkTargetsAndExcludedGeneratedDirectories() throws Exception {
        Path root = createRoot("safe-boundaries");
        Path outside = Files.createDirectories(tempDirectory.resolve("outside-project"));
        Files.writeString(outside.resolve("pom.xml"), "<project/>");
        Files.createDirectories(root.resolve("node_modules/hidden"));
        Files.writeString(root.resolve("node_modules/hidden/package.json"), "{}");
        Files.createDirectories(root.resolve("target/classes"));
        Files.writeString(root.resolve("target/classes/go.mod"), "module ignored");
        Path link = root.resolve("linked-project");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symbolic links are unavailable in this environment.");
        }

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
        assertTrue(result.getCandidates().isEmpty());
        assertIssue(result, ProjectDiscoveryIssue.Code.SYMBOLIC_LINK_SKIPPED);
    }

    @Test
    void invalidScanRootsFailExplicitlyWithoutExposingAbsolutePaths() throws Exception {
        Path missing = tempDirectory.resolve("missing-root");
        Path file = tempDirectory.resolve("not-a-directory");
        Files.writeString(file, "not a directory");
        ProjectDiscoveryService service = new ProjectDiscoveryService();

        ProjectDiscoveryResult nullResult = service.discover(null);
        ProjectDiscoveryResult missingResult = service.discover(missing);
        ProjectDiscoveryResult fileResult = service.discover(file);

        for (ProjectDiscoveryResult result : List.of(nullResult, missingResult, fileResult)) {
            assertEquals(DiscoveryStatus.FAILED, result.getStatus());
            assertIssue(result, ProjectDiscoveryIssue.Code.INVALID_SCAN_ROOT);
            assertFalse(result.getIssues().get(0).getMessage().contains(tempDirectory.toString()));
            assertEquals(".", result.getIssues().get(0).getRelativePath());
            assertFalse(result.getIssues().get(0).canContinue());
        }
    }

    @Test
    void rejectsSelectedRootSymlinksExplicitlyWhenSupported() throws Exception {
        Path target = createRoot("root-target");
        Path link = tempDirectory.resolve("root-link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symbolic links are unavailable in this environment.");
        }

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(link);

        assertEquals(DiscoveryStatus.FAILED, result.getStatus());
        assertIssue(result, ProjectDiscoveryIssue.Code.SYMBOLIC_LINK_SKIPPED);
        assertFalse(result.getIssues().get(0).canContinue());
    }

    @Test
    void traversalLimitsMakeDiscoveryPartialAndRetainSafeFindings() throws Exception {
        Path root = createRoot("bounded-discovery");
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.createDirectories(root.resolve("nested/child"));
        Files.writeString(root.resolve("nested/child/go.mod"), "module ignored-by-depth");
        ProjectDiscoveryService service = new ProjectDiscoveryService(
            FileTraversalPolicy.builder().maxDepth(1).build()
        );

        ProjectDiscoveryResult result = service.discover(root);

        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
        assertIssue(result, ProjectDiscoveryIssue.Code.MAX_DEPTH_REACHED);
        assertTrue(candidateAt(result, ".").isAnalyzable());
        assertFalse(result.getCandidates().stream()
            .anyMatch(candidate -> "nested/child".equals(candidate.getRelativePath())));
    }

    @Test
    void deterministicProjectIdsRemainStableAcrossRepeatedScans() throws Exception {
        Path root = createRoot("stable-ids");
        Path project = Files.createDirectories(root.resolve("project"));
        Files.writeString(project.resolve("pom.xml"), "<project/>");
        ProjectDiscoveryService service = new ProjectDiscoveryService();

        ProjectDiscoveryResult first = service.discover(root);
        ProjectDiscoveryResult second = service.discover(root);

        assertEquals(candidateAt(first, "project").getId(), candidateAt(second, "project").getId());
        assertEquals(candidateAt(first, "project").getCanonicalIdentity(),
            candidateAt(second, "project").getCanonicalIdentity());
        assertTrue(candidateAt(first, "project").getCanonicalIdentity().startsWith("sha256:"));
        assertFalse(candidateAt(first, "project").getCanonicalIdentity().contains(root.toString()));
    }

    @Test
    void duplicateWorkspaceReferencesAreDeduplicatedAndReported() throws Exception {
        Path root = createRoot("duplicate-refs");
        Files.createDirectories(root.resolve("apps/web"));
        Files.writeString(root.resolve("package.json"),
            "{\"workspaces\":[\"apps/*\",\"apps/*\"]}");
        Files.writeString(root.resolve("apps/web/package.json"), "{\"name\":\"web\"}");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(1, projectAt(result, ".").getChildProjectIds().size());
        assertIssue(result, ProjectDiscoveryIssue.Code.DUPLICATE_CANDIDATE);
        assertEquals(DiscoveryStatus.PARTIAL, result.getStatus());
    }

    @Test
    void discoversDotnetSolutionMembers() throws Exception {
        Path root = createRoot("dotnet-solution");
        Path app = Files.createDirectories(root.resolve("App"));
        Files.writeString(root.resolve("Solution.sln"),
            "Project(\"{GUID}\") = \"App\", \"App\\\\App.csproj\", \"{APP-GUID}\"\nEndProject\n");
        Files.writeString(app.resolve("App.csproj"), "<Project/>");

        ProjectDiscoveryResult result = new ProjectDiscoveryService().discover(root);

        assertEquals(DiscoveryStatus.COMPLETE, result.getStatus());
        assertEquals(ProjectRole.WORKSPACE, projectAt(result, ".").getRole());
        assertEquals(projectAt(result, ".").getId(), projectAt(result, "App").getParentProjectId());
    }

    private Path createRoot(String name) throws IOException {
        return Files.createDirectory(tempDirectory.resolve(name));
    }

    private Path projectDir(Path root, String relative) throws IOException {
        return Files.createDirectories(root.resolve(relative));
    }

    private ProjectCandidate candidateAt(ProjectDiscoveryResult result, String relativePath) {
        return result.getCandidates().stream()
            .filter(candidate -> relativePath.equals(candidate.getRelativePath()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing candidate at " + relativePath));
    }

    private DiscoveredProject projectAt(ProjectDiscoveryResult result, String relativePath) {
        return result.getProjects().stream()
            .filter(project -> relativePath.equals(project.getRelativePath()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing discovered project at " + relativePath));
    }

    private void assertIssue(ProjectDiscoveryResult result, ProjectDiscoveryIssue.Code code) {
        assertTrue(result.getIssues().stream().anyMatch(issue -> issue.getCode() == code),
            "Expected discovery issue " + code);
    }
}
