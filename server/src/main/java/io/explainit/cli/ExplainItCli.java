package io.explainit.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;
import io.explainit.service.ProjectScanService;

import java.io.PrintWriter;
import java.io.Reader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(
    name = "explainit",
    mixinStandardHelpOptions = true,
    version = "explainit 0.1.0",
    description = "Explain-It developer intelligence terminal application."
)
public final class ExplainItCli implements Callable<Integer> {

    @Spec
    private CommandLine.Model.CommandSpec spec;
    private final Reader input;
    private final ReplFactory replFactory;

    @FunctionalInterface
    interface ReplFactory {
        InteractiveRepl create(Reader input, PrintWriter out, PrintWriter err);
    }

    public ExplainItCli() {
        this(new InputStreamReader(System.in), InteractiveRepl::create);
    }

    ExplainItCli(Reader input, ReplFactory replFactory) {
        this.input = input;
        this.replFactory = replFactory;
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    public static int run(String[] args) {
        return run(
            args,
            new PrintWriter(System.out, true),
            new PrintWriter(System.err, true)
        );
    }

    static int run(String[] args, PrintWriter out, PrintWriter err) {
        CommandLine commandLine = commandLine(
            new ProjectScanService(),
            scanCache()
        );
        commandLine.setOut(out);
        commandLine.setErr(err);
        return commandLine.execute(args);
    }

    private static ScanCacheService scanCache() {
        String directory = System.getProperty("explainit.cache.directory");
        return directory == null ? new ScanCacheService() : new ScanCacheService(Path.of(directory));
    }

    static CommandLine commandLine(
        ProjectScanService scanService,
        ScanCacheService cacheService
    ) {
        ExplainItCli root = new ExplainItCli();
        CommandLine commandLine = new CommandLine(root);
        commandLine.addSubcommand(
            "scan",
            new ScanCommand(scanService, cacheService)
        );
        commandLine.addSubcommand(
            "projects",
            new ProjectsCommand(cacheService)
        );
        commandLine.addSubcommand(
            "profile",
            new ProfileCommand(cacheService)
        );
        commandLine.addSubcommand(
            "index",
            new IndexCommand()
        );
        commandLine.addSubcommand(
            "doctor",
            new DoctorCommand()
        );
        commandLine.addSubcommand(
            "ask",
            new AskCommand()
        );
        return commandLine;
    }

    @Override
    public Integer call() {
        return replFactory.create(input, spec.commandLine().getOut(), spec.commandLine().getErr()).run();
    }
}
