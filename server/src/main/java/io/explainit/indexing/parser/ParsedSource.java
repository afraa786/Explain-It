package io.explainit.indexing.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ParsedSource {

    private final String packageDeclaration;
    private final List<ParsedImport> imports;
    private final List<ParsedSymbol> symbols;
    private final List<ParsedRelationship> relationships;
    private final boolean malformed;

    ParsedSource(
        String packageDeclaration,
        List<ParsedImport> imports,
        List<ParsedSymbol> symbols,
        List<ParsedRelationship> relationships,
        boolean malformed
    ) {
        this.packageDeclaration = packageDeclaration;
        this.imports = immutableCopy(imports);
        this.symbols = immutableCopy(symbols);
        this.relationships = immutableCopy(relationships);
        this.malformed = malformed;
    }

    public String getPackageDeclaration() {
        return packageDeclaration;
    }

    public List<ParsedImport> getImports() {
        return imports;
    }

    public List<ParsedSymbol> getSymbols() {
        return symbols;
    }

    public List<ParsedRelationship> getRelationships() {
        return relationships;
    }

    public boolean isMalformed() {
        return malformed;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
