package io.explainit.indexing;

import java.util.Objects;

public final class IndexedSymbol {

    private final String id;
    private final String projectId;
    private final String fileId;
    private final String name;
    private final String qualifiedName;
    private final IndexedSymbolType type;
    private final int startLine;
    private final int endLine;
    private final String parentQualifiedName;
    private final String signature;

    public IndexedSymbol(
        String id,
        String projectId,
        String fileId,
        String name,
        String qualifiedName,
        IndexedSymbolType type,
        int startLine,
        int endLine,
        String parentQualifiedName
    ) {
        this(
            id,
            projectId,
            fileId,
            name,
            qualifiedName,
            type,
            startLine,
            endLine,
            parentQualifiedName,
            null
        );
    }

    public IndexedSymbol(
        String id,
        String projectId,
        String fileId,
        String name,
        String qualifiedName,
        IndexedSymbolType type,
        int startLine,
        int endLine,
        String parentQualifiedName,
        String signature
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.fileId = Objects.requireNonNull(fileId, "fileId");
        this.name = Objects.requireNonNull(name, "name");
        this.qualifiedName = Objects.requireNonNull(qualifiedName, "qualifiedName");
        this.type = Objects.requireNonNull(type, "type");
        this.startLine = startLine;
        this.endLine = endLine;
        this.parentQualifiedName = parentQualifiedName;
        this.signature = signature;
    }

    public String getId() {
        return id;
    }

    public String getProjectId() {
        return projectId;
    }

    public String getFileId() {
        return fileId;
    }

    public String getName() {
        return name;
    }

    public String getQualifiedName() {
        return qualifiedName;
    }

    public IndexedSymbolType getType() {
        return type;
    }

    public int getStartLine() {
        return startLine;
    }

    public int getEndLine() {
        return endLine;
    }

    public String getParentQualifiedName() {
        return parentQualifiedName;
    }

    public String getSignature() {
        return signature;
    }
}
