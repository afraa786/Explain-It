package io.explainit.cli;

import io.explainit.scan.ProjectScanProjectStatus;
import java.io.PrintWriter;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;

@Command(name = "profile", mixinStandardHelpOptions = true,
    description = "Show technology evidence from the latest local scan.")
public final class ProfileCommand implements Callable<Integer> {
    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final ScanCacheService cacheService;

    public ProfileCommand() {
        this(new ScanCacheService());
    }

    ProfileCommand(ScanCacheService cacheService) {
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
        final Map<String, Map<String, Map<String, TreeSet<String>>>> profile;
        try {
            profile = TechnologyProfile.aggregate(metadata);
        } catch (IllegalArgumentException | NullPointerException e) {
            err.println("ERROR: The latest scan cache contains incomplete profile data. Run a new scan.");
            return 1;
        }
        out.println("EXPLAIN-IT - DEVELOPER TECHNOLOGY PROFILE");
        out.printf("Scan: %s (scan=%s, discovery=%s)%n", metadata.getScanRootName(),
            metadata.getScanStatus(), metadata.getDiscoveryStatus());
        LatestScanMetadata.Summary summary = metadata.getSummary();
        out.printf("Projects: discovered=%d succeeded=%d partial=%d failed=%d skipped=%d containers=%d%n",
            summary.getDiscoveredCount(), summary.getSucceededCount(), summary.getPartialCount(),
            summary.getFailedCount(), summary.getSkippedCount(), summary.getContainerCount());
        out.println("Detections are heuristic evidence, not proof of usage or proficiency.");
        boolean incomplete = metadata.getSchemaVersion() == 1
            || metadata.getScanStatus() != io.explainit.scan.ProjectScanStatus.COMPLETE
            || metadata.getDiscoveryStatus() != io.explainit.discovery.DiscoveryStatus.COMPLETE;
        if (metadata.getSchemaVersion() == 1) {
            out.println("Legacy cache: profile evidence is unavailable or unverified. Run a new scan.");
        }
        for (LatestScanMetadata.Project project : metadata.getProjects()) {
            if (project.getStatus() == ProjectScanProjectStatus.PARTIAL
                || project.getStatus() == ProjectScanProjectStatus.FAILED
                || project.getStatus() == ProjectScanProjectStatus.SKIPPED
                || (project.getStatus() == ProjectScanProjectStatus.SUCCEEDED
                    && project.getTechnologyEvidence() == null)) {
                incomplete = true;
                out.printf("Incomplete or unavailable analysis: %s [%s] - %s%n",
                    project.getName(), project.getRelativePath(), project.getStatus());
            }
        }
        if (incomplete) {
            out.println("Profile is incomplete; missing evidence does not establish absence. Rescan if needed.");
        }
        if (profile.isEmpty()) {
            out.println("No technology evidence is available in this scan.");
        }
        for (var category : profile.entrySet()) {
            out.printf("%n%s%n", category.getKey().toUpperCase(java.util.Locale.ROOT));
            for (var technology : category.getValue().entrySet()) {
                out.printf("%s - %d project(s)%n", technology.getKey(), technology.getValue().size());
                for (var project : technology.getValue().entrySet()) {
                    out.printf("  - %s: %s%n", project.getKey(), String.join(", ", project.getValue()));
                }
            }
        }
        return 0;
    }
}
