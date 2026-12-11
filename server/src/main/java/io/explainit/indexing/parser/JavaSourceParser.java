package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedRelationshipType;
import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class JavaSourceParser implements SourceIndexParser {

    private static final Pattern PACKAGE = Pattern.compile(
        "(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\s*;"
    );
    private static final Pattern IMPORT = Pattern.compile(
        "(?m)^\\s*import\\s+(static\\s+)?([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*|\\.[*])*)\\s*;"
    );
    private static final Pattern TYPE_DECLARATION = Pattern.compile(
        "(?:^|\\s)(class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)"
    );
    private static final Pattern METHOD_DECLARATION = Pattern.compile(
        "(?:public|protected|private|static|final|synchronized|native|abstract|default|strictfp|\\s)*"
            + "(?:<[^>{}()]+>\\s*)?"
            + "(?:[A-Za-z_$][\\w$]*(?:<[A-Za-z_$<>?,\\s]+>)?(?:\\[\\])?\\s+)?"
            + "([A-Za-z_$][\\w$]*)\\s*\\("
    );
    private static final Pattern EXTENDS = Pattern.compile(
        "\\bextends\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)"
    );
    private static final Pattern IMPLEMENTS = Pattern.compile(
        "\\bimplements\\s+([^\\{;]+)"
    );

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, false, true);
        String maskedContent = String.join("\n", codeLines);
        String packageDeclaration = null;
        Matcher packageMatcher = PACKAGE.matcher(maskedContent);
        if (packageMatcher.find()) {
            packageDeclaration = packageMatcher.group(1);
        }

        List<ParsedImport> imports = new ArrayList<>();
        Matcher importMatcher = IMPORT.matcher(maskedContent);
        while (importMatcher.find()) {
            imports.add(new ParsedImport(
                importMatcher.group(2),
                importMatcher.group(1) != null
            ));
        }

        List<ParsedSymbol> symbols = new ArrayList<>();
        List<TypeDeclaration> types = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String code = codeLines[i];
            Matcher declaration = TYPE_DECLARATION.matcher(code);
            if (!declaration.find()) continue;
            int depth = ParserSupport.braceDepth(lines, i);
            TypeDeclaration parent = nearestTypeForLine(types, i + 1);
            String qualifiedName = qualifiedName(
                packageDeclaration,
                parent == null ? null : parent.qualifiedName,
                declaration.group(2)
            );
            IndexedSymbolType type = typeFor(declaration.group(1));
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
                type,
                current.startLine,
                current.endLine,
                parent == null ? null : parent.qualifiedName
            ));
        }

        for (int i = 0; i < lines.length; i++) {
            String code = ParserSupport.maskCommentsAndStrings(lines[i]);
            Matcher method = METHOD_DECLARATION.matcher(code);
            if (!method.find()) continue;
            String methodName = method.group(1);
            if (isControlKeyword(methodName)) continue;
            TypeDeclaration owner = nearestTypeForLine(types, i + 1);
            if (owner == null) continue;
            String qualifiedName = owner.qualifiedName + "." + methodName;
            IndexedSymbolType type = methodName.equals(owner.name)
                ? IndexedSymbolType.CONSTRUCTOR
                : IndexedSymbolType.METHOD;
            int endLine = matchingDeclarationEnd(lines, i);
            String signature = extractMethodSignature(code, methodName, i + 1);
            symbols.add(new ParsedSymbol(
                methodName,
                qualifiedName,
                type,
                i + 1,
                endLine,
                owner.qualifiedName,
                signature
            ));
        }

        List<ParsedRelationship> relationships = new ArrayList<>();
        for (TypeDeclaration type : types) {
            String declaration = declarationHeader(codeLines, type.startLine);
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
            packageDeclaration,
            imports,
            symbols,
            relationships,
            !ParserSupport.balanced(content)
        );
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

    private static String qualifiedName(
        String packageDeclaration,
        String parent,
        String name
    ) {
        String prefix = packageDeclaration == null ? "" : packageDeclaration + ".";
        if (parent != null) {
            prefix = parent + ".";
        }
        return prefix + name;
    }

    private static IndexedSymbolType typeFor(String keyword) {
        switch (keyword) {
            case "interface":
                return IndexedSymbolType.INTERFACE;
            case "enum":
                return IndexedSymbolType.ENUM;
            case "record":
                return IndexedSymbolType.RECORD;
            default:
                return IndexedSymbolType.CLASS;
        }
    }

    private static boolean isControlKeyword(String value) {
        return "if".equals(value) || "for".equals(value) || "while".equals(value)
            || "switch".equals(value) || "catch".equals(value)
            || "synchronized".equals(value);
    }

    private static String extractMethodSignature(
        String code,
        String methodName,
        int line
    ) {
        Matcher matcher = Pattern.compile(
            "\\b" + Pattern.quote(methodName) + "\\s*\\("
        ).matcher(code);
        if (!matcher.find()) {
            return "line:" + line;
        }

        int open = code.indexOf('(', matcher.start());
        int depth = 0;
        int close = -1;
        for (int i = open; i < code.length(); i++) {
            char current = code.charAt(i);
            if (current == '(') depth++;
            else if (current == ')') {
                depth--;
                if (depth == 0) {
                    close = i;
                    break;
                }
            }
        }
        if (close < 0) {
            return "line:" + line;
        }
        return normalizeParameterSignature(code.substring(open + 1, close));
    }

    private static String normalizeParameterSignature(String parameters) {
        if (parameters.trim().isEmpty()) {
            return "()";
        }
        List<String> normalized = new ArrayList<>();
        for (String parameter : splitTopLevel(parameters, ',')) {
            String value = parameter
                .replaceAll("@(?:[A-Za-z_$][\\w$]*\\.)*[A-Za-z_$][\\w$]*(?:\\([^)]*\\))?", "")
                .replaceAll("\\b(final)\\s+", "")
                .trim();
            value = value.replaceAll(
                "\\s+[A-Za-z_$][\\w$]*\\s*(\\.\\.\\.)?$",
                ""
            );
            value = value.replaceAll("\\s+", "")
                .replace("...", "[]");
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        return "(" + String.join(",", normalized) + ")";
    }

    private static int matchingDeclarationEnd(String[] lines, int startLine) {
        for (int i = startLine; i < lines.length; i++) {
            String code = ParserSupport.maskCommentsAndStrings(lines[i]);
            int brace = code.indexOf('{');
            int semicolon = code.indexOf(';');
            if (brace >= 0 && (semicolon < 0 || brace < semicolon)) {
                return ParserSupport.matchingBraceLine(lines, i);
            }
            if (semicolon >= 0) {
                return i + 1;
            }
        }
        return startLine + 1;
    }

    private static String declarationHeader(String[] codeLines, int startLine) {
        StringBuilder result = new StringBuilder();
        for (int i = startLine - 1; i < codeLines.length; i++) {
            String line = codeLines[i].trim();
            if (!line.isEmpty()) {
                result.append(line).append(' ');
            }
            if (line.contains("{")) {
                break;
            }
        }
        return result.toString();
    }

    private static List<String> splitTopLevel(String value, char delimiter) {
        List<String> result = new ArrayList<>();
        int start = 0;
        int angle = 0;
        int bracket = 0;
        int parentheses = 0;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '<') angle++;
            else if (current == '>') angle--;
            else if (current == '[') bracket++;
            else if (current == ']') bracket--;
            else if (current == '(') parentheses++;
            else if (current == ')') parentheses--;
            else if (current == delimiter && angle == 0
                && bracket == 0 && parentheses == 0) {
                result.add(value.substring(start, i));
                start = i + 1;
            }
        }
        result.add(value.substring(start));
        return result;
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
