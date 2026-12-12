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
            others(directory, prefix, commands);
            if (commands.isEmpty()) continue;
            found = true;
            text.append('\n').append(module.isEmpty() ? "In the folder itself:" : "In " + module + " (cd " + module + "):");
            commands.forEach(command -> text.append("\n  ").append(command));
        }
        return found ? text.toString() : "How to run this is unknown: no build manifest or start script was "
            + "found in " + folder.toAbsolutePath().normalize() + ".";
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
        boolean section = false;
        List<String> project = lines(directory, "pyproject.toml");
        for (int i = 0; i < project.size(); i++) {
            String line = project.get(i).strip();
            if (line.startsWith("[")) section = line.matches("\\[(project|tool\\.poetry)\\.scripts]");
            Matcher script = Pattern.compile("^([\\w.-]+)\\s*=\\s*[\"'][\\w.]+:\\w+[\"']").matcher(line);
            if (section && script.find()) {
                commands.add(script.group(1) + "  (installed command)  " + cite(prefix + "pyproject.toml", i + 1));
            }
        }
        if (!Files.isDirectory(directory)) return;
        List<Path> scripts;
        try (var entries = Files.list(directory)) {
            scripts = entries.filter(path -> path.toString().endsWith(".py")
                && !path.getFileName().toString().matches("(test_.*|.*_test|conftest)\\.py")).sorted().limit(200).toList();
        }
        for (Path script : scripts) {
            String name = script.getFileName().toString();
            List<String> lines = lines(directory, name);
            // Flask(__name__) comes before the start guard, so both words are needed on one line.
            int main = 0;
            for (int i = 0; i < lines.size() && main == 0; i++) {
                if (lines.get(i).contains("__name__") && lines.get(i).contains("__main__")) main = i + 1;
            }
            if (name.equals("manage.py") && lineWith(lines, "django") > 0) {
                commands.add("python manage.py runserver  " + cite(prefix + name, lineWith(lines, "django")));
            } else if (lineWith(lines, "= FastAPI(") > 0
                && lines(directory, "requirements.txt").stream().anyMatch(line -> line.startsWith("uvicorn"))) {
                String app = lines.get(lineWith(lines, "= FastAPI(") - 1).split("=")[0].strip();
                commands.add("uvicorn " + name.replace(".py", "") + ":" + app + "  " + cite(prefix + name,
                    lineWith(lines, "= FastAPI(")));
            } else if (main > 0) {
                commands.add("python " + name + "  " + cite(prefix + name, main));
            }
        }
        // A web app kept in a package is served by name, not run as a script.
        List<String> packaged = lines(directory.resolve("app"), "main.py");
        int served = lineWith(packaged, "= FastAPI(");
        if (served > 0 && lines(directory, "requirements.txt").stream().anyMatch(line -> line.startsWith("uvicorn"))) {
            commands.add("uvicorn app.main:" + packaged.get(served - 1).split("=")[0].strip() + "  "
                + cite(prefix + "app/main.py", served));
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

    /** .NET, PHP, Ruby, Dart, CMake and Make, each only when its file is there. */
    private static void others(Path directory, String prefix, List<String> commands) throws IOException {
        if (Files.isDirectory(directory)) {
            try (var entries = Files.list(directory)) {
                Path project = entries.filter(path -> path.toString().endsWith(".csproj")).sorted().findFirst()
                    .orElse(null);
                if (project != null) {
                    String name = project.getFileName().toString();
                    List<String> lines = lines(directory, name);
                    commands.add("dotnet build  " + cite(prefix + name, 1));
                    int runs = Math.max(lineWith(lines, "<OutputType>Exe"), lineWith(lines, "Microsoft.NET.Sdk.Web"));
                    if (runs > 0) commands.add("dotnet run  " + cite(prefix + name, runs));
                }
            }
        }
        if (!lines(directory, "composer.json").isEmpty()) {
            commands.add("composer install  " + cite(prefix + "composer.json", 1));
            if (!lines(directory, "artisan").isEmpty()) commands.add("php artisan serve  " + cite(prefix + "artisan", 1));
        }
        if (!lines(directory, "Gemfile").isEmpty()) {
            commands.add("bundle install  " + cite(prefix + "Gemfile", 1));
            if (!lines(directory.resolve("config"), "application.rb").isEmpty()) {
                commands.add("bin/rails server  " + cite(prefix + "config/application.rb", 1));
            }
        }
        List<String> pubspec = lines(directory, "pubspec.yaml");
        if (!pubspec.isEmpty()) {
            int flutter = lineWith(pubspec, "flutter:");
            String tool = flutter > 0 ? "flutter" : "dart";
            commands.add(tool + " pub get  " + cite(prefix + "pubspec.yaml", 1));
            if (flutter > 0) commands.add("flutter run  " + cite(prefix + "pubspec.yaml", flutter));
        }
        if (!lines(directory, "CMakeLists.txt").isEmpty()) {
            commands.add("cmake -S . -B build  " + cite(prefix + "CMakeLists.txt", 1));
            commands.add("cmake --build build  " + cite(prefix + "CMakeLists.txt", 1));
        } else if (!lines(directory, "Makefile").isEmpty()) {
            commands.add("make  " + cite(prefix + "Makefile", 1));
        }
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
