package io.explainit.scan;

import java.util.Objects;

public final class ProjectScanIssue {

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }

    public enum Code {
        DISCOVERY_INVALID_SCAN_ROOT,
        DISCOVERY_UNREADABLE_DIRECTORY,
        DISCOVERY_UNREADABLE_FILE,
        DISCOVERY_UNREADABLE_MANIFEST,
        DISCOVERY_MALFORMED_MANIFEST,
        DISCOVERY_SYMBOLIC_LINK_SKIPPED,
        DISCOVERY_PATH_OUTSIDE_ROOT,
        DISCOVERY_SENSITIVE_FILE_SKIPPED,
        DISCOVERY_MAX_DEPTH_REACHED,
        DISCOVERY_MAX_DIRECTORIES_REACHED,
        DISCOVERY_MAX_FILES_REACHED,
        DISCOVERY_MAX_TEXT_FILE_SIZE_EXCEEDED,
        DISCOVERY_MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
        DISCOVERY_MAX_DURATION_REACHED,
        DISCOVERY_INVALID_ENTRY,
        DISCOVERY_DUPLICATE_CANDIDATE,
        DISCOVERY_AMBIGUOUS_PROJECT_MARKERS,
        DISCOVERY_AMBIGUOUS_PARENT,
        DISCOVERY_WORKSPACE_MEMBER_MISSING,
        DISCOVERY_WORKSPACE_MEMBER_NOT_PROJECT,
        DISCOVERY_UNSUPPORTED_WORKSPACE_PATTERN,
        DISCOVERY_OVERLAPPING_CANDIDATE_SCOPE,
        DISCOVERY_CANONICALIZATION_FAILED,
        DISCOVERY_PATH_IDENTITY_FAILED,
        DISCOVERY_FAILED,
        DISCOVERY_PARTIAL,
        ANALYSIS_FAILED,
        ANALYZER_FAILED,
        ANALYSIS_CONTEXT_FAILED,
        ANALYSIS_CONTEXT_PARTIAL,
        PROJECT_ROOT_INVALID,
        OWNERSHIP_BOUNDARY_INVALID,
        PROJECT_SKIPPED,
        DUPLICATE_PROJECT_ID,
        NO_ANALYZABLE_PROJECTS,
        TRAVERSAL_UNREADABLE_DIRECTORY,
        TRAVERSAL_UNREADABLE_FILE,
        TRAVERSAL_INVALID_ENTRY,
        TRAVERSAL_SYMBOLIC_LINK_SKIPPED,
        TRAVERSAL_OUTSIDE_ROOT,
        TRAVERSAL_SENSITIVE_FILE_SKIPPED,
        TRAVERSAL_MAX_DEPTH_REACHED,
        TRAVERSAL_MAX_DIRECTORIES_REACHED,
        TRAVERSAL_MAX_FILES_REACHED,
        TRAVERSAL_MAX_TEXT_FILE_SIZE_EXCEEDED,
        TRAVERSAL_MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
        TRAVERSAL_MAX_DURATION_REACHED
    }

    private final Code code;
    private final Severity severity;
    private final String relativePath;
    private final String message;
    private final boolean canContinue;
    private final String relatedProjectId;

    public ProjectScanIssue(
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
