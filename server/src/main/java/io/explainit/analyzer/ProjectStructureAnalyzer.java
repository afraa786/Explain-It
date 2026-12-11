package io.explainit.analyzer;

import io.explainit.dto.ProjectStructureAnalysisResult;
import io.explainit.dto.ProjectStructure;
import io.explainit.util.ProjectAnalysisContext;
import java.nio.file.Path;

/**
 * Analyzes project structure: directory layout, file counts, sizes, and organization.
 */
public class ProjectStructureAnalyzer implements IProjectAnalyzer {
    
    @Override
    public ProjectStructureAnalysisResult analyze(Path projectRoot) throws Exception {
        return analyze(ProjectAnalysisContext.scan(projectRoot));
    }

    @Override
    public ProjectStructureAnalysisResult analyze(ProjectAnalysisContext context) {
        ProjectStructureAnalysisResult result = new ProjectStructureAnalysisResult();
        
        ProjectStructure structure = new ProjectStructure();
        Path projectRoot = context.getProjectRoot();
        
        // Detect standard source directory
        String sourceDir = "src/main/java";
        if (context.directoryExists(sourceDir)) {
            structure.setSourceDirectory(sourceDir);
        } else if (context.directoryExists("src")) {
            structure.setSourceDirectory("src");
        } else {
            structure.setSourceDirectory("unknown");
        }
        
        // Detect resources directory
        String resourcesDir = "src/main/resources";
        if (context.directoryExists(resourcesDir)) {
            structure.setResourcesDirectory(resourcesDir);
        } else {
            structure.setResourcesDirectory("unknown");
        }
        
        // Detect test directory
        String testDir = "src/test/java";
        if (context.directoryExists(testDir)) {
            structure.setTestDirectory(testDir);
        } else if (context.directoryExists("test")) {
            structure.setTestDirectory("test");
        } else {
            structure.setTestDirectory("unknown");
        }
        
        // Count files and calculate metrics
        long javaClassCount = context.countFilesByExtension("java");
        structure.setCurrentClasses((int) javaClassCount);
        
        // Calculate total files, size, and directory count
        long totalFiles = context.countAllFiles();
        structure.setFileCount((int) totalFiles);
        
        long totalSizeBytes = context.getScanResult().getTotalSizeBytes();
        double totalSizeMB = totalSizeBytes / (1024.0 * 1024.0);
        structure.setTotalSizeMB(Math.round(totalSizeMB * 100.0) / 100.0);
        
        long directoryCount = context.countDirectories();
        structure.setDirectories((int) directoryCount);
        
        structure.setRootPath(projectRoot.toString());
        
        result.setProjectStructure(structure);
        result.setSuccess(true);
        return result;
    }
}
