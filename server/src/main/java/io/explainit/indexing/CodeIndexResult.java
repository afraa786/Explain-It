package io.explainit.indexing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class CodeIndexResult {

    private final CodeIndexStatus status;
    private final Instant startTime;
    private final Instant endTime;
    private final long durationMillis;
    private final List<IndexedProject> projects;
    private final List<CodeIndexIssue> issues;
    private final List<String> newFiles;
    private final List<String> changedFiles;
    private final List<String> unchangedFiles;
    private final List<String> deletedFiles;
    private final List<CodeIndexFileChange> fileChanges;

    public CodeIndexResult(
        CodeIndexStatus status,
        Instant startTime,
        Instant endTime,
        long durationMillis,
        List<IndexedProject> projects,
        List<CodeIndexIssue> issues,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles
    ) {
        this(
            status,
            startTime,
            endTime,
            durationMillis,
            projects,
            issues,
            newFiles,
            changedFiles,
            unchangedFiles,
            deletedFiles,
            List.of()
        );
    }

    public CodeIndexResult(
        CodeIndexStatus status,
        Instant startTime,
        Instant endTime,
        long durationMillis,
        List<IndexedProject> projects,
        List<CodeIndexIssue> issues,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles,
        List<CodeIndexFileChange> fileChanges
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.startTime = Objects.requireNonNull(startTime, "startTime");
        this.endTime = Objects.requireNonNull(endTime, "endTime");
        this.durationMillis = durationMillis;
        this.projects = immutableCopy(projects);
        this.issues = immutableCopy(issues);
        this.newFiles = immutableCopy(newFiles);
        this.changedFiles = immutableCopy(changedFiles);
        this.unchangedFiles = immutableCopy(unchangedFiles);
        this.deletedFiles = immutableCopy(deletedFiles);
        this.fileChanges = immutableCopy(fileChanges);
    }

    public CodeIndexStatus getStatus() {
        return status;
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

    public List<IndexedProject> getProjects() {
        return projects;
    }

    public List<CodeIndexIssue> getIssues() {
        return issues;
    }

    public List<String> getNewFiles() {
        return newFiles;
    }

    public List<String> getChangedFiles() {
        return changedFiles;
    }

    public List<String> getUnchangedFiles() {
        return unchangedFiles;
    }

    public List<String> getDeletedFiles() {
        return deletedFiles;
    }

    public List<CodeIndexFileChange> getFileChanges() {
        return fileChanges;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
