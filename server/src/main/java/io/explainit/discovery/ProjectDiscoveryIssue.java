package io.explainit.discovery;

import java.util.Objects;

public final class ProjectDiscoveryIssue {

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }

    public enum Code {
        INVALID_SCAN_ROOT,
        UNREADABLE_DIRECTORY,
        UNREADABLE_FILE,
        UNREADABLE_MANIFEST,
        MALFORMED_MANIFEST,
        SYMBOLIC_LINK_SKIPPED,
        PATH_OUTSIDE_ROOT,
        SENSITIVE_FILE_SKIPPED,
        MAX_DEPTH_REACHED,
        MAX_DIRECTORIES_REACHED,
        MAX_FILES_REACHED,
        MAX_TEXT_FILE_SIZE_EXCEEDED,
        MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
        MAX_DURATION_REACHED,
        INVALID_ENTRY,
        DUPLICATE_CANDIDATE,
        AMBIGUOUS_PROJECT_MARKERS,
        AMBIGUOUS_PARENT,
        WORKSPACE_MEMBER_MISSING,
        WORKSPACE_MEMBER_NOT_PROJECT,
        UNSUPPORTED_WORKSPACE_PATTERN,
        OVERLAPPING_CANDIDATE_SCOPE,
        CANONICALIZATION_FAILED,
        PATH_IDENTITY_FAILED
    }

    private final Code code;
    private final Severity severity;
    private final String relativePath;
    private final String message;
    private final boolean canContinue;
    private final String relatedProjectId;

    public ProjectDiscoveryIssue(
        Code code,
        Severity severity,
        String relativePath,
        String message,
        boolean canContinue,
        String relatedProjectId
    ) {
        this.code = Objects.requireNonNull(code, "code");
        this.severity = Objects.requireNonNull(severity, "severity");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.message = Objects.requireNonNull(message, "message");
        this.canContinue = canContinue;
        this.relatedProjectId = relatedProjectId;
    }

    public Code getCode() {
        return code;
    }

    public Severity getSeverity() {
        return severity;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public String getMessage() {
        return message;
    }

    public boolean canContinue() {
        return canContinue;
    }

    public String getRelatedProjectId() {
        return relatedProjectId;
    }
}
