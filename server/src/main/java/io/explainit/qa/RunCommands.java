package io.explainit.qa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

/** Commands to install, run, test and build, each taken from a manifest or a start file and cited. */
public final class RunCommands {
    private static final long MAX_BYTES = 1024 * 1024;
    private static final Pattern ASKED = Pattern.compile("(?i)^\\s*how\\s+(?:(?:do|can|should|would)\\s+(?:i|we|you)|to)"
        + "\\s+(?<verb>run|start|launch|test|build|install)\\b.{0,40}$");

    private RunCommands() { }

    public static boolean asks(String question) {
        return question != null && ASKED.matcher(question).matches();
    }

    /** The commands for every module of the folder; says so plainly when none can be read. */
    public static String of(Path folder) throws IOException {
        StringBuilder text = new StringBuilder("Commands, read from the project files:");
        boolean found = false;
        for (String module : ProjectModules.find(folder)) {
            Path directory = module.isEmpty() ? folder : folder.resolve(module);
            String prefix = module.isEmpty() ? "" : module + "/";
            List<String> commands = new ArrayList<>();
            node(directory, prefix, commands);
            maven(directory, prefix, commands);
            gradle(directory, prefix, commands);
            python(directory, prefix, commands);
            go(directory, prefix, commands);
            cargo(directory, prefix, commands);
            if (commands.isEmpty()) continue;
            found = true;
            text.append('\n').append(module.isEmpty() ? "In the folder itself:" : "In " + module + " (cd " + module + "):");
            commands.forEach(command -> text.append("\n  ").append(command));
        }
        return found ? text.toString() : "How to run this is unknown: no manifest (package.json, pom.xml, "
            + "build.gradle, requirements.txt, pyproject.toml, go.mod, Cargo.toml) or Python start file was found in "
            + folder.toAbsolutePath().normalize() + ".";
    }

    private static void node(Path directory, String prefix, List<String> commands) throws IOException {
        List<String> lines = lines(directory, "package.json");
        if (lines.isEmpty()) return;
        String file = prefix + "package.json";
        String tool = Files.isRegularFile(directory.resolve("pnpm-lock.yaml")) ? "pnpm"
            : Files.isRegularFile(directory.resolve("yarn.lock")) ? "yarn" : "npm";
        commands.add(tool + " install  " + cite(file, 1));
        try {
            var root = new ObjectMapper().readTree(String.join("\n", lines));
            for (var script : root.path("scripts").properties()) {
                // npm runs these by itself; nobody types them.
                if (script.getKey().matches("preinstall|install|postinstall|prepublish|prepublishOnly|prepack|postpack|prepare")) {
                    continue;
                }
                commands.add(tool + " run " + script.getKey() + "  ->  " + clean(script.getValue().asString(""))
                    + "  " + cite(file, keyLine(lines, "scripts", script.getKey())));
            }
            var bin = root.path("bin");
            if (bin.isString()) {
                commands.add("node " + clean(bin.asString()) + "  " + cite(file, lineWith(lines, "\"bin\"")));
            } else {
                for (var entry : bin.properties()) {
                    commands.add("node " + clean(entry.getValue().asString("")) + "  (the " + entry.getKey()
                        + " command)  " + cite(file, keyLine(lines, "bin", entry.getKey())));
                }
            }
        } catch (tools.jackson.core.JacksonException e) {
            commands.add("Scripts are unknown: package.json is not valid JSON.  " + cite(file, 1));
        }
    }

