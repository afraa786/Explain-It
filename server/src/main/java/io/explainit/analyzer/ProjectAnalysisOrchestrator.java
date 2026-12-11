package io.explainit.analyzer;

import io.explainit.dto.*;
import io.explainit.util.ProjectAnalysisContext;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.*;

/**
 * Runs each project analyzer once and aggregates its typed result.
 */
public class ProjectAnalysisOrchestrator {

    private static final Logger logger = LoggerFactory.getLogger(ProjectAnalysisOrchestrator.class);

    private final List<IProjectAnalyzer> analyzers;

    public ProjectAnalysisOrchestrator() {
        this(defaultAnalyzers());
    }

    public ProjectAnalysisOrchestrator(List<IProjectAnalyzer> analyzers) {
        Objects.requireNonNull(analyzers, "analyzers must not be null");

        List<IProjectAnalyzer> configuredAnalyzers = new ArrayList<>(analyzers);
        Set<Class<?>> analyzerTypes = new HashSet<>();
        for (IProjectAnalyzer analyzer : configuredAnalyzers) {
            Objects.requireNonNull(analyzer, "analyzer must not be null");
            if (!analyzerTypes.add(analyzer.getClass())) {
                throw new IllegalArgumentException(
                    "Analyzer type is registered more than once: " + analyzer.getClass().getName()
                );
            }
        }
        this.analyzers = Collections.unmodifiableList(configuredAnalyzers);
    }

    public static List<IProjectAnalyzer> defaultAnalyzers() {
        return Arrays.asList(
            new LanguageAnalyzer(),
            new FrameworkAnalyzer(),
            new BuildInfoAnalyzer(),
            new EntryPointAnalyzer(),
            new ConfigFileAnalyzer(),
            new DataLayerAnalyzer(),
            new SecurityAnalyzer(),
            new ApiAnalyzer(),
            new ProjectStructureAnalyzer()
        );
    }

    /**
     * Analyze a project and return its aggregated metadata.
     *
     * @param projectRoot path to the project root
     * @return the complete project metadata
     * @throws IllegalStateException if an analyzer fails or returns an invalid result
     */
    public ProjectMetadata analyzeProject(Path projectRoot) {
        Objects.requireNonNull(projectRoot, "projectRoot must not be null");

        final ProjectAnalysisContext context;
        try {
            context = ProjectAnalysisContext.scan(projectRoot);
        } catch (IOException e) {
            throw new IllegalStateException("Project filesystem could not be scanned.", e);
        }

        return analyzeProject(context);
    }

    public ProjectMetadata analyzeProject(ProjectAnalysisContext context) {
        Objects.requireNonNull(context, "context must not be null");

        ProjectMetadata metadata = new ProjectMetadata();
        Path projectName = context.getProjectRoot().getFileName();
        metadata.setProjectRootName(
            projectName == null ? "project" : projectName.toString()
        );

        for (IProjectAnalyzer analyzer : analyzers) {
            try {
                AnalysisResult result = analyzer.analyze(context);
                if (result == null) {
                    throw new IllegalStateException("Analyzer returned no result");
                }
                if (!result.isSuccess()) {
                    throw new IllegalStateException(
                        result.getMessage() == null ? "Analyzer reported failure" : result.getMessage()
                    );
                }
                aggregateResult(metadata, result);
            } catch (Exception e) {
                logger.error(
                    "Analyzer {} failed while analyzing project {}",
                    analyzer.getClass().getSimpleName(),
                    metadata.getProjectRootName(),
                    e
                );
                throw new IllegalStateException(
                    "Project analysis failed in analyzer " + analyzer.getClass().getSimpleName(),
                    e
                );
            }
        }

        generateSummary(metadata);
        if (context.getScanResult().isPartial()) {
            throw new IllegalStateException("Project analysis was incomplete because filesystem issues occurred.");
        }
        return metadata;
    }

