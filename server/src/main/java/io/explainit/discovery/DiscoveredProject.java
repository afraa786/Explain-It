package io.explainit.discovery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class DiscoveredProject {

    private final String id;
    private final String name;
    private final String relativePath;
    private final String canonicalIdentity;
    private final ProjectEcosystem ecosystem;
    private final ProjectRole role;
    private final List<ProjectMarker> markers;
    private final String parentProjectId;
    private final List<String> childProjectIds;
    private final boolean analyzable;
    private final boolean container;
    private final DiscoveryStatus status;
    private final List<String> ownedFileScopeBoundaries;

    public DiscoveredProject(
        String id,
        String name,
        String relativePath,
        String canonicalIdentity,
        ProjectEcosystem ecosystem,
        ProjectRole role,
        List<ProjectMarker> markers,
        String parentProjectId,
        List<String> childProjectIds,
        boolean analyzable,
        boolean container,
        DiscoveryStatus status,
        List<String> ownedFileScopeBoundaries
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.canonicalIdentity = Objects.requireNonNull(canonicalIdentity, "canonicalIdentity");
        this.ecosystem = Objects.requireNonNull(ecosystem, "ecosystem");
        this.role = Objects.requireNonNull(role, "role");
        this.markers = immutableCopy(markers);
        this.parentProjectId = parentProjectId;
        this.childProjectIds = immutableCopy(childProjectIds);
        this.analyzable = analyzable;
        this.container = container;
        this.status = Objects.requireNonNull(status, "status");
        this.ownedFileScopeBoundaries = immutableCopy(ownedFileScopeBoundaries);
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

    public String getCanonicalIdentity() {
        return canonicalIdentity;
    }

    public ProjectEcosystem getEcosystem() {
        return ecosystem;
    }

    public ProjectRole getRole() {
        return role;
    }

    public List<ProjectMarker> getMarkers() {
        return markers;
    }

    public String getParentProjectId() {
        return parentProjectId;
    }

    public List<String> getChildProjectIds() {
        return childProjectIds;
    }

    public boolean isAnalyzable() {
        return analyzable;
    }

    public boolean isContainer() {
        return container;
    }

    public DiscoveryStatus getStatus() {
        return status;
    }

    /**
     * Child project paths relative to this project root; these subtrees are excluded
     * when creating an analysis context for this project's owned files.
     */
    public List<String> getOwnedFileScopeBoundaries() {
        return ownedFileScopeBoundaries;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
