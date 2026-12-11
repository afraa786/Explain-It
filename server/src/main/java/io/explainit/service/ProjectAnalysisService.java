package io.explainit.service;

import io.explainit.analyzer.*;
import io.explainit.dto.ProjectMetadata;
import io.explainit.util.ProjectAnalysisContext;
import org.springframework.stereotype.Service;
import java.nio.file.Path;

/**
 * Service layer for project analysis.
 * Delegates to ProjectAnalysisOrchestrator which manages all analyzers.
 */
@Service
public class ProjectAnalysisService {
    
    private final ProjectAnalysisOrchestrator orchestrator = new ProjectAnalysisOrchestrator();
    
    /**
     * Analyze a project and return comprehensive metadata.
     * Uses the ProjectAnalysisOrchestrator to invoke all analyzers
     * and aggregate their results into a single ProjectMetadata object.
     *
     * @param projectRoot The root path of the project
     * @return Complete ProjectMetadata with all analysis results
     * @throws Exception if analysis fails
     */
    public ProjectMetadata analyzeProject(Path projectRoot) throws Exception {
        return orchestrator.analyzeProject(projectRoot);
    }

    /**
     * Analyze a project using a pre-scanned file scope. Callers can inspect the
     * context afterward, including when analysis fails due to partial traversal.
     */
    public ProjectMetadata analyzeProject(ProjectAnalysisContext context) {
        return orchestrator.analyzeProject(context);
    }
}
