package io.explainit.discovery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ProjectCandidate {

    private final String id;
    private final String name;
    private final String relativePath;
    private final String canonicalIdentity;
    private final ProjectEcosystem ecosystem;
    private final List<ProjectMarker> markers;
    private final List<String> declaredMemberPatterns;
    private final boolean ambiguous;
    private final boolean analyzable;
    private final DiscoveryStatus status;

    public ProjectCandidate(
        String id,
        String name,
        String relativePath,
        String canonicalIdentity,
        ProjectEcosystem ecosystem,
        List<ProjectMarker> markers,
        List<String> declaredMemberPatterns,
        boolean ambiguous,
        boolean analyzable,
        DiscoveryStatus status
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.canonicalIdentity = Objects.requireNonNull(canonicalIdentity, "canonicalIdentity");
        this.ecosystem = Objects.requireNonNull(ecosystem, "ecosystem");
        this.markers = immutableCopy(markers);
        this.declaredMemberPatterns = immutableCopy(declaredMemberPatterns);
        this.ambiguous = ambiguous;
        this.analyzable = analyzable;
        this.status = Objects.requireNonNull(status, "status");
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

    public List<ProjectMarker> getMarkers() {
        return markers;
    }

    public List<String> getDeclaredMemberPatterns() {
        return declaredMemberPatterns;
    }

    public boolean isAmbiguous() {
        return ambiguous;
    }

    public boolean isAnalyzable() {
        return analyzable;
    }

    public DiscoveryStatus getStatus() {
        return status;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
