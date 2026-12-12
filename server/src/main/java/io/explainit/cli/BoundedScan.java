package io.explainit.cli;

import io.explainit.analyzer.ProjectAnalysisOrchestrator;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.discovery.ProjectRootFinder;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.service.ProjectScanService;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalPolicy;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** Scans each project root separately so that one slow or broken project cannot stop the rest. */
final class BoundedScan {
    static final int MAX_FILES_PER_PROJECT = 20_000;
    /** Only tests change this. */
    static int fileCap = MAX_FILES_PER_PROJECT;

    record Outcome(ProjectScanResult result, ProjectInventory.Inventory inventory, List<String> skipped) { }

    private record One(ProjectScanResult scan, ProjectInventory.Project inventory, boolean capped) { }

    private BoundedScan() { }

    static FileTraversalPolicy policy(Duration timeout) {
        Set<String> names = new HashSet<>(ProjectRootFinder.SKIPPED_NAMES);
        names.addAll(Set.of(".git", ".svn", ".hg", ".idea", ".vscode", ".venv", ".gradle", ".m2", ".next",
            ".nuxt", ".cache", ".pytest_cache", ".mypy_cache", ".tox", ".terraform", ".github"));
        return FileTraversalPolicy.builder().excludedDirectoryNames(names).maxFiles(fileCap)
            .maxTextFileBytes(FileTraversalPolicy.MEBIBYTE).maxDuration(timeout).build();
    }

    /** A scan service that applies the per-project caps. */
    static ProjectScanService service(Duration timeout) {
        return new ProjectScanService(new ProjectDiscoveryService(policy(timeout)),
            new ProjectAnalysisOrchestrator());
    }

    static Function<Path, ProjectScanResult> analyzer(Duration timeout) {
        return root -> service(timeout).scan(root);
    }

    static Outcome run(Path folder, int maxDepth, int maxProjects, Duration timeout,
                       Function<Path, ProjectScanResult> whole, Function<Path, ProjectScanResult> analyzer,
                       PrintWriter progress) {
        Instant started = Instant.now();
        progress.println("Discovering projects...");
        progress.flush();
        ProjectRootFinder.Found found = ProjectRootFinder.find(folder, maxDepth, maxProjects);
        List<ProjectInventory.Project> inventory = new ArrayList<>();
        List<ProjectScanProjectResult> results = new ArrayList<>();
        List<io.explainit.scan.ProjectScanIssue> issues = new ArrayList<>();
        List<String> skipped = new ArrayList<>(found.notes());
        boolean partial = !found.notes().isEmpty();
        ProjectScanResult only = null;
        int containers = 0;
        int number = 0;
        // A folder that is itself one project (or has none) is scanned exactly as selected.
        boolean single = found.roots().isEmpty() || found.roots().equals(List.of(folder));
        List<Path> targets = single ? List.of(folder) : found.roots();
        for (Path root : targets) {
            String relative = folder.relativize(root).toString().replace('\\', '/');
            if (relative.isEmpty()) relative = ".";
            String label = String.valueOf(root.getFileName());
            progress.print("[" + (++number) + "/" + targets.size() + "] " + label + " ... ");
            progress.flush();
            long begin = System.nanoTime();
            String path = relative;
            FutureTask<One> task = new FutureTask<>(() -> {
                ProjectScanResult scan = (single ? whole : analyzer).apply(root);
                ProjectInventory.Project project = ProjectInventory.of(root, path, scan, policy(timeout));
                boolean capped = project.problems().contains(ProjectInventory.FILE_CAP);
                return new One(scan, project, capped);
            });
            Thread worker = new Thread(task, "scan-" + label);
            worker.setDaemon(true);
            worker.start();
            String reason = null;
            try {
                One one = task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (one.capped()) skipped.add(path + ": only the first " + fileCap + " files were examined");
                if (!single || !one.scan().getProjects().isEmpty() || !one.inventory().languages().isEmpty()) {
                    inventory.add(one.inventory());
                }
                if (single) only = one.scan();
                containers += one.scan().getSummary().getContainerCount();
                for (ProjectScanProjectResult project : one.scan().getProjects()) {
                    results.add(prefixed(project, path));
                }
                issues.addAll(one.scan().getIssues());
                partial |= one.scan().getStatus() != ProjectScanStatus.COMPLETE;
            } catch (TimeoutException e) {
                task.cancel(true);
                reason = "timed out after " + timeout.toSeconds() + "s";
            } catch (ExecutionException e) {
                reason = e.getCause().getClass().getSimpleName();
            } catch (InterruptedException e) {
                task.cancel(true);
                Thread.currentThread().interrupt();
                break;
            }
            if (reason != null) {
                skipped.add(path + ": " + reason);
                partial = true;
            }
            progress.println(reason == null
                ? String.format(Locale.ROOT, "%.1fs", (System.nanoTime() - begin) / 1e9) : "skipped: " + reason);
            progress.flush();
        }
        long millis = Duration.between(started, Instant.now()).toMillis();
        progress.printf(Locale.ROOT, "Done: %d of %d project(s), %d skipped note(s), %.1fs%n",
            inventory.size(), targets.size(), skipped.size(), millis / 1000.0);
        progress.flush();
        ProjectScanResult result = only != null ? only : new ProjectScanResult(
            partial ? ProjectScanStatus.PARTIAL : ProjectScanStatus.COMPLETE,
            partial ? DiscoveryStatus.PARTIAL : DiscoveryStatus.COMPLETE,
            String.valueOf(folder.getFileName()), folder.toString(), started, Instant.now(), millis,
            summary(results, containers), results, issues);
        return new Outcome(result, ProjectInventory.total(folder, inventory), skipped);
    }

    private static ProjectScanSummary summary(List<ProjectScanProjectResult> projects, int containers) {
        int[] count = new int[ProjectScanProjectStatus.values().length];
        projects.forEach(project -> count[project.getStatus().ordinal()]++);
        return new ProjectScanSummary(projects.size(),
            projects.size() - count[ProjectScanProjectStatus.CONTAINER.ordinal()]
                - count[ProjectScanProjectStatus.SKIPPED.ordinal()],
            count[ProjectScanProjectStatus.SUCCEEDED.ordinal()], count[ProjectScanProjectStatus.PARTIAL.ordinal()],
            count[ProjectScanProjectStatus.FAILED.ordinal()], count[ProjectScanProjectStatus.SKIPPED.ordinal()],
            containers);
    }

    private static ProjectScanProjectResult prefixed(ProjectScanProjectResult p, String root) {
        if (root.equals(".")) return p;
        String relative = p.getRelativePath().equals(".") ? root : root + "/" + p.getRelativePath();
        return new ProjectScanProjectResult(root + "/" + p.getId(), p.getName(), relative, p.getEcosystem(),
            p.getRole(), p.getParentProjectId() == null ? null : root + "/" + p.getParentProjectId(),
            p.getChildProjectIds().stream().map(id -> root + "/" + id).toList(), p.getDiscoveryStatus(),
            p.getStatus(), p.getMetadata(), p.getIssues());
    }
}
