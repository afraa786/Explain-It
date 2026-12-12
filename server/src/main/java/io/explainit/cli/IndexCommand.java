package io.explainit.cli;

import io.explainit.indexing.CodeIndexIssue;
import io.explainit.indexing.CodeIndexResult;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.IndexedProject;
import io.explainit.indexing.EmbeddingGenerationService;
import io.explainit.indexing.SemanticIndexer;
import io.explainit.inference.InferenceException;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "index", mixinStandardHelpOptions = true,
    description = "Index projects in a local directory.")
public final class IndexCommand implements Callable<Integer> {
    @Parameters(index = "0", paramLabel = "DIRECTORY")
    private Path directory;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final CodeIndexService service;
    private final Supplier<SemanticIndexer> semanticIndexer;

    @Option(names = "--retry-embeddings",
        description = "Refresh the code index and require semantic indexing to succeed.")
    private boolean retryEmbeddings;

    @Option(names = "--verbose", description = "List every file that was not indexed.")
    private boolean verbose;

    private final java.util.Set<String> projectIds = new java.util.HashSet<>();
    private long totalFiles;
    private long totalSymbols;
    private long totalProblems;
    private CodeIndexStatus overall = CodeIndexStatus.COMPLETE;

    public IndexCommand() {
        this(new CodeIndexService());
    }

    IndexCommand(CodeIndexService service) {
        this(service, EmbeddingGenerationService::create);
    }

