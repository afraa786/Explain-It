package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedRelationshipType;
import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class KotlinSourceParser implements SourceIndexParser {

    private static final Pattern PACKAGE = Pattern.compile(
        "(?m)^\\s*package\\s+([A-Za-z_][\\w.]*)"
    );
    private static final Pattern IMPORT = Pattern.compile(
        "(?m)^\\s*import\\s+([A-Za-z_][\\w.*]*)"
    );
    private static final Pattern TYPE = Pattern.compile(
        "(?:^|\\s)(?:data\\s+|sealed\\s+|enum\\s+|value\\s+|open\\s+|abstract\\s+)?"
            + "(class|interface|object|enum\\s+class)\\s+([A-Za-z_][\\w]*)"
    );
    private static final Pattern FUNCTION = Pattern.compile(
        "(?:^|\\s)(?:suspend\\s+)?fun\\s+(?:<[^>]+>\\s*)?"
            + "([A-Za-z_][\\w]*)\\s*\\("
    );
    private static final Pattern SUPERTYPES = Pattern.compile(
        "\\b(?:class|interface|object)\\s+[A-Za-z_][\\w]*[^:{]*:"
            + "\\s*([^\\{]+)"
    );

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, false, true);
        String maskedContent = String.join("\n", codeLines);
        Matcher packageMatcher = PACKAGE.matcher(maskedContent);
        String packageName = packageMatcher.find() ? packageMatcher.group(1) : null;
        List<ParsedImport> imports = new ArrayList<>();
        Matcher importMatcher = IMPORT.matcher(maskedContent);
        while (importMatcher.find()) {
            imports.add(new ParsedImport(importMatcher.group(1), false));
        }

        List<ParsedSymbol> symbols = new ArrayList<>();
        List<ParsedRelationship> relationships = new ArrayList<>();
        List<TypeDeclaration> types = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String code = codeLines[i];
            Matcher typeMatcher = TYPE.matcher(code);
            if (typeMatcher.find()) {
                String name = typeMatcher.group(2);
                int depth = ParserSupport.braceDepth(lines, i);
                TypeDeclaration parent = nearestTypeForLine(types, i + 1);
                String qualified = parent == null
                    ? qualified(packageName, name)
                    : parent.qualifiedName + "." + name;
                IndexedSymbolType type = typeMatcher.group(1).contains("interface")
                    ? IndexedSymbolType.INTERFACE
                    : (typeMatcher.group(1).contains("enum")
                        ? IndexedSymbolType.ENUM
                        : IndexedSymbolType.CLASS);
                TypeDeclaration current = new TypeDeclaration(
                    name,
                    qualified,
                    depth,
                    i + 1,
                    ParserSupport.matchingBraceLine(lines, i)
                );
                types.add(current);
                symbols.add(new ParsedSymbol(
                    name,
                    qualified,
                    type,
                    i + 1,
                    current.endLine,
                    parent == null ? null : parent.qualifiedName
                ));
                Matcher supertypes = SUPERTYPES.matcher(code);
                if (supertypes.find()) {
                    String[] targets = supertypes.group(1).split(",");
                    for (int targetIndex = 0; targetIndex < targets.length; targetIndex++) {
                        String target = targets[targetIndex].trim()
                            .replaceAll("\\([^)]*\\)", "");
                        if (target.isEmpty()) continue;
                        relationships.add(new ParsedRelationship(
                            qualified,
                            target,
                            targetIndex == 0
                                ? IndexedRelationshipType.EXTENDS
                                : IndexedRelationshipType.IMPLEMENTS
                        ));
                    }
                }
                continue;
            }
            Matcher functionMatcher = FUNCTION.matcher(code);
            if (functionMatcher.find()) {
                String name = functionMatcher.group(1);
                TypeDeclaration owner = nearestTypeForLine(types, i + 1);
                String parent = owner == null ? null : owner.qualifiedName;
                symbols.add(new ParsedSymbol(
                    name,
                    parent == null
                        ? qualified(packageName, name)
                        : parent + "." + name,
                    owner == null
                        ? IndexedSymbolType.FUNCTION
                        : IndexedSymbolType.METHOD,
                    i + 1,
                    ParserSupport.matchingBraceLine(lines, i),
                    parent
                ));
            }
        }
        return new ParsedSource(
            packageName,
            imports,
            symbols,
            relationships,
            !ParserSupport.balanced(content)
        );
    }

    private static String qualified(String packageName, String name) {
        return packageName == null ? name : packageName + "." + name;
    }

    private static TypeDeclaration nearestTypeForLine(
        List<TypeDeclaration> types,
        int line
    ) {
        TypeDeclaration nearest = null;
        for (TypeDeclaration type : types) {
            if (type.startLine <= line && type.endLine >= line
                && (nearest == null || type.depth > nearest.depth)) {
                nearest = type;
            }
        }
        return nearest;
    }

    private static final class TypeDeclaration {
        private final String name;
        private final String qualifiedName;
        private final int depth;
        private final int startLine;
        private final int endLine;

        private TypeDeclaration(
            String name,
            String qualifiedName,
            int depth,
            int startLine,
            int endLine
        ) {
            this.name = name;
            this.qualifiedName = qualifiedName;
            this.depth = depth;
            this.startLine = startLine;
            this.endLine = endLine;
        }
    }
}