    private static void maven(Path directory, String prefix, List<String> commands) throws IOException {
        List<String> lines = lines(directory, "pom.xml");
        if (lines.isEmpty()) return;
        String file = prefix + "pom.xml";
        String tool = Files.isRegularFile(directory.resolve("mvnw.cmd")) ? "mvnw.cmd" : "mvn";
        commands.add(tool + " package  " + cite(file, 1));
        commands.add(tool + " test  " + cite(file, 1));
        int plugin = lineWith(lines, "<artifactId>spring-boot-maven-plugin</artifactId>");
        if (plugin == 0) return;
        commands.add(tool + " spring-boot:run  " + cite(file, plugin));
        // The project's own coordinates are the ones outside the parent and dependency blocks.
        String artifact = null;
        String version = null;
        int artifactLine = 0;
        boolean nested = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.matches("<(parent|dependencies|build|dependencyManagement|profiles)>.*")) nested = true;
            if (line.matches("</(parent|dependencies|build|dependencyManagement|profiles)>.*")) nested = false;
            if (nested) continue;
            Matcher value = Pattern.compile("^<(artifactId|version)>([\\w.-]+)</\\1>").matcher(line);
            if (!value.find()) continue;
            if (value.group(1).equals("artifactId")) {
                artifact = value.group(2);
                artifactLine = i + 1;
            } else {
                version = value.group(2);
            }
        }
        if (artifact != null && version != null) {
            commands.add("java -jar target/" + artifact + "-" + version + ".jar  (after package)  "
                + cite(file, artifactLine));
        }
    }

    private static void gradle(Path directory, String prefix, List<String> commands) throws IOException {
        for (String name : List.of("build.gradle", "build.gradle.kts")) {
            List<String> lines = lines(directory, name);
            if (lines.isEmpty()) continue;
            String tool = Files.isRegularFile(directory.resolve("gradlew.bat")) ? "gradlew.bat" : "gradle";
            commands.add(tool + " build  " + cite(prefix + name, 1));
            commands.add(tool + " test  " + cite(prefix + name, 1));
            int boot = lineWith(lines, "org.springframework.boot");
            int application = lineWith(lines, "application");
            if (boot > 0) commands.add(tool + " bootRun  " + cite(prefix + name, boot));
            else if (application > 0) commands.add(tool + " run  " + cite(prefix + name, application));
            return;
        }
    }

    private static void python(Path directory, String prefix, List<String> commands) throws IOException {
        if (!lines(directory, "requirements.txt").isEmpty()) {
            commands.add("pip install -r requirements.txt  " + cite(prefix + "requirements.txt", 1));
        } else if (!lines(directory, "pyproject.toml").isEmpty()) {
            commands.add("pip install .  " + cite(prefix + "pyproject.toml", 1));
        }
        if (!Files.isDirectory(directory)) return;
        List<Path> scripts;
        try (var entries = Files.list(directory)) {
            scripts = entries.filter(path -> path.toString().endsWith(".py")).sorted().limit(200).toList();
        }
        for (Path script : scripts) {
            String name = script.getFileName().toString();
            List<String> lines = lines(directory, name);
            int main = lineWith(lines, "__name__");
            if (main > 0 && lines.get(main - 1).contains("__main__")) {
                commands.add("python " + name + "  " + cite(prefix + name, main));
            }
        }
    }

    private static void go(Path directory, String prefix, List<String> commands) throws IOException {
        if (lines(directory, "go.mod").isEmpty()) return;
        commands.add("go build ./...  " + cite(prefix + "go.mod", 1));
        commands.add("go test ./...  " + cite(prefix + "go.mod", 1));
        int main = lineWith(lines(directory, "main.go"), "func main(");
        if (main > 0) commands.add("go run .  " + cite(prefix + "main.go", main));
    }

    private static void cargo(Path directory, String prefix, List<String> commands) throws IOException {
        if (lines(directory, "Cargo.toml").isEmpty()) return;
        commands.add("cargo build  " + cite(prefix + "Cargo.toml", 1));
        commands.add("cargo test  " + cite(prefix + "Cargo.toml", 1));
        int main = lineWith(lines(directory.resolve("src"), "main.rs"), "fn main(");
        if (main > 0) commands.add("cargo run  " + cite(prefix + "src/main.rs", main));
    }

    private static List<String> lines(Path directory, String name) throws IOException {
        Path file = directory.resolve(name);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return List.of();
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList();
    }

    /** 1-based line of the first occurrence, or 0. */
    private static int lineWith(List<String> lines, String text) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(text)) return i + 1;
        }
        return 0;
    }

    private static int keyLine(List<String> lines, String section, String key) {
        String wanted = "\"" + key.toLowerCase(Locale.ROOT) + "\"";
        for (int i = Math.max(0, lineWith(lines, "\"" + section + "\"") - 1); i < lines.size(); i++) {
            if (lines.get(i).toLowerCase(Locale.ROOT).contains(wanted)) return i + 1;
        }
        return 1;
    }

    private static String clean(String value) {
        String result = value.replaceAll("\\p{Cntrl}", " ").strip();
        return result.length() <= 120 ? result : result.substring(0, 120) + "...";
    }

    private static String cite(String path, int line) {
        int at = Math.max(1, line);
        return "[" + path + ":" + at + "-" + at + "]";
    }
}
