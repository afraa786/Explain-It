package io.explainit.indexing;

import java.util.Objects;

public final class IndexedImport {

    private final String module;
    private final boolean staticImport;

    public IndexedImport(String module, boolean staticImport) {
        this.module = Objects.requireNonNull(module, "module");
        this.staticImport = staticImport;
    }

    public String getModule() {
        return module;
    }

    public boolean isStaticImport() {
        return staticImport;
    }
}
