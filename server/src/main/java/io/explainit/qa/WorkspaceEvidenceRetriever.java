package io.explainit.qa;

import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.ProjectDiscoveryService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** Gathers evidence from every indexed project under one folder, using the single-project retriever. */
public final class WorkspaceEvidenceRetriever implements EvidenceRetriever {
    private static final int MAX_PROJECTS = 12;
    private static final int MAX_SNIPPETS = 6;
    private final EvidenceRetriever delegate;
    private final Function<Path, List<String>> projects;

    public WorkspaceEvidenceRetriever(EvidenceRetriever delegate) {
        this(delegate, root -> java.util.stream.Stream.concat(
            new ProjectDiscoveryService().discover(root).getProjects().stream()
                .filter(DiscoveredProject::isAnalyzable).map(DiscoveredProject::getRelativePath),
            indexedFolders(root).stream()).distinct().toList());
    }

    WorkspaceEvidenceRetriever(EvidenceRetriever delegate, Function<Path, List<String>> projects) {
        this.delegate = delegate;
        this.projects = projects;
    }

    /** Child folders indexed on their own, including ones discovery does not call a project. */
    private static List<String> indexedFolders(Path root) {
        try (var entries = java.nio.file.Files.list(root)) {
            return entries.filter(path -> java.nio.file.Files.isRegularFile(
                    path.resolve(".explainit").resolve("code-index.sqlite")))
                .map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    @Override
    public Result retrieve(Path folder, String question) throws IOException, InterruptedException {
        String asked = question.toLowerCase(Locale.ROOT);
        // Projects named in the question go first.
        List<String> paths = projects.apply(folder).stream()
            .sorted(Comparator.comparing((String path) -> !named(asked, path)).thenComparing(path -> path))
            .toList();
        // Never answer about another project when the named one cannot be searched.
        if (java.nio.file.Files.isDirectory(folder)) {
            try (var entries = java.nio.file.Files.list(folder)) {
                var missing = entries.filter(java.nio.file.Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> !name.startsWith(".") && named(asked, name)
                        && paths.stream().noneMatch(path -> path.equals(name) || path.startsWith(name + "/")))
                    .findFirst();
                if (missing.isPresent()) {
                    throw new IndexUnavailableException("Project " + missing.get() + " has no usable index.");
                }
            }
        }
        List<String> warnings = new ArrayList<>();
        if (paths.size() > MAX_PROJECTS) warnings.add("Only " + MAX_PROJECTS + " projects were searched.");
        List<List<Snippet>> perProject = new ArrayList<>();
        int unindexed = 0;
        for (String path : paths.stream().limit(MAX_PROJECTS).toList()) {
            try {
                Result result = delegate.retrieve(folder.resolve(path).normalize(), question);
                String prefix = path.equals(".") ? "" : path.replace('\\', '/') + "/";
                List<Snippet> snippets = result.snippets().stream().map(value -> new Snippet(
                    prefix + value.path(), value.startLine(), value.endLine(), value.content())).toList();
                // A question that names one project is answered from that project only.
                if (named(asked, path)) return new Result(snippets, result.warnings());
                perProject.add(snippets);
                result.warnings().stream().filter(value -> !warnings.contains(value)).forEach(warnings::add);
            } catch (IOException e) {
                if (named(asked, path)) {
                    throw new IndexUnavailableException("Project " + path + " has no usable index.", e);
                }
                unindexed++;
            }
        }
        if (perProject.isEmpty()) {
            throw new IndexUnavailableException("No indexed projects were found under this folder.");
        }
        if (unindexed > 0) warnings.add(unindexed + " project(s) without a usable index were skipped.");
        List<Snippet> merged = new ArrayList<>();
        for (int rank = 0; rank < MAX_SNIPPETS && merged.size() < MAX_SNIPPETS; rank++) {
            for (List<Snippet> snippets : perProject) {
                if (rank < snippets.size() && merged.size() < MAX_SNIPPETS) merged.add(snippets.get(rank));
            }
        }
        return new Result(merged, warnings);
    }

    private static boolean named(String question, String path) {
        if (path.equals(".")) return false;
        String name = path.substring(path.replace('\\', '/').lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        return name.length() > 2 && java.util.regex.Pattern.compile(
            "(?<![a-z0-9])" + java.util.regex.Pattern.quote(name) + "(?![a-z0-9])").matcher(question).find();
    }
}
