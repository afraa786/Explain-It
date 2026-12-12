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

    @picocli.CommandLine.Option(names = "--json", description = "Print the technology inventory as JSON only.")
    private boolean json;

    @picocli.CommandLine.Option(names = "--max-depth", description = "Folder levels to search (default: 4).")
    private int maxDepth = io.explainit.discovery.ProjectRootFinder.DEFAULT_DEPTH;

    @picocli.CommandLine.Option(names = "--max-projects", description = "Projects to scan at most (default: 50).")
    private int maxProjects = io.explainit.discovery.ProjectRootFinder.DEFAULT_PROJECTS;

    @picocli.CommandLine.Option(names = "--project-timeout", paramLabel = "SECONDS",
        description = "Time limit for each project (default: 30).")
    private int projectTimeout = 30;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;

    private final ProjectScanService scanService;
    private final ScanCacheService cacheService;

    /** What to say after a scan a person reads; never used for --json. */
    private java.util.function.Consumer<PrintWriter> afterScan = out -> { };

    void afterScan(java.util.function.Consumer<PrintWriter> action) {
        this.afterScan = action;
    }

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

        if (maxDepth < 0 || maxProjects < 1 || projectTimeout < 1) {
            err.println("ERROR: --max-depth must be 0 or more; --max-projects and --project-timeout at least 1.");
            return 2;
        }
        if (!json) out.printf("Scanning: %s%n", normalized);
        java.time.Duration timeout = java.time.Duration.ofSeconds(projectTimeout);
        final BoundedScan.Outcome outcome;
        try {
            outcome = BoundedScan.run(normalized, maxDepth, maxProjects, timeout,
                scanService::scan, BoundedScan.analyzer(timeout), err);
        } catch (RuntimeException e) {
            err.printf("ERROR: Scan failed: %s%n",
                e.getMessage() == null ? "Unexpected scan error." : e.getMessage());
            return 1;
        }
        ProjectScanResult result = outcome.result();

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
        ProjectInventory.Inventory inventory = outcome.inventory();
        if (json) {
            java.util.Map<String, Object> document = new java.util.LinkedHashMap<>();
            document.put("root", inventory.root());
            document.put("projects", inventory.projects());
            document.put("languages", inventory.languages());
            document.put("technologies", inventory.technologies());
            document.put("skipped", outcome.skipped());
            out.println(new tools.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter()
                .writeValueAsString(document));
            out.flush();
            return allFailed || result.getStatus() == ProjectScanStatus.FAILED ? 1 : 0;
        }
        printResult(result, out);
        printInventory(inventory, out);
        if (!outcome.skipped().isEmpty()) {
            out.printf("%nSKIPPED%n");
            outcome.skipped().forEach(line -> out.println("  " + line));
        }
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
        afterScan.accept(out);
        return 0;
    }

    private void printInventory(ProjectInventory.Inventory inventory, PrintWriter out) {
        out.printf("%nPER PROJECT%n");
        for (ProjectInventory.Project project : inventory.projects()) {
            out.printf("%n%s [%s]%n", project.name(), project.path());
            if (!project.languages().isEmpty()) out.println("  Languages: " + project.languages().entrySet()
                .stream().map(e -> e.getKey() + " (" + e.getValue() + ")")
                .collect(java.util.stream.Collectors.joining(", ")));
            project.technologies().forEach((category, items) ->
                out.println("  " + category + ": " + String.join(", ", items.keySet())));
            project.problems().forEach(problem -> out.println("  Problem: " + problem));
        }
        out.printf("%nTECHNOLOGY PROFILE (all projects; heuristic, not proof of proficiency)%n");
        inventory.technologies().forEach((category, items) -> {
            out.printf("%n%s%n", category.toUpperCase(java.util.Locale.ROOT));
            items.forEach((name, uses) -> {
                Integer files = "Languages".equals(category) ? inventory.languages().get(name) : null;
                out.printf("  %s - %d project(s)%s%n", name, uses.size(),
                    files == null ? "" : ", " + files + " file(s)");
                uses.forEach(use -> out.printf("    %s: %s%n", use.project(), use.evidence()));
            });
        });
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
