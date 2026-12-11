package io.explainit.indexing.parser;

interface SourceIndexParser {
    ParsedSource parse(String content, String relativePath);
}
