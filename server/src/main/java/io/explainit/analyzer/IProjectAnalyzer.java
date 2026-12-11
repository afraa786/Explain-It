package io.explainit.analyzer;

import io.explainit.dto.AnalysisResult;
import java.nio.file.Path;
import io.explainit.util.ProjectAnalysisContext;

/**
 * Base interface for all project analyzers.
 * Each analyzer is responsible for a specific concern and returns a strongly-typed AnalysisResult.
 */
public interface IProjectAnalyzer {
    /**
     * Analyze a project and return structured results.
     * 
     * @param projectRoot Path to the project root directory
     * @return AnalysisResult containing analyzer-specific structured data
     * @throws Exception if analysis fails
     */
    AnalysisResult analyze(Path projectRoot) throws Exception;

    /**
     * Analyze using a pre-scanned, bounded file view. The default retains compatibility
     * for custom analyzers that only implement the original Path-based method.
     */
    default AnalysisResult analyze(ProjectAnalysisContext context) throws Exception {
        return analyze(context.getProjectRoot());
    }
}
