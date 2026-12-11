package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedRelationshipType;

public final class ParsedRelationship {

    private final String sourceQualifiedName;
    private final String targetQualifiedName;
    private final IndexedRelationshipType type;

    ParsedRelationship(
        String sourceQualifiedName,
        String targetQualifiedName,
        IndexedRelationshipType type
    ) {
        this.sourceQualifiedName = sourceQualifiedName;
        this.targetQualifiedName = targetQualifiedName;
        this.type = type;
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
