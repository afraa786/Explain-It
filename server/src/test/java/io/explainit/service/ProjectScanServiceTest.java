package io.explainit.service;

import io.explainit.analyzer.IProjectAnalyzer;
import io.explainit.analyzer.ProjectAnalysisStatus;
import io.explainit.analyzer.ProjectAnalysisOutcome;
import io.explainit.analyzer.ProjectAnalysisOrchestrator;
import io.explainit.dto.AnalysisResult;
import io.explainit.dto.LanguageAnalysisResult;
import io.explainit.dto.ProjectStructure;
import io.explainit.dto.ProjectStructureAnalysisResult;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.dto.ProjectMetadata;
import io.explainit.scan.ProjectScanIssue;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.ProjectAnalysisContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProjectScanServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void twoIndependentProjectsBothSucceedAndAllNineAnalyzersRunOncePerProject() throws Exception {
        Path root = createRoot("two-projects");
        createJavaProject(root.resolve("alpha"));
        createJavaScriptProject(root.resolve("beta"));

        List<IProjectAnalyzer> analyzers = new ArrayList<>();
        for (IProjectAnalyzer analyzer : ProjectAnalysisOrchestrator.defaultAnalyzers()) {
            analyzers.add(spy(analyzer));
        }
        ProjectAnalysisOrchestrator orchestrator =
            spy(new ProjectAnalysisOrchestrator(analyzers));
        ProjectScanService service =
            new ProjectScanService(new ProjectDiscoveryService(), orchestrator);

        ProjectScanResult result = service.scan(root);

        assertEquals(ProjectScanStatus.COMPLETE, result.getStatus());
        assertEquals(2, result.getSummary().getSucceededCount());
        assertEquals(2, result.getSummary().getAnalyzableCount());
        assertEquals(1, result.getSummary().getContainerCount());
        assertNotNull(projectAt(result, "alpha").getMetadata());
        assertNotNull(projectAt(result, "beta").getMetadata());
        verify(orchestrator, times(2))
            .analyzeProjectAllowingPartial(any(ProjectAnalysisContext.class));

        for (IProjectAnalyzer analyzer : analyzers) {
            ArgumentCaptor<ProjectAnalysisContext> contexts =
                ArgumentCaptor.forClass(ProjectAnalysisContext.class);
            verify(analyzer, times(2)).analyze(contexts.capture());
            Set<Path> roots = new HashSet<>();
            for (ProjectAnalysisContext context : contexts.getAllValues()) {
                roots.add(context.getProjectRoot());
            }
            assertEquals(Set.of(
                root.resolve("alpha").toRealPath(),
                root.resolve("beta").toRealPath()
            ), roots);
        }
    }

    @Test
    void oneProjectFailureIsIsolatedAndSuccessfulMetadataIsPreserved() throws Exception {
        Path root = createRoot("failure-isolation");
        createJavaProject(root.resolve("one"));
        createJavaProject(root.resolve("bad"));
        createJavaProject(root.resolve("three"));

        ProjectAnalysisOrchestrator real = new ProjectAnalysisOrchestrator();
        ProjectAnalysisOrchestrator orchestrator = spy(real);
        doAnswer(invocation -> {
            ProjectAnalysisContext context = invocation.getArgument(0);
            if ("bad".equals(context.getProjectRoot().getFileName().toString())) {
                throw new IllegalStateException("fixture failure");
            }
            return invocation.callRealMethod();
        }).when(orchestrator).analyzeProjectAllowingPartial(any(ProjectAnalysisContext.class));

        ProjectScanResult result =
            new ProjectScanService(new ProjectDiscoveryService(), orchestrator).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(ProjectScanProjectStatus.SUCCEEDED,
            projectAt(result, "one").getStatus());
        assertEquals(ProjectScanProjectStatus.FAILED,
            projectAt(result, "bad").getStatus());
        assertEquals(ProjectScanProjectStatus.SUCCEEDED,
            projectAt(result, "three").getStatus());
        assertNotNull(projectAt(result, "one").getMetadata());
        assertNull(projectAt(result, "bad").getMetadata());
        assertNotNull(projectAt(result, "three").getMetadata());
        assertEquals(2, result.getSummary().getSucceededCount());
        assertEquals(1, result.getSummary().getFailedCount());
        assertIssue(projectAt(result, "bad").getIssues(),
            ProjectScanIssue.Code.ANALYSIS_FAILED);
        verify(orchestrator, times(3))
            .analyzeProjectAllowingPartial(any(ProjectAnalysisContext.class));
    }

    @Test
    void pureContainerRootsAreNotAnalyzed() throws Exception {
        Path root = createRoot("container");
        createJavaProject(root.resolve("backend"));
        createJavaScriptProject(root.resolve("frontend"));

        ProjectAnalysisOrchestrator orchestrator = spy(new ProjectAnalysisOrchestrator());
        doReturn(new ProjectAnalysisOutcome(
            ProjectAnalysisStatus.COMPLETE,
            new ProjectMetadata(),
            List.of()
        )).when(orchestrator)
            .analyzeProjectAllowingPartial(any(ProjectAnalysisContext.class));
        ProjectScanResult result =
            new ProjectScanService(new ProjectDiscoveryService(), orchestrator).scan(root);

        assertEquals(ProjectScanProjectStatus.CONTAINER,
            projectAt(result, ".").getStatus());
        assertNull(projectAt(result, ".").getMetadata());
        verify(orchestrator, times(2))
            .analyzeProjectAllowingPartial(any(ProjectAnalysisContext.class));
        ArgumentCaptor<ProjectAnalysisContext> contexts =
            ArgumentCaptor.forClass(ProjectAnalysisContext.class);
        verify(orchestrator, times(2))
            .analyzeProjectAllowingPartial(contexts.capture());
        for (ProjectAnalysisContext context : contexts.getAllValues()) {
            assertNotEquals(root.toRealPath(), context.getProjectRoot());
        }
    }

    @Test
    void parentProjectExcludesNestedChildFiles() throws Exception {
        Path root = createRoot("parent-child");
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("tools/child"));
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");
        Files.writeString(root.resolve("tools/child/go.mod"), "module example.com/child");
        Files.writeString(root.resolve("tools/child/main.go"), "package main");

        ProjectScanResult result = new ProjectScanService().scan(root);

        ProjectScanProjectResult parent = projectAt(result, ".");
        assertEquals(ProjectScanProjectStatus.SUCCEEDED, parent.getStatus());
        assertEquals(List.of("Java"), parent.getMetadata().getLanguages());
        assertEquals(ProjectScanProjectStatus.SUCCEEDED,
            projectAt(result, "tools/child").getStatus());
        assertEquals(ProjectScanStatus.COMPLETE, result.getStatus());
    }

    @Test
    void siblingProjectsDoNotContaminateEachOther() throws Exception {
        Path root = createRoot("siblings");
        createJavaProject(root.resolve("backend"));
        createJavaScriptProject(root.resolve("frontend"));

        ProjectScanResult result = new ProjectScanService().scan(root);

        assertEquals(List.of("Java"),
            projectAt(result, "backend").getMetadata().getLanguages());
        assertEquals(List.of("TypeScript"),
            projectAt(result, "frontend").getMetadata().getLanguages());
        assertEquals(ProjectScanStatus.COMPLETE, result.getStatus());
    }

    @Test
    void discoveryPartialStatusPropagatesToProjectAndScanStatus() throws Exception {
        Path root = createRoot("partial-discovery");
        Files.createDirectories(root.resolve("bad/src"));
        Files.writeString(root.resolve("bad/pom.xml"), "<project>");
        Files.writeString(root.resolve("bad/src/Main.java"), "class Main {}");

        ProjectAnalysisOrchestrator orchestrator = spy(new ProjectAnalysisOrchestrator());
        doReturn(new ProjectMetadata()).when(orchestrator)
            .analyzeProject(any(ProjectAnalysisContext.class));
        ProjectScanResult result =
            new ProjectScanService(new ProjectDiscoveryService(), orchestrator).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(DiscoveryStatus.PARTIAL, result.getDiscoveryStatus());
        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, "bad").getStatus());
        assertEquals(DiscoveryStatus.PARTIAL,
            projectAt(result, "bad").getDiscoveryStatus());
        assertNotNull(projectAt(result, "bad").getMetadata());
        assertIssue(projectAt(result, "bad").getIssues(),
            ProjectScanIssue.Code.DISCOVERY_MALFORMED_MANIFEST);
    }

    @Test
    void discoveryFailureIsPreserved() throws Exception {
        Path missing = tempDir.resolve("missing");

        ProjectScanResult result = new ProjectScanService().scan(missing);

        assertEquals(ProjectScanStatus.FAILED, result.getStatus());
        assertEquals(DiscoveryStatus.FAILED, result.getDiscoveryStatus());
        assertFalse(result.getIssues().isEmpty());
        assertEquals(0, result.getSummary().getDiscoveredCount());
    }

    @Test
    void emptyDirectoryProducesMeaningfulCompleteResult() throws Exception {
        Path root = createRoot("empty");

        ProjectScanResult result = new ProjectScanService().scan(root);

        assertEquals(ProjectScanStatus.COMPLETE, result.getStatus());
        assertEquals(DiscoveryStatus.COMPLETE, result.getDiscoveryStatus());
        assertEquals(0, result.getSummary().getDiscoveredCount());
        assertEquals(0, result.getSummary().getAnalyzableCount());
        assertIssue(result.getIssues(), ProjectScanIssue.Code.NO_ANALYZABLE_PROJECTS);
    }

    @Test
    void traversalLimitIsSurfacedOnProjectAndScanStatus() throws Exception {
        Path root = createRoot("traversal-limit");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");

        FileTraversalPolicy policy = FileTraversalPolicy.builder()
            .maxDirectories(1)
            .build();
        ProjectDiscoveryService discovery = new ProjectDiscoveryService(policy);
        ProjectScanResult result =
            new ProjectScanService(discovery, new ProjectAnalysisOrchestrator()).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(DiscoveryStatus.PARTIAL, result.getDiscoveryStatus());
        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, ".").getStatus());
        assertNotNull(projectAt(result, ".").getMetadata());
        assertNotNull(projectAt(result, ".").getMetadata().getBuildInfo());
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.ANALYSIS_CONTEXT_PARTIAL);
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.TRAVERSAL_MAX_DIRECTORIES_REACHED);
        assertEquals(1, result.getSummary().getPartialCount());
    }

    @Test
    void partialTraversalWithInsufficientFilesFailsWithoutMetadata() throws Exception {
        Path root = createRoot("partial-insufficient");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");

        FileTraversalPolicy policy = FileTraversalPolicy.builder()
            .maxDepth(0)
            .build();
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(requiringFileAnalyzer("src/Main.java")));
        ProjectScanResult result = new ProjectScanService(
            new ProjectDiscoveryService(policy),
            orchestrator
        ).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(ProjectScanProjectStatus.FAILED,
            projectAt(result, ".").getStatus());
        assertNull(projectAt(result, ".").getMetadata());
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.ANALYZER_FAILED);
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.TRAVERSAL_MAX_DEPTH_REACHED);
    }

    @Test
    void analyzerFailureDuringPartialTraversalPreservesSuccessfulMetadata() throws Exception {
        Path root = createRoot("partial-analyzer-failure");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}");

        FileTraversalPolicy policy = FileTraversalPolicy.builder()
            .maxDepth(0)
            .build();
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(
                languageAnalyzer(),
                failingAnalyzer()
            ));
        ProjectScanResult result = new ProjectScanService(
            new ProjectDiscoveryService(policy),
            orchestrator
        ).scan(root);

        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, ".").getStatus());
        assertEquals(List.of("Java"),
            projectAt(result, ".").getMetadata().getLanguages());
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.ANALYZER_FAILED);
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.TRAVERSAL_MAX_DEPTH_REACHED);
    }

    @Test
    void multipleSuccessfulAnalyzersPreserveMetadataWhenOneFails() throws Exception {
        Path root = createRoot("analyzer-failure");
        createJavaProject(root);

        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(
                languageAnalyzer(),
                structureAnalyzer(),
                failingAnalyzer()
            ));
        ProjectScanResult result =
            new ProjectScanService(new ProjectDiscoveryService(), orchestrator).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, ".").getStatus());
        assertEquals(List.of("Java"),
            projectAt(result, ".").getMetadata().getLanguages());
        assertNotNull(projectAt(result, ".").getMetadata().getProjectStructure());
        assertIssue(projectAt(result, ".").getIssues(),
            ProjectScanIssue.Code.ANALYZER_FAILED);
    }

    @Test
    void successfulSiblingMetadataRemainsUsableWhenAnotherProjectIsPartial() throws Exception {
        Path root = createRoot("partial-sibling");
        createSimpleProject(root.resolve("simple"));
        createDeepProject(root.resolve("deep"));

        FileTraversalPolicy policy = FileTraversalPolicy.builder()
            .maxDepth(1)
            .build();
        ProjectScanResult result =
            new ProjectScanService(
                new ProjectDiscoveryService(policy),
                new ProjectAnalysisOrchestrator()
            ).scan(root);

        assertEquals(ProjectScanStatus.PARTIAL, result.getStatus());
        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, "deep").getStatus());
        assertNotNull(projectAt(result, "deep").getMetadata());
        assertEquals(ProjectScanProjectStatus.PARTIAL,
            projectAt(result, "simple").getStatus());
        assertNotNull(projectAt(result, "simple").getMetadata());
        assertEquals(List.of("Java"),
            projectAt(result, "simple").getMetadata().getLanguages());
    }

    private Path createRoot(String name) throws Exception {
        Path root = tempDir.resolve(name);
        Files.createDirectories(root);
        return root;
    }

    private void createJavaProject(Path projectRoot) throws Exception {
        Files.createDirectories(projectRoot.resolve("src/main/java"));
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
        Files.writeString(
            projectRoot.resolve("src/main/java/App.java"),
            "class App {}"
        );
    }

    private void createJavaScriptProject(Path projectRoot) throws Exception {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve("package.json"), "{\"name\":\"fixture\"}");
        Files.writeString(projectRoot.resolve("src/index.ts"), "export {}; ");
    }

    private void createSimpleProject(Path projectRoot) throws Exception {
        Files.createDirectories(projectRoot);
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
        Files.writeString(projectRoot.resolve("App.java"), "class App {}");
    }

    private void createDeepProject(Path projectRoot) throws Exception {
        Files.createDirectories(projectRoot.resolve("src/main/java"));
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
        Files.writeString(
            projectRoot.resolve("src/main/java/App.java"),
            "class App {}"
        );
    }

    private IProjectAnalyzer languageAnalyzer() {
        return new IProjectAnalyzer() {
            @Override
            public AnalysisResult analyze(Path projectRoot) throws Exception {
                return analyze(ProjectAnalysisContext.scan(projectRoot));
            }

            @Override
            public AnalysisResult analyze(ProjectAnalysisContext context) {
                LanguageAnalysisResult result = new LanguageAnalysisResult();
                result.setLanguages(List.of("Java"));
                result.setSuccess(true);
                return result;
            }
        };
    }

    private IProjectAnalyzer structureAnalyzer() {
        return new IProjectAnalyzer() {
            @Override
            public AnalysisResult analyze(Path projectRoot) throws Exception {
                return analyze(ProjectAnalysisContext.scan(projectRoot));
            }

            @Override
            public AnalysisResult analyze(ProjectAnalysisContext context) {
                ProjectStructureAnalysisResult result =
                    new ProjectStructureAnalysisResult();
                ProjectStructure structure = new ProjectStructure();
                structure.setFileCount(1);
                result.setProjectStructure(structure);
                result.setSuccess(true);
                return result;
            }
        };
    }

    private IProjectAnalyzer failingAnalyzer() {
        return new IProjectAnalyzer() {
            @Override
            public AnalysisResult analyze(Path projectRoot) {
                throw new IllegalStateException("fixture analyzer failure");
            }

            @Override
            public AnalysisResult analyze(ProjectAnalysisContext context) {
                throw new IllegalStateException("fixture analyzer failure");
            }
        };
    }

    private IProjectAnalyzer requiringFileAnalyzer(String requiredFile) {
        return new IProjectAnalyzer() {
            @Override
            public AnalysisResult analyze(Path projectRoot) throws Exception {
                return analyze(ProjectAnalysisContext.scan(projectRoot));
            }

            @Override
            public AnalysisResult analyze(ProjectAnalysisContext context) {
                if (context.findFile(requiredFile).isEmpty()) {
                    throw new IllegalStateException("Required file unavailable");
                }
                LanguageAnalysisResult result = new LanguageAnalysisResult();
                result.setLanguages(List.of("Java"));
                result.setSuccess(true);
                return result;
            }
        };
    }

    private ProjectScanProjectResult projectAt(
        ProjectScanResult result,
        String relativePath
    ) {
        return result.getProjects().stream()
            .filter(project -> relativePath.equals(project.getRelativePath()))
            .findFirst()
            .orElseThrow();
    }

    private void assertIssue(
        List<ProjectScanIssue> issues,
        ProjectScanIssue.Code code
    ) {
        assertTrue(issues.stream().anyMatch(issue -> issue.getCode() == code),
            "Missing issue " + code + " in " + issues);
    }
}
