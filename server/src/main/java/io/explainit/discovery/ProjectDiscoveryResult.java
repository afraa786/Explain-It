package io.explainit.discovery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ProjectDiscoveryResult {

    private final DiscoveryStatus status;
    private final String scanRootName;
    private final String scanRootIdentity;
    private final long directoriesVisited;
    private final long filesVisited;
    private final List<ProjectCandidate> candidates;
    private final List<DiscoveredProject> projects;
    private final List<ProjectDiscoveryIssue> issues;

    public ProjectDiscoveryResult(
        DiscoveryStatus status,
        String scanRootName,
        String scanRootIdentity,
        long directoriesVisited,
        long filesVisited,
        List<ProjectCandidate> candidates,
        List<DiscoveredProject> projects,
        List<ProjectDiscoveryIssue> issues
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.scanRootName = scanRootName;
        this.scanRootIdentity = scanRootIdentity;
        this.directoriesVisited = directoriesVisited;
        this.filesVisited = filesVisited;
        this.candidates = immutableCopy(candidates);
        this.projects = immutableCopy(projects);
        this.issues = immutableCopy(issues);
    }

    public DiscoveryStatus getStatus() {
        return status;
    }

    public String getScanRootName() {
        return scanRootName;
    }

    /**
     * Opaque digest of the canonical scan-root identity; the local absolute path is
     * intentionally not included in discovery results.
     */
    public String getScanRootIdentity() {
        return scanRootIdentity;
    }

    public long getDirectoriesVisited() {
        return directoriesVisited;
    }

    public long getFilesVisited() {
        return filesVisited;
    }

    public List<ProjectCandidate> getCandidates() {
        return candidates;
    }

    public List<DiscoveredProject> getProjects() {
        return projects;
    }

    public List<ProjectDiscoveryIssue> getIssues() {
        return issues;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
