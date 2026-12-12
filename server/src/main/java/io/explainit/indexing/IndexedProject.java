package io.explainit.indexing;

import io.explainit.discovery.ProjectEcosystem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class IndexedProject {

    private final String id;
    private final String name;
    private final String relativePath;
    private final ProjectEcosystem ecosystem;
    private final CodeIndexStatus status;
    private final boolean container;
    private final List<IndexedFile> files;
    private final List<IndexedSymbol> symbols;
    private final List<IndexedRelationship> relationships;
    private final List<CodeIndexIssue> issues;

    public IndexedProject(
        String id,
        String name,
        String relativePath,
        ProjectEcosystem ecosystem,
        CodeIndexStatus status,
        boolean container,
        List<IndexedFile> files,
        List<IndexedSymbol> symbols,
        List<IndexedRelationship> relationships,
        List<CodeIndexIssue> issues
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.ecosystem = Objects.requireNonNull(ecosystem, "ecosystem");
        this.status = Objects.requireNonNull(status, "status");
        this.container = container;
        this.files = immutableCopy(files);
        this.symbols = immutableCopy(symbols);
        this.relationships = immutableCopy(relationships);
        this.issues = immutableCopy(issues);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public ProjectEcosystem getEcosystem() {
        return ecosystem;
    }

    public CodeIndexStatus getStatus() {
        return status;
    }

    public boolean isContainer() {
        return container;
    }

    public List<IndexedFile> getFiles() {
        return files;
    }

    public List<IndexedSymbol> getSymbols() {
        return symbols;
    }

    public List<IndexedRelationship> getRelationships() {
        return relationships;
    }

    /** Files left out of, or only partly in, this snapshot. */
    public long getSkippedFileCount() {
        return issues.stream()
            .filter(issue -> issue.getCode() == CodeIndexIssue.Code.MALFORMED_SOURCE
                || issue.getCode() == CodeIndexIssue.Code.FILE_UNREADABLE
                || issue.getCode() == CodeIndexIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED)
            .map(CodeIndexIssue::getRelativePath).distinct().count();
    }

    public List<CodeIndexIssue> getIssues() {
        return issues;
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
