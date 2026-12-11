package io.explainit.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.util.concurrent.Callable;

@Command(
    name = "projects",
    mixinStandardHelpOptions = true,
    description = "List projects from the latest local scan."
)
public final class ProjectsCommand implements Callable<Integer> {

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;

    private final ScanCacheService cacheService;

    public ProjectsCommand() {
        this(new ScanCacheService());
    }

    ProjectsCommand(ScanCacheService cacheService) {
        if (cacheService == null) {
            throw new IllegalArgumentException("Scan cache service is required.");
        }
        this.cacheService = cacheService;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        final LatestScanMetadata metadata;
        try {
            metadata = cacheService.load().orElse(null);
        } catch (ScanCacheService.CacheException e) {
            err.printf("ERROR: %s%n", e.getMessage());
            return 1;
        }
        if (metadata == null) {
            err.println("No previous scan is available. Run 'explainit scan <directory>'.");
            return 1;
        }

        out.printf(
            "Latest scan: %s (status=%s, discovery=%s)%n",
            metadata.getScanRootName(),
            metadata.getScanStatus(),
            metadata.getDiscoveryStatus()
        );
        LatestScanMetadata.Summary summary = metadata.getSummary();
        out.printf(
            "Projects: discovered=%d analyzable=%d succeeded=%d partial=%d "
                + "failed=%d skipped=%d containers=%d%n",
            summary.getDiscoveredCount(),
            summary.getAnalyzableCount(),
            summary.getSucceededCount(),
            summary.getPartialCount(),
            summary.getFailedCount(),
            summary.getSkippedCount(),
            summary.getContainerCount()
        );
        for (LatestScanMetadata.Project project : metadata.getProjects()) {
            out.printf(
                "- %s [%s] - %s%n",
                project.getName(),
                project.getRelativePath(),
                project.getStatus()
            );
        }
        return 0;
    }
}
