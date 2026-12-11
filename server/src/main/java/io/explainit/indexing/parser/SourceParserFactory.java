package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedLanguage;

public final class SourceParserFactory {

    private SourceParserFactory() {
    }

    public static ParsedSource parse(
        IndexedLanguage language,
        String content,
        String relativePath
    ) {
        SourceIndexParser parser;
        switch (language) {
            case JAVA:
                parser = new JavaSourceParser();
                break;
            case JAVASCRIPT:
            case TYPESCRIPT:
                parser = new JavaScriptTypeScriptSourceParser(language);
                break;
            case PYTHON:
                parser = new PythonSourceParser();
                break;
            case GO:
                parser = new GoSourceParser();
                break;
            case KOTLIN:
                parser = new KotlinSourceParser();
                break;
            case CSHARP:
                parser = new CSharpSourceParser();
                break;
            default:
                throw new IllegalArgumentException("Unsupported source language.");
        }
        return parser.parse(content, relativePath);
    }
}