    IndexCommand(CodeIndexService service, Supplier<SemanticIndexer> semanticIndexer) {
        this.service = service;
        this.semanticIndexer = semanticIndexer;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        Path root = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            err.println("ERROR: Index directory does not exist or is not a directory.");
            return 2;
        }
        java.util.List<Path> roots = io.explainit.discovery.ProjectRootFinder.find(root,
            io.explainit.discovery.ProjectRootFinder.DEFAULT_DEPTH,
            io.explainit.discovery.ProjectRootFinder.DEFAULT_PROJECTS).roots();
        projectIds.clear();
        totalFiles = 0;
        totalSymbols = 0;
        totalProblems = 0;
        overall = CodeIndexStatus.COMPLETE;
        service.setProgressListener((project, done, total) -> {
            if (done % 25 == 0 || done == total) {
                err.printf("Indexing %s... %d/%d files%n", project, done, total);
                err.flush();
            }
        });
        if (roots.isEmpty() || roots.contains(root)) {
            int code = indexOne(root, out, err);
            summarize(out);
            return code;
        }
        java.util.List<String> failed = new java.util.ArrayList<>();
        for (Path project : roots) {
            try {
                if (indexOne(project, out, err) != 0) failed.add(root.relativize(project) + ": see messages above");
            } catch (RuntimeException e) {
                failed.add(root.relativize(project) + ": " + e.getClass().getSimpleName());
            }
            if (Thread.currentThread().isInterrupted()) return 130;
        }
        out.printf("Folder summary: %d project(s), %d failed%n", roots.size(), failed.size());
        failed.forEach(line -> out.println("  Failed: " + line));
        if (!failed.isEmpty()) {
            out.println("Index status: PARTIAL (the other projects were indexed and can be used)");
            if (overall == CodeIndexStatus.COMPLETE) overall = CodeIndexStatus.PARTIAL;
        }
        summarize(out);
        return failed.isEmpty() ? 0 : 1;
    }

    private void summarize(PrintWriter out) {
        out.printf(java.util.Locale.US, "Index %s: %,d projects, %,d files, %,d symbols, %,d problems.%n",
            overall, projectIds.size(), totalFiles, totalSymbols, totalProblems);
        out.flush();
    }

    /** Anything that needs the user's attention, as opposed to files the index does not read by design. */
    private static boolean isProblem(CodeIndexIssue issue) {
        return issue.getSeverity() != CodeIndexIssue.Severity.INFO;
    }

    private static String notIndexed(java.util.List<CodeIndexIssue> unsupported) {
        java.util.Set<String> types = new java.util.LinkedHashSet<>();
        for (CodeIndexIssue issue : unsupported) {
            String name = issue.getRelativePath().substring(issue.getRelativePath().lastIndexOf('/') + 1);
            int dot = name.lastIndexOf('.');
            types.add(dot < 0 ? name : name.substring(dot).toLowerCase(java.util.Locale.ROOT));
        }
        String listed = types.stream().limit(12).collect(java.util.stream.Collectors.joining(", "));
        return unsupported.size() + " files not indexed (unsupported types: " + listed
            + (types.size() > 12 ? ", ..." : "") + "). Use --verbose to list them.";
    }

    private int indexOne(Path root, PrintWriter out, PrintWriter err) {
        boolean partialFails = !root.equals(directory.toAbsolutePath().normalize());
        out.printf("Indexing: %s%n", root);
        CodeIndexResult result = service.index(root);
        out.printf("Index status: %s%n", result.getStatus());
        result.getIssues().stream().filter(IndexCommand::isProblem).forEach(issue ->
            out.printf("  [%s] %s: %s%n", issue.getCode(), issue.getRelativePath(), issue.getMessage()));
        int files = 0;
        long indexedFiles = 0;
        int symbols = 0;
        for (IndexedProject project : result.getProjects()) {
            files += project.getFiles().size();
            indexedFiles += project.getFiles().stream()
                .filter(file -> file.getStatus() != io.explainit.indexing.IndexedFileStatus.PARTIAL
                    && file.getStatus() != io.explainit.indexing.IndexedFileStatus.UNSUPPORTED).count();
            symbols += project.getSymbols().size();
            out.printf("- %s [%s] - %s (files=%d symbols=%d)%n",
                project.getName(), project.getRelativePath(), project.getStatus(),
                project.getFiles().size(), project.getSymbols().size());
        }
        long skipped = result.getIssues().stream().filter(issue ->
            issue.getCode() == CodeIndexIssue.Code.SENSITIVE_FILE_SKIPPED
                || issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE
                || issue.getCode() == CodeIndexIssue.Code.BINARY_FILE_SKIPPED
                || issue.getCode() == CodeIndexIssue.Code.FILE_UNREADABLE
                || issue.getCode() == CodeIndexIssue.Code.SYMBOLIC_LINK_SKIPPED
                || issue.getCode() == CodeIndexIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED
                || issue.getCode() == CodeIndexIssue.Code.OUTSIDE_ROOT).count();
        out.printf("Projects=%d files=%d symbols=%d new=%d changed=%d unchanged=%d deleted=%d skipped reports=%d%n",
            result.getProjects().size(), files, symbols, result.getNewFiles().size(),
            result.getChangedFiles().size(), result.getUnchangedFiles().size(),
            result.getDeletedFiles().size(), skipped);
        out.printf("Source summary: indexed=%d unsupported=%d binary=%d unreadable=%d malformed=%d%n",
            indexedFiles, countIssues(result, CodeIndexIssue.Code.UNSUPPORTED_FILE),
            countIssues(result, CodeIndexIssue.Code.BINARY_FILE_SKIPPED),
            countIssues(result, CodeIndexIssue.Code.FILE_UNREADABLE),
            countIssues(result, CodeIndexIssue.Code.MALFORMED_SOURCE));
        java.util.List<CodeIndexIssue> unsupported = new java.util.ArrayList<>();
        for (CodeIndexIssue issue : result.getIssues()) {
            if (isProblem(issue)) continue;
            if (!verbose && issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE) unsupported.add(issue);
            else out.printf("  [%s] %s: %s%n", issue.getCode(), issue.getRelativePath(), issue.getMessage());
        }
        if (!unsupported.isEmpty()) out.println(notIndexed(unsupported));
        for (IndexedProject project : result.getProjects()) {
            if (!project.isContainer() || !project.getFiles().isEmpty()) {
                projectIds.add(root + "\0" + project.getId());
            }
        }
        totalFiles += files;
        totalSymbols += symbols;
        totalProblems += result.getIssues().stream().filter(IndexCommand::isProblem).count();
        if (result.getStatus().ordinal() != CodeIndexStatus.COMPLETE.ordinal()
            && overall != CodeIndexStatus.FAILED) {
            overall = result.getStatus();
        }
        boolean kept = result.getIssues().stream()
            .anyMatch(issue -> issue.getCode() == CodeIndexIssue.Code.SNAPSHOT_NOT_SAVED);
        if (kept) {
            out.println("The run was incomplete, so the previous index was kept.");
        } else if (result.getStatus() == CodeIndexStatus.PARTIAL) {
            long skippedFiles = result.getProjects().stream().mapToLong(IndexedProject::getSkippedFileCount).sum();
            if (skippedFiles > 0) out.println("Index saved as partial, " + skippedFiles + " files skipped.");
        }

        boolean failed = result.getStatus() == CodeIndexStatus.FAILED
            || result.getProjects().stream().anyMatch(project -> project.getStatus() == CodeIndexStatus.FAILED);
        if (result.getStatus() == CodeIndexStatus.FAILED || kept) {
            out.println("Semantic indexing skipped: previous embeddings were preserved.");
            return failed || retryEmbeddings || partialFails ? 1 : 0;
        }
        int semanticFailures = 0;
        int chunks = 0;
        int reused = 0;
        int generated = 0;
        for (IndexedProject project : result.getProjects()) {
            if (project.getFiles().isEmpty() || project.getStatus() == CodeIndexStatus.FAILED) continue;
            SemanticIndexer.Progress[] latest = {new SemanticIndexer.Progress(0, 0, 0)};
            out.printf("Semantic indexing: %s [%s]%n", project.getName(), project.getRelativePath());
            int embeddingFiles = project.getFiles().size();
            int[] shown = {-1};
            err.printf("Embedding %d files... 0%%%n", embeddingFiles);
            err.flush();
            try {
                Path relative = Path.of(project.getRelativePath());
                if (relative.isAbsolute() || !root.resolve(relative).normalize().startsWith(root)) {
                    throw new IOException("Project path is outside the scan root.");
                }
                SemanticIndexer.Progress summary = semanticIndexer.get().index(
                    root.resolve(relative).normalize(), project.getId(), update -> {
                        latest[0] = update;
                        int percent = update.chunks() == 0 ? 100
                            : (update.reused() + update.generated()) * 100 / update.chunks();
                        if (percent / 10 > Math.max(shown[0], 0) / 10) {
                            shown[0] = percent;
                            err.printf("Embedding %d files... %d%%%n", embeddingFiles, percent);
                            err.flush();
                        }
                    });
                latest[0] = summary;
            } catch (IOException | InferenceException | IllegalArgumentException | SecurityException e) {
                if (Thread.currentThread().isInterrupted()) {
                    err.println("Semantic indexing interrupted; previous embeddings were preserved.");
                    return 130;
                }
                semanticFailures++;
                err.printf("Semantic indexing skipped for %s: %s%n", project.getName(), e.getMessage());
                err.println("The lexical index remains available. Retry with index --retry-embeddings <directory>.");
                if (e instanceof InferenceException inference) err.println(SetupHint.embedding(inference));
                err.flush();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                err.println("Semantic indexing interrupted; previous embeddings were preserved.");
                return 130;
            }
            chunks += latest[0].chunks();
            reused += latest[0].reused();
            generated += latest[0].generated();
        }
        out.printf("Semantic summary: chunks=%d reused=%d generated=%d failures=%d%n",
            chunks, reused, generated, semanticFailures);
        return failed || (retryEmbeddings && semanticFailures > 0)
            || result.getStatus() == CodeIndexStatus.PARTIAL && partialFails ? 1 : 0;
    }

    private static long countIssues(CodeIndexResult result, CodeIndexIssue.Code code) {
        return result.getIssues().stream().filter(issue -> issue.getCode() == code)
            .map(issue -> String.valueOf(issue.getRelatedProjectId()) + "\0" + issue.getRelativePath())
            .distinct().count();
    }
}