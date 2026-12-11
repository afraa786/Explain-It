package io.explainit.indexing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class IndexedFile {

    private final String id;
    private final String projectId;
    private final String relativePath;
    private final IndexedLanguage language;
    private final String hash;
    private final long size;
    private final String packageDeclaration;
    private final List<IndexedImport> imports;
    private final List<String> symbolIds;
    private final IndexedFileStatus status;

    public IndexedFile(
        String id,
        String projectId,
        String relativePath,
        IndexedLanguage language,
        String hash,
        long size,
        String packageDeclaration,
        List<IndexedImport> imports,
        List<String> symbolIds,
        IndexedFileStatus status
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.language = Objects.requireNonNull(language, "language");
        this.hash = hash;
        this.size = size;
        this.packageDeclaration = packageDeclaration;
        this.imports = immutableCopy(imports);
        this.symbolIds = immutableCopy(symbolIds);
        this.status = Objects.requireNonNull(status, "status");
    }

    public String getId() {
        return id;
    }

    public String getProjectId() {
        return projectId;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public IndexedLanguage getLanguage() {
        return language;
    }

    public String getHash() {
        return hash;
    }

    public long getSize() {
        return size;
    }

    public String getPackageDeclaration() {
        return packageDeclaration;
    }

    public List<IndexedImport> getImports() {
        return imports;
    }

    public List<String> getSymbolIds() {
        return symbolIds;
    }

    public IndexedFileStatus getStatus() {
        return status;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
