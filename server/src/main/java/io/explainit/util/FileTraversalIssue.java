package io.explainit.util;

import java.util.Objects;

public final class FileTraversalIssue {

    public enum Code {
        UNREADABLE_DIRECTORY,
        UNREADABLE_FILE,
        INVALID_ENTRY,
        SYMBOLIC_LINK_SKIPPED,
        OUTSIDE_ROOT,
        SENSITIVE_FILE_SKIPPED,
        MAX_DEPTH_REACHED,
        MAX_DIRECTORIES_REACHED,
        MAX_FILES_REACHED,
        MAX_TEXT_FILE_SIZE_EXCEEDED,
        MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
        MAX_DURATION_REACHED
    }

    private final String relativePath;
    private final Code code;
    private final String message;

    public FileTraversalIssue(String relativePath, Code code, String message) {
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.code = Objects.requireNonNull(code, "code");
        this.message = Objects.requireNonNull(message, "message");
    }

    public String getRelativePath() {
        return relativePath;
    }

    public Code getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
