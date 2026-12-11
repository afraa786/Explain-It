package io.explainit.scan;

import io.explainit.discovery.DiscoveryStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ProjectScanResult {

    private final ProjectScanStatus status;
    private final DiscoveryStatus discoveryStatus;
    private final String scanRootName;
    private final String scanRootIdentity;
    private final Instant startTime;
    private final Instant endTime;
    private final long durationMillis;
    private final ProjectScanSummary summary;
    private final List<ProjectScanProjectResult> projects;
    private final List<ProjectScanIssue> issues;

    public ProjectScanResult(
        ProjectScanStatus status,
        DiscoveryStatus discoveryStatus,
        String scanRootName,
        String scanRootIdentity,
        Instant startTime,
        Instant endTime,
        long durationMillis,
        ProjectScanSummary summary,
        List<ProjectScanProjectResult> projects,
        List<ProjectScanIssue> issues
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.discoveryStatus = Objects.requireNonNull(discoveryStatus, "discoveryStatus");
        this.scanRootName = scanRootName;
        this.scanRootIdentity = scanRootIdentity;
        this.startTime = Objects.requireNonNull(startTime, "startTime");
        this.endTime = Objects.requireNonNull(endTime, "endTime");
        this.durationMillis = durationMillis;
        this.summary = Objects.requireNonNull(summary, "summary");
        this.projects = immutableCopy(projects);
        this.issues = immutableCopy(issues);
    }

    public ProjectScanStatus getStatus() {
        return status;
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

    public Instant getStartTime() {
        return startTime;
    }

    public Instant getEndTime() {
        return endTime;
    }

    public long getDurationMillis() {
        return durationMillis;
    }

    public ProjectScanSummary getSummary() {
        return summary;
    }

    public List<ProjectScanProjectResult> getProjects() {
        return projects;
    }

    public List<ProjectScanIssue> getIssues() {
        return issues;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
