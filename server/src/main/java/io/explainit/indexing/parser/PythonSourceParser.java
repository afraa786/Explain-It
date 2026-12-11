package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedRelationshipType;
import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PythonSourceParser implements SourceIndexParser {

    private static final Pattern IMPORT = Pattern.compile(
        "^\\s*(?:from\\s+([.]*)([A-Za-z_][\\w.]*)?\\s+import\\s+(.+)|import\\s+(.+))"
    );
    private static final Pattern CLASS = Pattern.compile(
        "^([ ]*)class\\s+([A-Za-z_][\\w]*)(?:\\(([^)]*)\\))?:"
    );
    private static final Pattern FUNCTION = Pattern.compile(
        "^([ ]*)(?:async\\s+)?def\\s+([A-Za-z_][\\w]*)\\s*\\("
    );

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, true, false);
        List<ParsedImport> imports = new ArrayList<>();
        List<ParsedSymbol> symbols = new ArrayList<>();
        List<ParsedRelationship> relationships = new ArrayList<>();
        String module = ParserSupport.packagePrefix(relativePath)
            + (ParserSupport.packagePrefix(relativePath).isEmpty() ? "" : ".")
            + ParserSupport.moduleStem(relativePath);

        for (String line : codeLines) {
            Matcher matcher = IMPORT.matcher(line);
            if (!matcher.find()) continue;
            if (matcher.group(1) != null) {
                String importedModule = matcher.group(1)
                    + (matcher.group(2) == null ? "" : matcher.group(2));
                imports.add(new ParsedImport(importedModule, false));
            } else {
                for (String value : matcher.group(4).split(",")) {
                    String name = value.trim().split("\\s+as\\s+", 2)[0].trim();
                    if (!name.isEmpty()) imports.add(new ParsedImport(name, false));
                }
            }
        }

        List<Scope> scopes = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = codeLines[i];
            Matcher classMatcher = CLASS.matcher(line);
            if (classMatcher.find()) {
                int indent = classMatcher.group(1).length();
                Scope parent = nearestScope(scopes, indent, i + 1);
                String qualified = parent == null
                    ? module + "." + classMatcher.group(2)
                    : parent.qualified + "." + classMatcher.group(2);
                int end = blockEnd(lines, i, indent);
                scopes.add(new Scope(i + 1, indent, qualified, end, true));
                symbols.add(new ParsedSymbol(
                    classMatcher.group(2),
                    qualified,
                    IndexedSymbolType.CLASS,
                    i + 1,
                    end,
                    parent == null ? null : parent.qualified
                ));
                String bases = classMatcher.group(3);
                if (bases != null) {
                    for (String base : bases.split(",")) {
                        relationships.add(new ParsedRelationship(
                            qualified,
                            base.trim(),
                            IndexedRelationshipType.EXTENDS
                        ));
                    }
                }
                continue;
            }

            Matcher functionMatcher = FUNCTION.matcher(line);
            if (functionMatcher.find()) {
                int indent = functionMatcher.group(1).length();
                Scope parent = nearestScope(scopes, indent, i + 1);
                String qualified = parent == null
                    ? module + "." + functionMatcher.group(2)
                    : parent.qualified + "." + functionMatcher.group(2);
                int end = blockEnd(lines, i, indent);
                boolean classMethod = parent != null && parent.isClass;
                symbols.add(new ParsedSymbol(
                    functionMatcher.group(2),
                    qualified,
                    classMethod
                        ? IndexedSymbolType.METHOD
                        : IndexedSymbolType.FUNCTION,
                    i + 1,
                    end,
                    parent == null ? null : parent.qualified
                ));
                scopes.add(new Scope(i + 1, indent, qualified, end, false));
            }
        }

        return new ParsedSource(
            null,
            imports,
            symbols,
            relationships,
            !validIndentation(lines)
        );
    }

    private static int blockEnd(String[] lines, int start, int indent) {
        for (int i = start + 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().isEmpty()) continue;
            int currentIndent = leadingSpaces(line);
            if (currentIndent <= indent) return i;
        }
        return lines.length;
    }

    private static Scope nearestScope(
        List<Scope> scopes,
        int indent,
        int line
    ) {
        Scope nearest = null;
        for (Scope scope : scopes) {
            if (scope.indent < indent
                && scope.endLine >= line
                && (nearest == null
                    || scope.indent > nearest.indent
                    || (scope.indent == nearest.indent
                        && scope.startLine > nearest.startLine))) {
                nearest = scope;
            }
        }
        return nearest;
    }

    private static int leadingSpaces(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') count++;
        return count;
    }

    private static boolean validIndentation(String[] lines) {
        for (String line : lines) {
            if (line.contains("\t") && line.trim().startsWith("def")) return false;
        }
        return true;
    }

    private static final class Scope {
        private final int startLine;
        private final int indent;
        private final String qualified;
        private final int endLine;
        private final boolean isClass;

        private Scope(
            int startLine,
            int indent,
            String qualified,
            int endLine,
            boolean isClass
        ) {
            this.startLine = startLine;
            this.indent = indent;
            this.qualified = qualified;
            this.endLine = endLine;
            this.isClass = isClass;
        }
    }
}
