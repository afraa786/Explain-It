package io.explainit.cli;

import io.explainit.indexing.CodeIndexIssue;
import io.explainit.indexing.CodeIndexResult;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.IndexedProject;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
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

    public IndexCommand() {
        this(new CodeIndexService());
    }

    IndexCommand(CodeIndexService service) {
        this.service = service;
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
        out.printf("Indexing: %s%n", root);
        CodeIndexResult result = service.index(root);
        out.printf("Index status: %s%n", result.getStatus());
        int files = 0;
        int symbols = 0;
        for (IndexedProject project : result.getProjects()) {
            files += project.getFiles().size();
            symbols += project.getSymbols().size();
            out.printf("- %s [%s] - %s (files=%d symbols=%d)%n",
                project.getName(), project.getRelativePath(), project.getStatus(),
                project.getFiles().size(), project.getSymbols().size());
        }
        long skipped = result.getIssues().stream().filter(issue ->
            issue.getCode() == CodeIndexIssue.Code.SENSITIVE_FILE_SKIPPED
                || issue.getCode() == CodeIndexIssue.Code.UNSUPPORTED_FILE
                || issue.getCode() == CodeIndexIssue.Code.FILE_UNREADABLE
                || issue.getCode() == CodeIndexIssue.Code.SYMBOLIC_LINK_SKIPPED
                || issue.getCode() == CodeIndexIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED
                || issue.getCode() == CodeIndexIssue.Code.OUTSIDE_ROOT).count();
        out.printf("Projects=%d files=%d symbols=%d new=%d changed=%d unchanged=%d deleted=%d skipped reports=%d%n",
            result.getProjects().size(), files, symbols, result.getNewFiles().size(),
            result.getChangedFiles().size(), result.getUnchangedFiles().size(),
            result.getDeletedFiles().size(), skipped);
        for (CodeIndexIssue issue : result.getIssues()) {
            out.printf("  [%s] %s: %s%n", issue.getCode(), issue.getRelativePath(), issue.getMessage());
        }
        if (result.getStatus() == CodeIndexStatus.PARTIAL) {
            out.println("Partial results were not saved over the last complete index.");
        }
        return result.getStatus() == CodeIndexStatus.FAILED
            || result.getProjects().stream().anyMatch(project -> project.getStatus() == CodeIndexStatus.FAILED)
            ? 1 : 0;
    }
}
