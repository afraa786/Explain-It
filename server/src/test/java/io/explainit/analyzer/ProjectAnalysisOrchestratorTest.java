package io.explainit.analyzer;

import io.explainit.dto.ProjectMetadata;
import io.explainit.dto.AnalysisResult;
import io.explainit.util.ProjectAnalysisContext;
import io.explainit.util.FileTraversalPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectAnalysisOrchestratorTest {

    @TempDir
    Path projectRoot;

    @Test
    void analyzeProject_executesEveryRegisteredAnalyzerOnceAndAggregatesResults() throws Exception {
        createProjectFixture();

        List<IProjectAnalyzer> registeredAnalyzers = ProjectAnalysisOrchestrator.defaultAnalyzers();
        Set<String> registeredAnalyzerNames = new HashSet<>();
        for (IProjectAnalyzer analyzer : registeredAnalyzers) {
            registeredAnalyzerNames.add(analyzer.getClass().getSimpleName());
        }
        assertEquals(Set.of(
            "LanguageAnalyzer",
            "FrameworkAnalyzer",
            "BuildInfoAnalyzer",
            "EntryPointAnalyzer",
            "ConfigFileAnalyzer",
            "DataLayerAnalyzer",
            "SecurityAnalyzer",
            "ApiAnalyzer",
            "ProjectStructureAnalyzer"
        ), registeredAnalyzerNames);

        List<IProjectAnalyzer> analyzers = new ArrayList<>();
        for (IProjectAnalyzer analyzer : registeredAnalyzers) {
            analyzers.add(spy(analyzer));
        }

        assertEquals(9, analyzers.size());

        ProjectAnalysisOrchestrator orchestrator = new ProjectAnalysisOrchestrator(analyzers);
        ProjectMetadata metadata = orchestrator.analyzeProject(projectRoot);

        ProjectAnalysisContext sharedContext = null;
        for (IProjectAnalyzer analyzer : analyzers) {
            ArgumentCaptor<ProjectAnalysisContext> analysisContext =
                ArgumentCaptor.forClass(ProjectAnalysisContext.class);
            verify(analyzer, times(1)).analyze(analysisContext.capture());
            if (sharedContext == null) {
                sharedContext = analysisContext.getValue();
            } else {
                assertSame(sharedContext, analysisContext.getValue());
            }
        }
        assertNotNull(sharedContext);
        assertEquals(projectRoot.toRealPath(), sharedContext.getProjectRoot());
        assertEquals(List.of("Java"), metadata.getLanguages());
        assertEquals("Java", metadata.getPrimaryLanguage());
        assertEquals("17", metadata.getLanguageVersion());
        assertTrue(metadata.getFrameworks().contains("Spring Boot"));
        assertEquals("HIGH", metadata.getFrameworkConfidence());
        assertEquals("JVM", metadata.getEcosystemType());
        assertNotNull(metadata.getFrameworkDetection());
        assertEquals("Maven", metadata.getBuildInfo().getBuildTool());
        assertEquals("3.2.0", metadata.getBuildInfo().getSpringBootVersion());
        assertTrue(metadata.getBuildInfo().getDependencies()
            .contains("org.springframework.boot:spring-boot-starter-security"));
        assertFalse(metadata.getBuildInfo().getDependencies()
            .contains("org.springframework.boot:spring-boot-starter-parent"));
        assertEquals(metadata.getBuildInfo().getDependencies().size(), metadata.getDependencyCount());
        assertTrue(metadata.isMultiModule());
        assertEquals(2, metadata.getModuleCount());
        assertTrue(metadata.getEntryPoints().stream()
            .anyMatch(entryPoint -> "example.Application".equals(entryPoint.getClassName())));
        assertTrue(metadata.getEntryPoints().stream()
            .anyMatch(entryPoint -> "example.ItemsController".equals(entryPoint.getClassName())));
        assertEquals("SPRING_BOOT", metadata.getEntryType());
        assertEquals(metadata.getEntryPoints().size(), metadata.getTotalEntryPoints());
        assertTrue(metadata.getConfigFiles().stream()
            .anyMatch(configFile -> "pom.xml".equals(configFile.getFile())));
        assertEquals(metadata.getConfigFiles().size(), metadata.getTotalConfigFiles());
        assertEquals("LOW", metadata.getConfigComplexity());
        assertTrue(metadata.isApiDetected());
        assertTrue(metadata.getApiRoutes().stream()
            .anyMatch(route -> "/items".equals(route.getPath())));
        assertEquals(1, metadata.getControllerCount());
        assertEquals(metadata.getApiRoutes().size(), metadata.getEndpointCount());
        assertEquals(2, metadata.getEndpointsByMethod().get("GET"));
        assertEquals(1, metadata.getSecuredEndpoints());
        assertEquals(0, metadata.getPublicEndpoints());
        assertEquals("BASIC_CRUD", metadata.getRestMaturityLevel());
        assertTrue(metadata.getDataLayerDetections().stream()
            .anyMatch(detection -> "PostgreSQL".equals(detection.getName())));
        assertEquals(1, metadata.getEntityCount());
        assertEquals(1, metadata.getRepositoryCount());
        assertEquals("HikariCP", metadata.getConnectionPooling());
        assertTrue(metadata.getSecurityDetections().stream()
            .anyMatch(detection -> "Spring Security".equals(detection.getName())));
        assertNotNull(metadata.getProjectStructure());
        assertTrue(metadata.getProjectStructure().getCurrentClasses() > 0);
        assertNotNull(metadata.getSummary());
    }

    @Test
    void analyzeProject_throwsWhenAnAnalyzerFails() throws Exception {
        IOException failure = new IOException("fixture analyzer failure");
        AtomicInteger executions = new AtomicInteger();
        IProjectAnalyzer failingAnalyzer = projectPath -> {
            assertEquals(projectRoot.toRealPath(), projectPath);
            executions.incrementAndGet();
            throw failure;
        };
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(failingAnalyzer));

        IllegalStateException thrown = assertThrows(
            IllegalStateException.class,
            () -> orchestrator.analyzeProject(projectRoot)
        );

        assertTrue(thrown.getMessage().contains("failed in analyzer"));
        assertSame(failure, thrown.getCause());
        assertEquals(1, executions.get());
    }

    @Test
    void analyzeProject_keepsStrictPartialTraversalBehavior() throws Exception {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
        Files.writeString(projectRoot.resolve("src/Main.java"), "class Main {}");

        ProjectAnalysisContext context = ProjectAnalysisContext.scan(
            projectRoot,
            FileTraversalPolicy.builder().maxDepth(0).build(),
            List.of()
        );
        assertTrue(context.getScanResult().isPartial());

        ProjectAnalysisOrchestrator orchestrator = new ProjectAnalysisOrchestrator();
        assertThrows(
            IllegalStateException.class,
            () -> orchestrator.analyzeProject(context)
        );
    }

    @Test
    void analyzeProject_throwsWhenAnAnalyzerReturnsNull() {
        IProjectAnalyzer analyzer = path -> null;
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(analyzer));

        IllegalStateException thrown = assertThrows(
            IllegalStateException.class,
            () -> orchestrator.analyzeProject(projectRoot)
        );

        assertTrue(thrown.getCause().getMessage().contains("returned no result"));
    }

    @Test
    void analyzeProject_throwsWhenAnAnalyzerReportsFailure() {
        IProjectAnalyzer analyzer = path -> {
            AnalysisResult result = new AnalysisResult("test");
            result.setSuccess(false);
            result.setMessage("analysis failed");
            return result;
        };
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(analyzer));

        IllegalStateException thrown = assertThrows(
            IllegalStateException.class,
            () -> orchestrator.analyzeProject(projectRoot)
        );

        assertEquals("analysis failed", thrown.getCause().getMessage());
    }

    @Test
    void analyzeProject_throwsWhenAnAnalyzerReturnsUnsupportedResultType() {
        IProjectAnalyzer analyzer = path -> new AnalysisResult("unsupported");
        ProjectAnalysisOrchestrator orchestrator =
            new ProjectAnalysisOrchestrator(List.of(analyzer));

        IllegalStateException thrown = assertThrows(
            IllegalStateException.class,
            () -> orchestrator.analyzeProject(projectRoot)
        );

        assertTrue(thrown.getCause().getMessage().contains("Unsupported analyzer result type"));
    }

    @Test
    void constructor_rejectsDuplicateAnalyzerTypes() {
        LanguageAnalyzer analyzer = new LanguageAnalyzer();

        assertThrows(
            IllegalArgumentException.class,
            () -> new ProjectAnalysisOrchestrator(List.of(analyzer, new LanguageAnalyzer()))
        );
    }

    private void createProjectFixture() throws IOException {
        Path javaSource = projectRoot.resolve("src/main/java/example");
        Path resources = projectRoot.resolve("src/main/resources");
        Files.createDirectories(javaSource);
        Files.createDirectories(resources);

        Files.writeString(projectRoot.resolve("pom.xml"),
            "<project><parent><groupId>org.springframework.boot</groupId>" +
                "<artifactId>spring-boot-starter-parent</artifactId><version>3.2.0</version></parent>" +
                "<properties><java.version>17</java.version></properties>" +
                "<modules><module>core</module><module>service</module></modules><dependencies>" +
                "<dependency><groupId>org.springframework.boot</groupId>" +
                "<artifactId>spring-boot-starter-web</artifactId></dependency>" +
                "<dependency><groupId>org.springframework.boot</groupId>" +
                "<artifactId>spring-boot-starter-security</artifactId></dependency>" +
                "<dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId></dependency>" +
                "<dependency><groupId>com.zaxxer</groupId><artifactId>HikariCP</artifactId></dependency>" +
                "</dependencies></project>");

        Files.writeString(javaSource.resolve("Application.java"),
            "package example; @SpringBootApplication public class Application {" +
                "public static void main(String[] args) { } }");
        Files.writeString(javaSource.resolve("ItemsController.java"),
            "package example; @RestController @PreAuthorize(\"hasRole('USER')\") " +
                "@RequestMapping(\"/api\") public class ItemsController {" +
                "@GetMapping(\"/items\") public String items() { return \"items\"; } }");
        Files.writeString(javaSource.resolve("Item.java"),
            "package example; @Entity public class Item { }");
        Files.writeString(javaSource.resolve("ItemRepository.java"),
            "package example; @Repository public interface ItemRepository extends Repository<Item, Long> { }");
        Files.writeString(resources.resolve("application.properties"),
            "spring.datasource.url=jdbc:postgresql://localhost/app");
    }
}