    /**
     * Analyze a pre-scanned scope while preserving usable metadata from partial
     * traversal or analyzer failures. This is for scan orchestration only; the
     * existing analyzeProject methods retain their strict single-project behavior.
     */
    public ProjectAnalysisOutcome analyzeProjectAllowingPartial(
        ProjectAnalysisContext context
    ) {
        Objects.requireNonNull(context, "context must not be null");

        ProjectMetadata metadata = new ProjectMetadata();
        Path projectName = context.getProjectRoot().getFileName();
        metadata.setProjectRootName(
            projectName == null ? "project" : projectName.toString()
        );

        List<ProjectAnalysisFailure> failures = new ArrayList<>();
        int successfulAnalyzers = 0;
        for (IProjectAnalyzer analyzer : analyzers) {
            try {
                AnalysisResult result = analyzer.analyze(context);
                if (result == null) {
                    throw new IllegalStateException("Analyzer returned no result");
                }
                if (!result.isSuccess()) {
                    throw new IllegalStateException(
                        result.getMessage() == null
                            ? "Analyzer reported failure"
                            : result.getMessage()
                    );
                }
                aggregateResult(metadata, result);
                successfulAnalyzers++;
            } catch (Exception e) {
                String analyzerName = analyzer.getClass().getSimpleName();
                logger.error(
                    "Analyzer {} failed while analyzing project {}",
                    analyzerName,
                    metadata.getProjectRootName(),
                    e
                );
                failures.add(new ProjectAnalysisFailure(
                    analyzerName,
                    "Analyzer " + analyzerName + " failed while analyzing project."
                ));
            }
        }

        if (successfulAnalyzers == 0) {
            return new ProjectAnalysisOutcome(
                ProjectAnalysisStatus.FAILED,
                null,
                failures
            );
        }

        generateSummary(metadata);
        ProjectAnalysisStatus status = context.getScanResult().isPartial()
            || !failures.isEmpty()
                ? ProjectAnalysisStatus.PARTIAL
                : ProjectAnalysisStatus.COMPLETE;
        return new ProjectAnalysisOutcome(status, metadata, failures);
    }

    private void aggregateResult(ProjectMetadata metadata, AnalysisResult result) {
        if (result instanceof LanguageAnalysisResult) {
            metadata.setLanguages(((LanguageAnalysisResult) result).getLanguages());
        } else if (result instanceof FrameworkAnalysisResult) {
            aggregateFrameworkResult(metadata, (FrameworkAnalysisResult) result);
        } else if (result instanceof BuildAnalysisResult) {
            aggregateBuildResult(metadata, (BuildAnalysisResult) result);
        } else if (result instanceof EntryPointAnalysisResult) {
            aggregateEntryPointResult(metadata, (EntryPointAnalysisResult) result);
        } else if (result instanceof ConfigAnalysisResult) {
            aggregateConfigResult(metadata, (ConfigAnalysisResult) result);
        } else if (result instanceof DataLayerAnalysisResult) {
            aggregateDataLayerResult(metadata, (DataLayerAnalysisResult) result);
        } else if (result instanceof SecurityAnalysisResult) {
            aggregateSecurityResult(metadata, (SecurityAnalysisResult) result);
        } else if (result instanceof ApiAnalysisResult) {
            aggregateApiResult(metadata, (ApiAnalysisResult) result);
        } else if (result instanceof ProjectStructureAnalysisResult) {
            metadata.setProjectStructure(((ProjectStructureAnalysisResult) result).getProjectStructure());
        } else {
            throw new IllegalStateException(
                "Unsupported analyzer result type: " + result.getClass().getName()
            );
        }
    }

