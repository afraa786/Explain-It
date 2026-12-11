package io.explainit.cli;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.scan.ProjectScanStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class LatestScanMetadata {

    static final int SCHEMA_VERSION = 1;

    private final int schemaVersion;
    private final ProjectScanStatus scanStatus;
    private final DiscoveryStatus discoveryStatus;
    private final String scanRootName;
    private final String scanRootIdentity;
    private final Summary summary;
    private final List<Project> projects;

    @JsonCreator
    LatestScanMetadata(
        @JsonProperty("schemaVersion") int schemaVersion,
        @JsonProperty("scanStatus") ProjectScanStatus scanStatus,
        @JsonProperty("discoveryStatus") DiscoveryStatus discoveryStatus,
        @JsonProperty("scanRootName") String scanRootName,
        @JsonProperty("scanRootIdentity") String scanRootIdentity,
        @JsonProperty("summary") Summary summary,
        @JsonProperty("projects") List<Project> projects
    ) {
        this.schemaVersion = schemaVersion;
        this.scanStatus = Objects.requireNonNull(scanStatus, "scanStatus");
        this.discoveryStatus = Objects.requireNonNull(discoveryStatus, "discoveryStatus");
        this.scanRootName = Objects.requireNonNull(scanRootName, "scanRootName");
        this.scanRootIdentity = scanRootIdentity;
        this.summary = Objects.requireNonNull(summary, "summary");
        this.projects = immutableCopy(projects);
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public ProjectScanStatus getScanStatus() {
        return scanStatus;
    }

    public DiscoveryStatus getDiscoveryStatus() {
        return discoveryStatus;
    }

    public String getScanRootName() {
        return scanRootName;
    }

    public String getScanRootIdentity() {
        return scanRootIdentity;
    }

    public Summary getSummary() {
        return summary;
    }

    public List<Project> getProjects() {
        return projects;
    }

    static final class Summary {
        private final int discoveredCount;
        private final int analyzableCount;
        private final int succeededCount;
        private final int partialCount;
        private final int failedCount;
        private final int skippedCount;
        private final int containerCount;

        @JsonCreator
        Summary(
            @JsonProperty("discoveredCount") int discoveredCount,
            @JsonProperty("analyzableCount") int analyzableCount,
            @JsonProperty("succeededCount") int succeededCount,
            @JsonProperty("partialCount") int partialCount,
            @JsonProperty("failedCount") int failedCount,
            @JsonProperty("skippedCount") int skippedCount,
            @JsonProperty("containerCount") int containerCount
        ) {
            this.discoveredCount = discoveredCount;
            this.analyzableCount = analyzableCount;
            this.succeededCount = succeededCount;
            this.partialCount = partialCount;
            this.failedCount = failedCount;
            this.skippedCount = skippedCount;
            this.containerCount = containerCount;
        }

        public int getDiscoveredCount() {
            return discoveredCount;
        }

        public int getAnalyzableCount() {
            return analyzableCount;
        }

        public int getSucceededCount() {
            return succeededCount;
        }

        public int getPartialCount() {
            return partialCount;
        }

        public int getFailedCount() {
            return failedCount;
        }

        public int getSkippedCount() {
            return skippedCount;
        }

        public int getContainerCount() {
            return containerCount;
        }
    }

    static final class Project {
        private final String name;
        private final String relativePath;
        private final ProjectScanProjectStatus status;
        private final List<TechnologyEvidence> technologyEvidence;

        @JsonCreator
        Project(
            @JsonProperty("name") String name,
            @JsonProperty("relativePath") String relativePath,
            @JsonProperty("status") ProjectScanProjectStatus status,
            @JsonProperty("technologyEvidence") List<TechnologyEvidence> technologyEvidence
        ) {
            this.name = Objects.requireNonNull(name, "name");
            this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
            this.status = Objects.requireNonNull(status, "status");
            this.technologyEvidence = technologyEvidence == null
                ? null : immutableCopy(technologyEvidence);
        }

        public String getName() {
            return name;
        }

        public String getRelativePath() {
            return relativePath;
        }

        public ProjectScanProjectStatus getStatus() {
            return status;
        }

        public List<TechnologyEvidence> getTechnologyEvidence() {
            return technologyEvidence;
        }
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(
            values,
            "projects"
        )));
    }
}
