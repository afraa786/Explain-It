package io.explainit.indexing;

public enum IndexedRelationshipType {
    IMPORTS,
    /**
     * Reserved for future resolved call graph support. The current structural
     * parsers deliberately do not emit CALLS relationships.
     */
    CALLS,
    EXTENDS,
    IMPLEMENTS
}
