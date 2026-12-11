package io.explainit.cli;

import io.explainit.scan.ProjectScanIssue;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.service.ProjectScanService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(
    name = "scan",
    mixinStandardHelpOptions = true,
    description = "Discover and analyze projects in a local directory."
)
public final class ScanCommand implements Callable<Integer> {

    @Parameters(
        index = "0",
        paramLabel = "DIRECTORY",
        description = "Local directory containing projects."
    )
    private Path directory;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;

    private final ProjectScanService scanService;
    private final ScanCacheService cacheService;

    public ScanCommand() {
        this(new ProjectScanService(), new ScanCacheService());
    }

    ScanCommand(ProjectScanService scanService, ScanCacheService cacheService) {
        if (scanService == null || cacheService == null) {
            throw new IllegalArgumentException(
                "Project scan service and cache service are required."
            );
        }
        this.scanService = scanService;
        this.cacheService = cacheService;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        Path normalized;
        try {
            normalized = directory.toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            err.printf("ERROR: Invalid directory path.%n");
            return 2;
        }

        if (!Files.exists(normalized)) {
            err.printf("ERROR: Directory does not exist: %s%n", normalized);
            return 2;
        }
        if (!Files.isDirectory(normalized)) {
            err.printf("ERROR: Path is not a directory: %s%n", normalized);
            return 2;
        }

        out.printf("Scanning: %s%n", normalized);
        final ProjectScanResult result;
        try {
            result = scanService.scan(normalized);
        } catch (RuntimeException e) {
            err.printf("ERROR: Scan failed: %s%n",
                e.getMessage() == null ? "Unexpected scan error." : e.getMessage());
            return 1;
        }

        ProjectScanSummary summary = result.getSummary();
        boolean allFailed = summary.getAnalyzableCount() > 0
            && summary.getFailedCount() == summary.getAnalyzableCount();
        if (result.getStatus() != ProjectScanStatus.FAILED && !allFailed) {
            try {
                cacheService.save(result);
            } catch (ScanCacheService.CacheException e) {
                err.printf("ERROR: %s%n", e.getMessage());
                return 1;
            }
        }
        printResult(result, out);
        if (allFailed) {
            out.println("All analyzable projects failed; the previous scan cache was preserved.");
            return 1;
        }
        if (result.getStatus() == ProjectScanStatus.FAILED) {
            out.println("The previous scan cache was preserved.");
            return 1;
        }
        if (summary.getAnalyzableCount() == 0) {
            out.println("No analyzable projects were found; the empty scan was saved.");
        }
        return 0;
    }

    private void printResult(ProjectScanResult result, PrintWriter out) {
        out.printf("Scan status: %s%n", result.getStatus());
        out.printf("Discovery status: %s%n", result.getDiscoveryStatus());

        ProjectScanSummary summary = result.getSummary();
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

        for (ProjectScanProjectResult project : result.getProjects()) {
            out.printf(
                "- %s [%s] - %s (%s, %s)%n",
                project.getName(),
                project.getRelativePath(),
                project.getStatus(),
                project.getEcosystem(),
                project.getRole()
            );
        }

        if (!result.getIssues().isEmpty()) {
            out.println("Scan issues:");
            for (ProjectScanIssue issue : result.getIssues()) {
                out.printf(
                    "  - [%s] %s: %s%n",
                    issue.getCode(),
                    issue.getRelativePath(),
                    issue.getMessage()
                );
            }
        }
    }
}
