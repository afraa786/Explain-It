package io.explainit.service;

import io.explainit.analyzer.ProjectAnalysisFailure;
import io.explainit.analyzer.ProjectAnalysisOutcome;
import io.explainit.analyzer.ProjectAnalysisOrchestrator;
import io.explainit.analyzer.ProjectAnalysisStatus;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.ProjectDiscoveryIssue;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.dto.ProjectMetadata;
import io.explainit.scan.ProjectScanIssue;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.scan.ProjectScanRequest;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.util.FileTraversalIssue;
import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.ProjectAnalysisContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Discovers and analyzes every eligible project in a selected directory.
 */
public final class ProjectScanService {

    private final ProjectDiscoveryService discoveryService;
    private final ProjectAnalysisOrchestrator orchestrator;
    private final FileTraversalPolicy traversalPolicy;
    private final Clock clock;

    public ProjectScanService() {
        this(new ProjectDiscoveryService(), new ProjectAnalysisOrchestrator());
    }

    public ProjectScanService(
        ProjectDiscoveryService discoveryService,
        ProjectAnalysisOrchestrator orchestrator
    ) {
        this(discoveryService, orchestrator, Clock.systemUTC());
    }

    public ProjectScanService(
        ProjectDiscoveryService discoveryService,
        ProjectAnalysisOrchestrator orchestrator,
        Clock clock
    ) {
        if (discoveryService == null || orchestrator == null || clock == null) {
            throw new IllegalArgumentException(
                "Discovery service, orchestrator, and clock are required."
            );
        }
        this.discoveryService = discoveryService;
        this.orchestrator = orchestrator;
        this.traversalPolicy = discoveryService.getTraversalPolicy();
        this.clock = clock;
    }

    public ProjectScanResult scan(Path scanRoot) {
        return scan(new ProjectScanRequest(scanRoot));
    }

    public ProjectScanResult scan(ProjectScanRequest request) {
        Instant startedAt = clock.instant();
        Path selectedRoot = request == null ? null : request.getScanRoot();
        ProjectDiscoveryResult discovery = discoveryService.discover(selectedRoot);

        if (discovery.getStatus() == DiscoveryStatus.FAILED) {
            List<ProjectScanIssue> issues = new ArrayList<>();
            for (ProjectDiscoveryIssue issue : discovery.getIssues()) {
                issues.add(mapDiscoveryIssue(issue));
            }
            if (issues.isEmpty()) {
                issues.add(new ProjectScanIssue(
                    ProjectScanIssue.Code.DISCOVERY_FAILED,
                    ProjectScanIssue.Severity.ERROR,
                    ".",
                    "Project discovery failed.",
                    false,
                    null
                ));
            }
            return result(
                ProjectScanStatus.FAILED,
                discovery,
                startedAt,
                new ProjectScanSummary(0, 0, 0, 0, 0, 0, 0),
                List.of(),
                issues
            );
        }

        final Path canonicalRoot;
        try {
            canonicalRoot = canonicalRoot(selectedRoot);
        } catch (IOException | SecurityException e) {
            return result(
                ProjectScanStatus.FAILED,
                discovery,
                startedAt,
                new ProjectScanSummary(0, 0, 0, 0, 0, 0, 0),
                List.of(),
                List.of(new ProjectScanIssue(
                    ProjectScanIssue.Code.PROJECT_ROOT_INVALID,
                    ProjectScanIssue.Severity.ERROR,
                    ".",
                    "The selected scan root is not an accessible directory.",
                    false,
                    null
                ))
            );
        }

        Map<String, List<ProjectScanIssue>> projectIssues = new HashMap<>();
        List<ProjectScanIssue> scanIssues = new ArrayList<>();
        Set<String> projectIds = projectIds(discovery);
        for (ProjectDiscoveryIssue issue : discovery.getIssues()) {
            ProjectScanIssue mapped = mapDiscoveryIssue(issue);
            if (issue.getRelatedProjectId() != null
                && projectIds.contains(issue.getRelatedProjectId())) {
                projectIssues.computeIfAbsent(issue.getRelatedProjectId(), ignored ->
                    new ArrayList<>()).add(mapped);
            } else {
                scanIssues.add(mapped);
            }
        }

        List<ProjectScanProjectResult> projects = new ArrayList<>();
        Set<String> analyzedIds = new HashSet<>();
        for (DiscoveredProject project : discovery.getProjects()) {
            List<ProjectScanIssue> issues = projectIssues.getOrDefault(
                project.getId(), Collections.emptyList()
            );
            if (!analyzedIds.add(project.getId())) {
                issues = appendIssue(issues, new ProjectScanIssue(
                    ProjectScanIssue.Code.DUPLICATE_PROJECT_ID,
                    ProjectScanIssue.Severity.WARNING,
                    project.getRelativePath(),
                    "A duplicate project ID was skipped.",
                    true,
                    project.getId()
                ));
                projects.add(projectResult(
                    project,
                    ProjectScanProjectStatus.SKIPPED,
                    null,
                    issues
                ));
                continue;
            }

            if (!project.isAnalyzable()) {
                ProjectScanProjectStatus status = project.isContainer()
                    ? ProjectScanProjectStatus.CONTAINER
                    : ProjectScanProjectStatus.SKIPPED;
                if (status == ProjectScanProjectStatus.SKIPPED) {
                    issues = appendIssue(issues, new ProjectScanIssue(
                        ProjectScanIssue.Code.PROJECT_SKIPPED,
                        ProjectScanIssue.Severity.WARNING,
                        project.getRelativePath(),
                        "Project was not analyzable and was skipped.",
                        true,
                        project.getId()
                    ));
                }
                projects.add(projectResult(project, status, null, issues));
                continue;
            }

            projects.add(analyzeProject(project, canonicalRoot, issues));
        }

        int analyzableCount = 0;
        for (DiscoveredProject project : discovery.getProjects()) {
            if (project.isAnalyzable()) {
                analyzableCount++;
            }
        }
        if (analyzableCount == 0) {
            scanIssues.add(new ProjectScanIssue(
                ProjectScanIssue.Code.NO_ANALYZABLE_PROJECTS,
                ProjectScanIssue.Severity.INFO,
                ".",
                "No independently analyzable projects were discovered.",
                true,
                null
            ));
        }

        ProjectScanSummary summary = summary(discovery, projects, analyzableCount);
        ProjectScanStatus status = scanStatus(discovery.getStatus(), projects);
        return result(status, discovery, startedAt, summary, projects, scanIssues);
    }

