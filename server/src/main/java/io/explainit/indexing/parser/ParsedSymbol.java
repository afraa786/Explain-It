package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedSymbolType;

public final class ParsedSymbol {

    private final String name;
    private final String qualifiedName;
    private final IndexedSymbolType type;
    private final int startLine;
    private final int endLine;
    private final String parentQualifiedName;
    private final String signature;

    ParsedSymbol(
        String name,
        String qualifiedName,
        IndexedSymbolType type,
        int startLine,
        int endLine,
        String parentQualifiedName
    ) {
        this(
            name,
            qualifiedName,
            type,
            startLine,
            endLine,
            parentQualifiedName,
            "line:" + startLine
        );
    }

    ParsedSymbol(
        String name,
        String qualifiedName,
        IndexedSymbolType type,
        int startLine,
        int endLine,
        String parentQualifiedName,
        String signature
    ) {
        this.name = name;
        this.qualifiedName = qualifiedName;
        this.type = type;
        this.startLine = startLine;
        this.endLine = endLine;
        this.parentQualifiedName = parentQualifiedName;
        this.signature = signature;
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
