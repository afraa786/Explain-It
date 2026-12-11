package io.explainit.indexing;

import java.util.Objects;

public final class IndexedRelationship {

    private final String id;
    private final String projectId;
    private final String sourceSymbolId;
    private final String sourceQualifiedName;
    private final String targetQualifiedName;
    private final IndexedRelationshipType type;

    public IndexedRelationship(
        String id,
        String projectId,
        String sourceSymbolId,
        String sourceQualifiedName,
        String targetQualifiedName,
        IndexedRelationshipType type
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.sourceSymbolId = sourceSymbolId;
        this.sourceQualifiedName = Objects.requireNonNull(
            sourceQualifiedName,
            "sourceQualifiedName"
        );
        this.targetQualifiedName = Objects.requireNonNull(
            targetQualifiedName,
            "targetQualifiedName"
        );
        this.type = Objects.requireNonNull(type, "type");
    }

    public String getId() {
        return id;
    }

    public String getProjectId() {
        return projectId;
    }

    public String getSourceSymbolId() {
        return sourceSymbolId;
    }

    public String getSourceQualifiedName() {
        return sourceQualifiedName;
    }

    public String getTargetQualifiedName() {
        return targetQualifiedName;
    }

    public IndexedRelationshipType getType() {
        return type;
    }
}
