package io.explainit.scan;

import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectEcosystem;
import io.explainit.discovery.ProjectRole;
import io.explainit.dto.ProjectMetadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ProjectScanProjectResult {

    private final String id;
    private final String name;
    private final String relativePath;
    private final ProjectEcosystem ecosystem;
    private final ProjectRole role;
    private final String parentProjectId;
    private final List<String> childProjectIds;
    private final DiscoveryStatus discoveryStatus;
    private final ProjectScanProjectStatus status;
    private final ProjectMetadata metadata;
    private final List<ProjectScanIssue> issues;

    public ProjectScanProjectResult(
        String id,
        String name,
        String relativePath,
        ProjectEcosystem ecosystem,
        ProjectRole role,
        String parentProjectId,
        List<String> childProjectIds,
        DiscoveryStatus discoveryStatus,
        ProjectScanProjectStatus status,
        ProjectMetadata metadata,
        List<ProjectScanIssue> issues
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.ecosystem = Objects.requireNonNull(ecosystem, "ecosystem");
        this.role = Objects.requireNonNull(role, "role");
        this.parentProjectId = parentProjectId;
        this.childProjectIds = immutableCopy(childProjectIds);
        this.discoveryStatus = Objects.requireNonNull(discoveryStatus, "discoveryStatus");
        this.status = Objects.requireNonNull(status, "status");
        this.metadata = metadata;
        this.issues = immutableCopy(issues);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public ProjectEcosystem getEcosystem() {
        return ecosystem;
    }

    public ProjectRole getRole() {
        return role;
    }

    public String getParentProjectId() {
        return parentProjectId;
    }

    public List<String> getChildProjectIds() {
        return childProjectIds;
    }

    public DiscoveryStatus getDiscoveryStatus() {
        return discoveryStatus;
    }

    public ProjectScanProjectStatus getStatus() {
        return status;
    }

    public ProjectMetadata getMetadata() {
        return metadata;
    }

    public List<ProjectScanIssue> getIssues() {
        return issues;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
