package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedSymbolType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class GoSourceParser implements SourceIndexParser {

    private static final Pattern PACKAGE = Pattern.compile(
        "(?m)^\\s*package\\s+([A-Za-z_][\\w]*)"
    );
    private static final Pattern IMPORT = Pattern.compile(
        "(?m)^\\s*(?:[A-Za-z_][\\w]*\\s+)?\"([^\"]+)\""
    );
    private static final Pattern FUNCTION = Pattern.compile(
        "(?m)^\\s*func\\s+(?:\\(([^)]*)\\)\\s*)?([A-Za-z_][\\w]*)\\s*\\("
    );
    private static final Pattern TYPE = Pattern.compile(
        "(?m)^\\s*type\\s+([A-Za-z_][\\w]*)\\s+(struct|interface)"
    );

    @Override
    public ParsedSource parse(String content, String relativePath) {
        String[] lines = ParserSupport.lines(content);
        String[] codeLines = ParserSupport.maskCommentsAndStrings(lines, false, true);
        Matcher packageMatcher = PACKAGE.matcher(content);
        String packageName = packageMatcher.find() ? packageMatcher.group(1) : null;
        List<ParsedImport> imports = new ArrayList<>();
        Matcher importMatcher = IMPORT.matcher(content);
        while (importMatcher.find()) {
            imports.add(new ParsedImport(importMatcher.group(1), false));
        }

        List<ParsedSymbol> symbols = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String code = codeLines[i];
            Matcher typeMatcher = TYPE.matcher(code);
            if (typeMatcher.find()) {
                String name = typeMatcher.group(1);
                String qualified = qualified(packageName, name);
                symbols.add(new ParsedSymbol(
                    name,
                    qualified,
                    "interface".equals(typeMatcher.group(2))
                        ? IndexedSymbolType.INTERFACE
                        : IndexedSymbolType.CLASS,
                    i + 1,
                    ParserSupport.matchingBraceLine(lines, i),
                    null
                ));
                continue;
            }
            Matcher functionMatcher = FUNCTION.matcher(code);
            if (functionMatcher.find()) {
                String name = functionMatcher.group(2);
                String receiver = functionMatcher.group(1);
                String parent = null;
                IndexedSymbolType symbolType = IndexedSymbolType.FUNCTION;
                if (receiver != null) {
                    String[] receiverParts = receiver.trim().split("\\s+");
                    String receiverType = receiverParts[receiverParts.length - 1]
                        .replace("*", "");
                    parent = qualified(packageName, receiverType);
                    symbolType = IndexedSymbolType.METHOD;
                }
                symbols.add(new ParsedSymbol(
                    name,
                    parent == null
                        ? qualified(packageName, name)
                        : parent + "." + name,
                    symbolType,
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
            List.of(),
            !ParserSupport.balanced(content)
        );
    }

    private static String qualified(String packageName, String name) {
        return packageName == null ? name : packageName + "." + name;
    }
}
