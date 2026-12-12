package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedLanguage;
import io.explainit.indexing.IndexedRelationshipType;
import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class JavaScriptTypeScriptSourceParser implements SourceIndexParser {

    private static final Pattern IMPORT_FROM = Pattern.compile(
        "(?m)^\\s*import(?:\\s+[^;]*?\\s+from)?\\s*[\"']([^\"']+)[\"']"
    );
    private static final Pattern REQUIRE = Pattern.compile(
        "(?:require\\s*\\(|import\\s*\\()\\s*[\"']([^\"']+)[\"']"
    );
    private static final Pattern TYPE_DECLARATION = Pattern.compile(
        "(?:^|\\s)(class|interface|enum)\\s+([A-Za-z_$][\\w$]*)"
    );
    private static final Pattern FUNCTION_DECLARATION = Pattern.compile(
        "(?:^|\\s)(?:export\\s+)?(?:default\\s+)?(?:async\\s+)?function\\s+"
            + "([A-Za-z_$][\\w$]*)\\s*\\("
    );
    private static final Pattern ARROW_DECLARATION = Pattern.compile(
        "(?:^|\\s)(?:export\\s+)?(?:const|let|var)\\s+"
            + "([A-Za-z_$][\\w$]*)\\s*=\\s*(?:async\\s*)?(?:\\([^)]*\\)|[A-Za-z_$][\\w$]*)\\s*=>"
    );
    private static final Pattern METHOD_DECLARATION = Pattern.compile(
        "(?:^|\\s)(?:async\\s+)?([A-Za-z_$][\\w$]*)\\s*\\([^;{}]*\\)\\s*(?:\\{|$)"
    );
    private static final Pattern EXTENDS = Pattern.compile("\\bextends\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern IMPLEMENTS = Pattern.compile(
        "\\bimplements\\s+([A-Za-z_$][\\w$]*(?:\\s*,\\s*[A-Za-z_$][\\w$]*)*)"
    );

    private final IndexedLanguage language;

    JavaScriptTypeScriptSourceParser(IndexedLanguage language) {
        this.language = language;
    }

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, false, true);
        String moduleName = moduleName(relativePath);
        List<ParsedImport> imports = new ArrayList<>();
        Matcher importMatcher = IMPORT_FROM.matcher(content);
        while (importMatcher.find()) {
            imports.add(new ParsedImport(importMatcher.group(1), false));
        }
        Matcher requireMatcher = REQUIRE.matcher(content);
        while (requireMatcher.find()) {
            imports.add(new ParsedImport(requireMatcher.group(1), false));
        }

        List<ParsedSymbol> symbols = new ArrayList<>();
        List<TypeDeclaration> types = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String code = codeLines[i];
            Matcher declaration = TYPE_DECLARATION.matcher(code);
            if (!declaration.find()) continue;
            int depth = ParserSupport.braceDepth(lines, i);
            TypeDeclaration parent = nearestTypeForLine(types, i + 1);
            String qualifiedName = (parent == null ? moduleName : parent.qualifiedName)
                + "." + declaration.group(2);
            TypeDeclaration current = new TypeDeclaration(
                declaration.group(2),
                qualifiedName,
                depth,
                i + 1,
                ParserSupport.matchingBraceLine(lines, i)
            );
            types.add(current);
            symbols.add(new ParsedSymbol(
                current.name,
                current.qualifiedName,
                typeFor(declaration.group(1)),
                current.startLine,
                current.endLine,
                parent == null ? null : parent.qualifiedName
            ));
        }

        for (int i = 0; i < lines.length; i++) {
            String code = codeLines[i];
            Matcher function = FUNCTION_DECLARATION.matcher(code);
            if (function.find()) {
                String name = function.group(1);
                symbols.add(new ParsedSymbol(
                    name,
                    moduleName + "." + name,
                    IndexedSymbolType.FUNCTION,
                    i + 1,
                    ParserSupport.matchingBraceLine(lines, i),
                    null
                ));
                continue;
            }
            Matcher arrow = ARROW_DECLARATION.matcher(code);
            if (arrow.find()) {
                String name = arrow.group(1);
                symbols.add(new ParsedSymbol(
                    name,
                    moduleName + "." + name,
                    IndexedSymbolType.FUNCTION,
                    i + 1,
                    i + 1,
                    null
                ));
                continue;
            }
            Matcher method = METHOD_DECLARATION.matcher(code);
            if (!method.find()) continue;
            TypeDeclaration owner = nearestTypeForLine(types, i + 1);
            if (owner == null) continue;
            String name = method.group(1);
            if ("constructor".equals(name)) {
                name = owner.name;
            }
            symbols.add(new ParsedSymbol(
                name,
                owner.qualifiedName + "." + name,
                "constructor".equals(method.group(1))
                    ? IndexedSymbolType.CONSTRUCTOR
                    : IndexedSymbolType.METHOD,
                i + 1,
                code.contains("{")
                    ? ParserSupport.matchingBraceLine(lines, i)
                    : i + 1,
                owner.qualifiedName
            ));
        }

        List<ParsedRelationship> relationships = new ArrayList<>();
        for (TypeDeclaration type : types) {
            String declaration = codeLines[type.startLine - 1];
            Matcher extendsMatcher = EXTENDS.matcher(declaration);
            if (extendsMatcher.find()) {
                relationships.add(new ParsedRelationship(
                    type.qualifiedName,
                    extendsMatcher.group(1),
                    IndexedRelationshipType.EXTENDS
                ));
            }
            Matcher implementsMatcher = IMPLEMENTS.matcher(declaration);
            if (implementsMatcher.find()) {
                for (String target : implementsMatcher.group(1).split(",")) {
                    relationships.add(new ParsedRelationship(
                        type.qualifiedName,
                        target.trim(),
                        IndexedRelationshipType.IMPLEMENTS
                    ));
                }
            }
        }
        return new ParsedSource(
            null,
            imports,
            symbols,
            relationships,
            !JavaScriptDelimiterScanner.balanced(content)
        );
    }

    private static String moduleName(String relativePath) {
        String prefix = ParserSupport.packagePrefix(relativePath);
        String stem = ParserSupport.moduleStem(relativePath);
        return prefix.isEmpty() ? stem : prefix + "." + stem;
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

    private static IndexedSymbolType typeFor(String keyword) {
        if ("interface".equals(keyword)) {
            return IndexedSymbolType.INTERFACE;
        }
        if ("enum".equals(keyword)) {
            return IndexedSymbolType.ENUM;
        }
        return IndexedSymbolType.CLASS;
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