    private void aggregateFrameworkResult(ProjectMetadata metadata, FrameworkAnalysisResult result) {
        metadata.setPrimaryLanguage(result.getPrimaryLanguage());
        metadata.setFrameworkConfidence(result.getConfidence());
        metadata.setEcosystemType(result.getEcosystemType());

        List<FrameworkDetectionResult> detections = result.getAllDetections();
        if (detections != null && !detections.isEmpty()) {
            FrameworkDetectionResult detection = detections.get(0);
            metadata.setFrameworkDetection(detection);

            if (detection.getAllDetectedLanguages() != null) {
                Set<String> languages = new LinkedHashSet<>();
                if (metadata.getLanguages() != null) {
                    languages.addAll(metadata.getLanguages());
                }
                languages.addAll(detection.getAllDetectedLanguages());
                metadata.setLanguages(new ArrayList<>(languages));
            }
            if (detection.getLanguageVersion() != null
                && !detection.getLanguageVersion().trim().isEmpty()
                && !"Unknown".equalsIgnoreCase(detection.getLanguageVersion())) {
                metadata.setLanguageVersion(detection.getLanguageVersion());
            }

            if (detection.getFrameworks() != null) {
                Set<String> frameworkNames = new LinkedHashSet<>();
                for (DetectionResult framework : detection.getFrameworks()) {
                    if (framework.getName() != null) {
                        frameworkNames.add(framework.getName());
                    }
                }
                metadata.setFrameworks(new ArrayList<>(frameworkNames));
            }
        } else if (result.getPrimaryFramework() != null) {
            metadata.setFrameworks(Collections.singletonList(result.getPrimaryFramework()));
        }

        String version = result.getPrimaryFrameworkVersion();
        if (version != null && !version.trim().isEmpty() && !"Unknown".equalsIgnoreCase(version)) {
            BuildInfo buildInfo = metadata.getBuildInfo();
            if (buildInfo == null) {
                buildInfo = new BuildInfo();
                metadata.setBuildInfo(buildInfo);
            }
            buildInfo.setSpringBootVersion(version);
        }
    }

    private void aggregateBuildResult(ProjectMetadata metadata, BuildAnalysisResult result) {
        BuildInfo existingBuildInfo = metadata.getBuildInfo();
        BuildInfo buildInfo = new BuildInfo();
        buildInfo.setBuildTool(result.getBuildTool());
        buildInfo.setJavaVersion(result.getJavaVersion());
        buildInfo.setDependencies(
            result.getDependencies() == null ? null : new ArrayList<>(result.getDependencies())
        );
        if (existingBuildInfo != null) {
            buildInfo.setSpringBootVersion(existingBuildInfo.getSpringBootVersion());
        }
        metadata.setBuildInfo(buildInfo);

        metadata.setDependencyCount(result.getDependencyCount());
        metadata.setMultiModule(result.isMultiModule());
        metadata.setModuleCount(result.getModuleCount());
        if (result.getLanguageVersion() != null
            && !result.getLanguageVersion().trim().isEmpty()
            && !"Node.js".equalsIgnoreCase(result.getLanguageVersion())) {
            metadata.setLanguageVersion(result.getLanguageVersion());
        }

        ProjectSizeInfo sizeInfo = new ProjectSizeInfo(
            (long) (result.getProjectSizeMB() * 1024 * 1024),
            result.getTotalFileCount()
        );
        metadata.setProjectSize(sizeInfo);
    }

    private void aggregateEntryPointResult(ProjectMetadata metadata, EntryPointAnalysisResult result) {
        List<EntryPoint> entryPoints = new ArrayList<>();
        if (result.getPrimaryEntryPointDetails() != null) {
            entryPoints.add(result.getPrimaryEntryPointDetails());
        }
        if (result.getSecondaryEntryPoints() != null) {
            entryPoints.addAll(result.getSecondaryEntryPoints());
        }
        metadata.setEntryPoints(entryPoints);
        metadata.setEntryType(result.getEntryType());
        metadata.setTotalEntryPoints(result.getTotalEntryPoints());
    }

