package io.explainit.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;
import io.explainit.service.ProjectScanService;

import java.io.PrintWriter;

@Command(
    name = "explainit",
    mixinStandardHelpOptions = true,
    description = "Explain-It developer intelligence terminal application."
)
public final class ExplainItCli implements Runnable {

    @Spec
    private CommandLine.Model.CommandSpec spec;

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
            new ScanCacheService()
        );
        commandLine.setOut(out);
        commandLine.setErr(err);
        return commandLine.execute(args);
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
        return commandLine;
    }

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }
}
