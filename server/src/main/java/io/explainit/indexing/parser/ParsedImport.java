package io.explainit.indexing.parser;

public final class ParsedImport {

    private final String module;
    private final boolean staticImport;

    ParsedImport(String module, boolean staticImport) {
        this.module = module;
        this.staticImport = staticImport;
    }

    public String getModule() {
        return module;
    }

    public boolean isStaticImport() {
        return staticImport;
    }
}
