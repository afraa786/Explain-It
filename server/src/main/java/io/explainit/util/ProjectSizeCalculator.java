package io.explainit.util;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Calculates project size from the shared, exclusion-aware traversal result.
 */
public class ProjectSizeCalculator {

    /**
     * @return [totalSizeBytes, totalFileCount]
     */
    public static long[] calculateProjectSize(Path projectRoot) throws IOException {
        ProjectAnalysisContext context = ProjectAnalysisContext.scan(projectRoot);
        if (context.getScanResult().isPartial()) {
            throw new IOException("Filesystem traversal was incomplete.");
        }
        return calculateProjectSize(context);
    }

    public static long[] calculateProjectSize(ProjectAnalysisContext context) {
        return new long[] {
            context.getScanResult().getTotalSizeBytes(),
            context.getScanResult().getFilesVisited()
        };
    }

    public static double bytesToMB(long bytes) {
        return Math.round((bytes / (1024.0 * 1024.0)) * 100.0) / 100.0;
    }
}
