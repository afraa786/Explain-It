package io.explainit.indexing;

import java.util.Objects;

public final class CodeIndexFileChange {

    public enum Type {
        NEW,
        CHANGED,
        UNCHANGED,
        DELETED
    }

    private final String projectId;
    private final String relativePath;
    private final Type type;

    public CodeIndexFileChange(String projectId, String relativePath, Type type) {
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.type = Objects.requireNonNull(type, "type");
    }

    public String getProjectId() {
        return projectId;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public Type getType() {
        return type;
    }
}