    private void aggregateConfigResult(ProjectMetadata metadata, ConfigAnalysisResult result) {
        List<ConfigFile> allConfigs = new ArrayList<>();
        if (result.getRuntimeConfigs() != null) allConfigs.addAll(result.getRuntimeConfigs());
        if (result.getSecurityConfigs() != null) allConfigs.addAll(result.getSecurityConfigs());
        if (result.getBuildConfigs() != null) allConfigs.addAll(result.getBuildConfigs());
        if (result.getInfrastructureConfigs() != null) allConfigs.addAll(result.getInfrastructureConfigs());
        metadata.setConfigFiles(allConfigs);
        metadata.setTotalConfigFiles(result.getTotalConfigFiles());
        metadata.setConfigComplexity(result.getConfigComplexity());
    }

    private void aggregateDataLayerResult(ProjectMetadata metadata, DataLayerAnalysisResult result) {
        metadata.setDataLayerDetections(result.getDetections());

        List<String> hints = new ArrayList<>();
        if (result.getDatabase() != null) {
            hints.add("Database: " + result.getDatabase());
        }
        if (result.getOrm() != null) {
            hints.add("ORM: " + result.getOrm());
        }
        if (result.getMigrationToolsDetected() != null && !result.getMigrationToolsDetected().isEmpty()) {
            hints.add("Migrations: " + String.join(", ", result.getMigrationToolsDetected()));
        }
        metadata.setDataLayerHints(hints);
        metadata.setEntityCount(result.getEntityCount());
        metadata.setRepositoryCount(result.getRepositoryCount());
        metadata.setConnectionPooling(result.getConnectionPooling());
    }

    private void aggregateSecurityResult(ProjectMetadata metadata, SecurityAnalysisResult result) {
        List<DetectionResult> detections = result.getDetections();
        metadata.setSecurityDetections(detections);

        List<String> hints = new ArrayList<>();
        if (detections != null) {
            for (DetectionResult detection : detections) {
                if (detection.getName() != null) {
                    hints.add(detection.getName());
                }
            }
        }
        metadata.setSecurityHints(hints);
    }

    private void aggregateApiResult(ProjectMetadata metadata, ApiAnalysisResult result) {
        metadata.setApiDetected(result.getEndpointCount() > 0);
        metadata.setApiRoutes(result.getRoutes());
        metadata.setControllerCount(result.getControllerCount());
        metadata.setEndpointCount(result.getEndpointCount());
        metadata.setEndpointsByMethod(result.getEndpointsByMethod());
        metadata.setSecuredEndpoints(result.getSecuredEndpoints());
        metadata.setPublicEndpoints(result.getPublicEndpoints());
        metadata.setRestMaturityLevel(result.getRestMaturityLevel());
    }

    private void generateSummary(ProjectMetadata metadata) {
        StringBuilder summary = new StringBuilder();

        if (metadata.getProjectRootName() != null && !metadata.getProjectRootName().isEmpty()) {
            summary.append("Project: ").append(metadata.getProjectRootName());
        }
        if (metadata.getLanguages() != null && !metadata.getLanguages().isEmpty()) {
            summary.append(" | Language: ").append(metadata.getLanguages().get(0));
        }
        if (metadata.getFrameworks() != null && !metadata.getFrameworks().isEmpty()) {
            summary.append(" | Framework: ").append(metadata.getFrameworks().get(0));
        }
        if (metadata.getBuildInfo() != null && metadata.getBuildInfo().getBuildTool() != null) {
            summary.append(" | Build: ").append(metadata.getBuildInfo().getBuildTool());
        }
        if (metadata.getProjectSize() != null) {
            summary.append(" | Size: ")
                .append(metadata.getProjectSize().getTotalSizeMB())
                .append(" MB (")
                .append(metadata.getProjectSize().getTotalFileCount())
                .append(" files)");
        }
        if (metadata.getEntryPoints() != null && !metadata.getEntryPoints().isEmpty()) {
            summary.append(" | Entry Points: ").append(metadata.getEntryPoints().size());
        }
        if (metadata.isApiDetected() && metadata.getApiRoutes() != null) {
            summary.append(" | API Endpoints: ").append(metadata.getApiRoutes().size());
        }

        metadata.setSummary(summary.toString());
    }
}
