package io.explainit.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;
import io.explainit.service.ProjectScanService;

import java.io.PrintWriter;
import java.io.Reader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.Callable;

@Command(
    name = "explainit",
    mixinStandardHelpOptions = true,
    versionProvider = ExplainItCli.VersionProvider.class,
    description = "Explain-It developer intelligence terminal application."
)
public final class ExplainItCli implements Callable<Integer> {

    public static final class VersionProvider implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() throws IOException {
            Properties properties = new Properties();
            try (InputStream input = ExplainItCli.class.getResourceAsStream("version.properties")) {
                if (input == null) throw new IOException("Explain-It version metadata is missing.");
                properties.load(input);
            }
            String version = properties.getProperty("version");
            if (version == null || version.isBlank() || version.contains("@")) {
                throw new IOException("Explain-It version metadata is invalid.");
            }
            return new String[] { "explainit " + version };
        }
    }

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
        // The CLI reports failures itself; library logging would print stack traces to users.
        if (System.getenv("EXPLAINIT_DEBUG") == null
            && org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
                instanceof ch.qos.logback.classic.Logger root) {
            root.setLevel(ch.qos.logback.classic.Level.OFF);
        }
        System.exit(run(args));
    }

    public static int run(String[] args) {
        return run(
            args,
            new PrintWriter(System.out, true),
            new PrintWriter(System.err, true),
            FirstRunTip::show
        );
    }

    static int run(String[] args, PrintWriter out, PrintWriter err) {
        return run(args, out, err, ignored -> { });
    }

    private static int run(String[] args, PrintWriter out, PrintWriter err,
                           java.util.function.Consumer<PrintWriter> tip) {
        CommandLine commandLine = commandLine(
            // Capped like sub-projects; --project-timeout is enforced by the scan itself.
            BoundedScan.service(java.time.Duration.ofDays(1)),
            scanCache()
        );
        ((ScanCommand) commandLine.getSubcommands().get("scan").getCommand()).afterScan(tip);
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
            "setup",
            new SetupCommand()
        );
        commandLine.addSubcommand(
            "ask",
            new AskCommand()
        );
        commandLine.addSubcommand(
            "chat",
            new ChatCommand()
        );
        return commandLine;
    }

    @Override
    public Integer call() {
        return replFactory.create(input, spec.commandLine().getOut(), spec.commandLine().getErr()).run();
    }
}
