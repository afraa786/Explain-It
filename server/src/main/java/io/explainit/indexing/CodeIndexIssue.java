package io.explainit.indexing;

import java.util.Objects;

public final class CodeIndexIssue {

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }

    public enum Code {
        INVALID_SCAN_ROOT,
        DISCOVERY_FAILED,
        DISCOVERY_PARTIAL,
        DISCOVERY_ISSUE,
        NO_ANALYZABLE_PROJECTS,
        DUPLICATE_PROJECT_ID,
        PROJECT_CONTEXT_FAILED,
        INDEX_STORAGE_FAILED,
        OWNERSHIP_BOUNDARY_INVALID,
        FILE_UNREADABLE,
        MALFORMED_SOURCE,
        SNAPSHOT_NOT_SAVED,
        UNSUPPORTED_FILE,
        BINARY_FILE_SKIPPED,
        SENSITIVE_FILE_SKIPPED,
        SYMBOLIC_LINK_SKIPPED,
        OUTSIDE_ROOT,
        MAX_DEPTH_REACHED,
        MAX_DIRECTORIES_REACHED,
        MAX_FILES_REACHED,
        MAX_TEXT_FILE_SIZE_EXCEEDED,
        MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
        MAX_DURATION_REACHED,
        INVALID_ENTRY
    }

    private final Code code;
    private final Severity severity;
    private final String relativePath;
    private final String message;
    private final boolean canContinue;
    private final String relatedProjectId;

    public CodeIndexIssue(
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
