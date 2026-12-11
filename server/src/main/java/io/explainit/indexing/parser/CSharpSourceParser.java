package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedRelationshipType;
import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CSharpSourceParser implements SourceIndexParser {

    private static final Pattern NAMESPACE = Pattern.compile(
        "(?m)^\\s*namespace\\s+([A-Za-z_][\\w.]*)"
    );
    private static final Pattern USING = Pattern.compile(
        "(?m)^\\s*using\\s+(?:static\\s+)?([A-Za-z_][\\w.]*)\\s*;"
    );
    private static final Pattern TYPE = Pattern.compile(
        "(?:^|\\s)(?:public|internal|private|protected|static|abstract|sealed|partial|\\s)*"
            + "(class|interface|enum|record(?:\\s+(?:class|struct))?)\\s+"
            + "([A-Za-z_][\\w]*)"
    );
    private static final Pattern METHOD = Pattern.compile(
        "(?:^|\\s)(?:public|private|protected|internal|static|virtual|override|async|sealed|partial|\\s)*"
            + "(?:[A-Za-z_][\\w]*(?:<[^>]+>)?(?:\\[\\])?\\s+)?"
            + "([A-Za-z_][\\w]*)\\s*\\("
    );
    private static final Pattern INHERITANCE = Pattern.compile(
        "\\b(?:class|record(?:\\s+(?:class|struct))?)\\s+"
            + "[A-Za-z_][\\w]*\\s*:\\s*([^\\{]+)"
    );
    private static final Pattern IMPLEMENTS = Pattern.compile(
        "\\binterface\\s+[A-Za-z_][\\w]*\\s*:\\s*([A-Za-z_][\\w.]*)"
    );

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, false, true);
        String maskedContent = String.join("\n", codeLines);
        Matcher namespaceMatcher = NAMESPACE.matcher(maskedContent);
        String namespace = namespaceMatcher.find() ? namespaceMatcher.group(1) : null;
        List<ParsedImport> imports = new ArrayList<>();
        Matcher usingMatcher = USING.matcher(maskedContent);
        while (usingMatcher.find()) {
            imports.add(new ParsedImport(usingMatcher.group(1), false));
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
                    ? qualified(namespace, name)
                    : parent.qualifiedName + "." + name;
                IndexedSymbolType type = typeFor(typeMatcher.group(1));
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
                Matcher inheritance = INHERITANCE.matcher(code);
                if (inheritance.find()) {
                    String[] targets = inheritance.group(1).split(",");
                    for (int targetIndex = 0; targetIndex < targets.length; targetIndex++) {
                        String target = targets[targetIndex].trim();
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
                Matcher implementsMatcher = IMPLEMENTS.matcher(code);
                if (implementsMatcher.find()) {
                    relationships.add(new ParsedRelationship(
                        qualified,
                        implementsMatcher.group(1),
                        IndexedRelationshipType.IMPLEMENTS
                    ));
                }
                continue;
            }
            Matcher methodMatcher = METHOD.matcher(code);
            if (methodMatcher.find()) {
                String name = methodMatcher.group(1);
                TypeDeclaration owner = nearestTypeForLine(types, i + 1);
                String parent = owner == null ? null : owner.qualifiedName;
                boolean constructor = owner != null && owner.name.equals(name);
                symbols.add(new ParsedSymbol(
                    name,
                    parent == null
                        ? qualified(namespace, name)
                        : parent + "." + name,
                    constructor
                        ? IndexedSymbolType.CONSTRUCTOR
                        : IndexedSymbolType.METHOD,
                    i + 1,
                    ParserSupport.matchingBraceLine(lines, i),
                    parent
                ));
            }
        }
        return new ParsedSource(
            namespace,
            imports,
            symbols,
            relationships,
            !ParserSupport.balanced(content)
        );
    }

    private static IndexedSymbolType typeFor(String keyword) {
        if ("interface".equals(keyword)) return IndexedSymbolType.INTERFACE;
        if ("enum".equals(keyword)) return IndexedSymbolType.ENUM;
        if (keyword.startsWith("record")) return IndexedSymbolType.RECORD;
        return IndexedSymbolType.CLASS;
    }

    private static String qualified(String namespace, String name) {
        return namespace == null ? name : namespace + "." + name;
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
