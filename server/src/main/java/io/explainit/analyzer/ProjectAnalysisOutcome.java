package io.explainit.analyzer;

import io.explainit.dto.ProjectMetadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class ProjectAnalysisOutcome {

    private final ProjectAnalysisStatus status;
    private final ProjectMetadata metadata;
    private final List<ProjectAnalysisFailure> failures;

    public ProjectAnalysisOutcome(
        ProjectAnalysisStatus status,
        ProjectMetadata metadata,
        List<ProjectAnalysisFailure> failures
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.metadata = metadata;
        this.failures = Collections.unmodifiableList(
            new ArrayList<>(Objects.requireNonNull(failures, "failures"))
        );
    }

    public ProjectAnalysisStatus getStatus() {
        return status;
    }

    public ProjectMetadata getMetadata() {
        return metadata;
    }

    public List<ProjectAnalysisFailure> getFailures() {
        return failures;
    }

    public boolean isUsable() {
        return metadata != null && status != ProjectAnalysisStatus.FAILED;
    }
}