    private ProjectScanProjectResult analyzeProject(
        DiscoveredProject project,
        Path canonicalRoot,
        List<ProjectScanIssue> discoveryIssues
    ) {
        List<ProjectScanIssue> issues = new ArrayList<>(discoveryIssues);
        final Path projectRoot;
        try {
            projectRoot = projectRoot(canonicalRoot, project.getRelativePath());
        } catch (IOException | SecurityException | InvalidPathException e) {
            issues.add(new ProjectScanIssue(
                ProjectScanIssue.Code.PROJECT_ROOT_INVALID,
                ProjectScanIssue.Severity.ERROR,
                project.getRelativePath(),
                "The discovered project root is not accessible.",
                true,
                project.getId()
            ));
            return projectResult(
                project,
                ProjectScanProjectStatus.FAILED,
                null,
                issues
            );
        }

        List<Path> excludedSubtrees = new ArrayList<>();
        for (String boundary : project.getOwnedFileScopeBoundaries()) {
            try {
                Path boundaryPath = Path.of(boundary);
                Path normalizedBoundary = projectRoot.resolve(boundaryPath).normalize();
                if (boundaryPath.isAbsolute() || !normalizedBoundary.startsWith(projectRoot)) {
                    throw new InvalidPathException(boundary, "Ownership boundary is outside project root.");
                }
                excludedSubtrees.add(boundaryPath);
            } catch (InvalidPathException e) {
                issues.add(new ProjectScanIssue(
                    ProjectScanIssue.Code.OWNERSHIP_BOUNDARY_INVALID,
                    ProjectScanIssue.Severity.ERROR,
                    project.getRelativePath(),
                    "A child project ownership boundary was unsafe.",
                    true,
                    project.getId()
                ));
                return projectResult(
                    project,
                    ProjectScanProjectStatus.FAILED,
                    null,
                    issues
                );
            }
        }

        final ProjectAnalysisContext context;
        try {
            context = ProjectAnalysisContext.scan(
                projectRoot,
                traversalPolicy,
                excludedSubtrees
            );
        } catch (IOException | SecurityException e) {
            issues.add(new ProjectScanIssue(
                ProjectScanIssue.Code.ANALYSIS_CONTEXT_FAILED,
                ProjectScanIssue.Severity.ERROR,
                project.getRelativePath(),
                "The project filesystem scope could not be scanned.",
                true,
                project.getId()
            ));
            return projectResult(
                project,
                ProjectScanProjectStatus.FAILED,
                null,
                issues
            );
        }

        boolean traversalPartial = context.getScanResult().isPartial();
        if (traversalPartial) {
            issues.add(new ProjectScanIssue(
                ProjectScanIssue.Code.ANALYSIS_CONTEXT_PARTIAL,
                ProjectScanIssue.Severity.ERROR,
                project.getRelativePath(),
                "Project analysis was incomplete because traversal limits or filesystem issues occurred.",
                true,
                project.getId()
            ));
            for (FileTraversalIssue traversalIssue : context.getScanResult().getIssues()) {
                issues.add(mapTraversalIssue(traversalIssue, project.getId()));
            }
        }

        try {
            ProjectAnalysisOutcome outcome =
                orchestrator.analyzeProjectAllowingPartial(context);
            for (ProjectAnalysisFailure failure : outcome.getFailures()) {
                issues.add(new ProjectScanIssue(
                    ProjectScanIssue.Code.ANALYZER_FAILED,
                    ProjectScanIssue.Severity.ERROR,
                    project.getRelativePath(),
                    failure.getMessage(),
                    true,
                    project.getId()
                ));
            }
            if (outcome.getStatus() == ProjectAnalysisStatus.FAILED
                || !outcome.isUsable()) {
                return projectResult(
                    project,
                    ProjectScanProjectStatus.FAILED,
                    null,
                    issues
                );
            }
            ProjectScanProjectStatus status =
                outcome.getStatus() == ProjectAnalysisStatus.PARTIAL
                    || project.getStatus() == DiscoveryStatus.PARTIAL
                        ? ProjectScanProjectStatus.PARTIAL
                        : ProjectScanProjectStatus.SUCCEEDED;
            return projectResult(project, status, outcome.getMetadata(), issues);
        } catch (Exception e) {
            issues.add(new ProjectScanIssue(
                ProjectScanIssue.Code.ANALYSIS_FAILED,
                ProjectScanIssue.Severity.ERROR,
                project.getRelativePath(),
                "Project analysis failed.",
                true,
                project.getId()
            ));
            return projectResult(
                project,
                ProjectScanProjectStatus.FAILED,
                null,
                issues
            );
        }
    }

    private Path canonicalRoot(Path selectedRoot) throws IOException {
        if (selectedRoot == null) {
            throw new IOException("Selected root is required.");
        }
        Path root = selectedRoot.toAbsolutePath().normalize().toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Selected root is not a directory.");
        }
        return root;
    }

    private Path projectRoot(Path canonicalRoot, String relativePath)
        throws IOException, InvalidPathException {
        Path relative = Path.of(relativePath);
        if (relative.isAbsolute()) {
            throw new IOException("Discovered project path is not relative.");
        }
        Path root = canonicalRoot.resolve(relative).normalize();
        if (!root.startsWith(canonicalRoot)) {
            throw new IOException("Discovered project path is outside the scan root.");
        }
        Path realRoot = root.toRealPath();
        if (!realRoot.startsWith(canonicalRoot) || !Files.isDirectory(realRoot)) {
            throw new IOException("Discovered project root is not accessible.");
        }
        return realRoot;
    }

    private ProjectScanResult result(
        ProjectScanStatus status,
        ProjectDiscoveryResult discovery,
        Instant startedAt,
        ProjectScanSummary summary,
        List<ProjectScanProjectResult> projects,
        List<ProjectScanIssue> issues
    ) {
        Instant endedAt = clock.instant();
        return new ProjectScanResult(
            status,
            discovery.getStatus(),
            discovery.getScanRootName(),
            discovery.getScanRootIdentity(),
            startedAt,
            endedAt,
            Duration.between(startedAt, endedAt).toMillis(),
            summary,
            projects,
            issues
        );
    }

    private ProjectScanProjectResult projectResult(
        DiscoveredProject project,
        ProjectScanProjectStatus status,
        ProjectMetadata metadata,
        List<ProjectScanIssue> issues
    ) {
        return new ProjectScanProjectResult(
            project.getId(),
            project.getName(),
            project.getRelativePath(),
            project.getEcosystem(),
            project.getRole(),
            project.getParentProjectId(),
            project.getChildProjectIds(),
            project.getStatus(),
            status,
            metadata,
            issues
        );
    }

    private ProjectScanSummary summary(
        ProjectDiscoveryResult discovery,
        List<ProjectScanProjectResult> projects,
        int analyzableCount
    ) {
        int succeeded = 0;
        int partial = 0;
        int failed = 0;
        int skipped = 0;
        for (ProjectScanProjectResult project : projects) {
            switch (project.getStatus()) {
                case SUCCEEDED:
                    succeeded++;
                    break;
                case PARTIAL:
                    partial++;
                    break;
                case FAILED:
                    failed++;
                    break;
                case SKIPPED:
                    skipped++;
                    break;
                case CONTAINER:
                    break;
            }
        }
        int containerClassificationCount = 0;
        for (DiscoveredProject project : discovery.getProjects()) {
            if (project.isContainer()) {
                containerClassificationCount++;
            }
        }
        return new ProjectScanSummary(
            discovery.getProjects().size(),
            analyzableCount,
            succeeded,
            partial,
            failed,
            skipped,
            containerClassificationCount
        );
    }

    private ProjectScanStatus scanStatus(
        DiscoveryStatus discoveryStatus,
        List<ProjectScanProjectResult> projects
    ) {
        if (discoveryStatus == DiscoveryStatus.PARTIAL) {
            return ProjectScanStatus.PARTIAL;
        }
        for (ProjectScanProjectResult project : projects) {
            if (project.getStatus() == ProjectScanProjectStatus.FAILED
                || project.getStatus() == ProjectScanProjectStatus.PARTIAL
                || project.getStatus() == ProjectScanProjectStatus.SKIPPED) {
                return ProjectScanStatus.PARTIAL;
            }
        }
        return ProjectScanStatus.COMPLETE;
    }

    private Set<String> projectIds(ProjectDiscoveryResult discovery) {
        Set<String> result = new HashSet<>();
        for (DiscoveredProject project : discovery.getProjects()) {
            result.add(project.getId());
        }
        return result;
    }

    private ProjectScanIssue mapDiscoveryIssue(ProjectDiscoveryIssue issue) {
        return new ProjectScanIssue(
            mapDiscoveryCode(issue.getCode()),
            mapDiscoverySeverity(issue.getSeverity()),
            issue.getRelativePath(),
            issue.getMessage(),
            issue.canContinue(),
            issue.getRelatedProjectId()
        );
    }

    private ProjectScanIssue mapTraversalIssue(
        FileTraversalIssue issue,
        String projectId
    ) {
        ProjectScanIssue.Severity severity =
            issue.getCode() == FileTraversalIssue.Code.SENSITIVE_FILE_SKIPPED
                ? ProjectScanIssue.Severity.INFO
                : ProjectScanIssue.Severity.WARNING;
        return new ProjectScanIssue(
            mapTraversalCode(issue.getCode()),
            severity,
            issue.getRelativePath(),
            issue.getMessage(),
            true,
            projectId
        );
    }

    private ProjectScanIssue.Code mapDiscoveryCode(ProjectDiscoveryIssue.Code code) {
        switch (code) {
            case INVALID_SCAN_ROOT:
                return ProjectScanIssue.Code.DISCOVERY_INVALID_SCAN_ROOT;
            case UNREADABLE_DIRECTORY:
                return ProjectScanIssue.Code.DISCOVERY_UNREADABLE_DIRECTORY;
            case UNREADABLE_FILE:
                return ProjectScanIssue.Code.DISCOVERY_UNREADABLE_FILE;
            case UNREADABLE_MANIFEST:
                return ProjectScanIssue.Code.DISCOVERY_UNREADABLE_MANIFEST;
            case MALFORMED_MANIFEST:
                return ProjectScanIssue.Code.DISCOVERY_MALFORMED_MANIFEST;
            case SYMBOLIC_LINK_SKIPPED:
                return ProjectScanIssue.Code.DISCOVERY_SYMBOLIC_LINK_SKIPPED;
            case PATH_OUTSIDE_ROOT:
                return ProjectScanIssue.Code.DISCOVERY_PATH_OUTSIDE_ROOT;
            case SENSITIVE_FILE_SKIPPED:
                return ProjectScanIssue.Code.DISCOVERY_SENSITIVE_FILE_SKIPPED;
            case MAX_DEPTH_REACHED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_DEPTH_REACHED;
            case MAX_DIRECTORIES_REACHED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_DIRECTORIES_REACHED;
            case MAX_FILES_REACHED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_FILES_REACHED;
            case MAX_TEXT_FILE_SIZE_EXCEEDED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_TEXT_FILE_SIZE_EXCEEDED;
            case MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED;
            case MAX_DURATION_REACHED:
                return ProjectScanIssue.Code.DISCOVERY_MAX_DURATION_REACHED;
            case INVALID_ENTRY:
                return ProjectScanIssue.Code.DISCOVERY_INVALID_ENTRY;
            case DUPLICATE_CANDIDATE:
                return ProjectScanIssue.Code.DISCOVERY_DUPLICATE_CANDIDATE;
            case AMBIGUOUS_PROJECT_MARKERS:
                return ProjectScanIssue.Code.DISCOVERY_AMBIGUOUS_PROJECT_MARKERS;
            case AMBIGUOUS_PARENT:
                return ProjectScanIssue.Code.DISCOVERY_AMBIGUOUS_PARENT;
            case WORKSPACE_MEMBER_MISSING:
                return ProjectScanIssue.Code.DISCOVERY_WORKSPACE_MEMBER_MISSING;
            case WORKSPACE_MEMBER_NOT_PROJECT:
                return ProjectScanIssue.Code.DISCOVERY_WORKSPACE_MEMBER_NOT_PROJECT;
            case UNSUPPORTED_WORKSPACE_PATTERN:
                return ProjectScanIssue.Code.DISCOVERY_UNSUPPORTED_WORKSPACE_PATTERN;
            case OVERLAPPING_CANDIDATE_SCOPE:
                return ProjectScanIssue.Code.DISCOVERY_OVERLAPPING_CANDIDATE_SCOPE;
            case CANONICALIZATION_FAILED:
                return ProjectScanIssue.Code.DISCOVERY_CANONICALIZATION_FAILED;
            case PATH_IDENTITY_FAILED:
                return ProjectScanIssue.Code.DISCOVERY_PATH_IDENTITY_FAILED;
            default:
                return ProjectScanIssue.Code.DISCOVERY_FAILED;
        }
    }

    private ProjectScanIssue.Code mapTraversalCode(FileTraversalIssue.Code code) {
        switch (code) {
            case UNREADABLE_DIRECTORY:
                return ProjectScanIssue.Code.TRAVERSAL_UNREADABLE_DIRECTORY;
            case UNREADABLE_FILE:
                return ProjectScanIssue.Code.TRAVERSAL_UNREADABLE_FILE;
            case INVALID_ENTRY:
                return ProjectScanIssue.Code.TRAVERSAL_INVALID_ENTRY;
            case SYMBOLIC_LINK_SKIPPED:
                return ProjectScanIssue.Code.TRAVERSAL_SYMBOLIC_LINK_SKIPPED;
            case OUTSIDE_ROOT:
                return ProjectScanIssue.Code.TRAVERSAL_OUTSIDE_ROOT;
            case SENSITIVE_FILE_SKIPPED:
                return ProjectScanIssue.Code.TRAVERSAL_SENSITIVE_FILE_SKIPPED;
            case MAX_DEPTH_REACHED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_DEPTH_REACHED;
            case MAX_DIRECTORIES_REACHED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_DIRECTORIES_REACHED;
            case MAX_FILES_REACHED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_FILES_REACHED;
            case MAX_TEXT_FILE_SIZE_EXCEEDED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_TEXT_FILE_SIZE_EXCEEDED;
            case MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED;
            case MAX_DURATION_REACHED:
                return ProjectScanIssue.Code.TRAVERSAL_MAX_DURATION_REACHED;
            default:
                return ProjectScanIssue.Code.ANALYSIS_CONTEXT_FAILED;
        }
    }

    private ProjectScanIssue.Severity mapDiscoverySeverity(
        ProjectDiscoveryIssue.Severity severity
    ) {
        switch (severity) {
            case INFO:
                return ProjectScanIssue.Severity.INFO;
            case WARNING:
                return ProjectScanIssue.Severity.WARNING;
            case ERROR:
                return ProjectScanIssue.Severity.ERROR;
            default:
                return ProjectScanIssue.Severity.WARNING;
        }
    }

    private List<ProjectScanIssue> appendIssue(
        List<ProjectScanIssue> issues,
        ProjectScanIssue issue
    ) {
        List<ProjectScanIssue> result = new ArrayList<>(issues);
        result.add(issue);
        return result;
    }
}
