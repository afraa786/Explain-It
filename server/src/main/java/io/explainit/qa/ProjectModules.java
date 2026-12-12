package io.explainit.qa;

import io.explainit.discovery.ProjectRootFinder;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The folder itself and the nested directories that have their own build manifest. */
public final class ProjectModules {
    private static final Set<String> MANIFESTS = Set.of("package.json", "pom.xml", "build.gradle",
        "build.gradle.kts", "requirements.txt", "pyproject.toml", "go.mod", "cargo.toml", "composer.json", "Gemfile",
        "pubspec.yaml", "CMakeLists.txt");
    private static final int MAX_MODULES = 12;
    private static final int MAX_DEPTH = 3;

    private static final Set<String> PLATFORMS = Set.of("android", "ios", "linux", "macos", "windows", "web");

    private ProjectModules() { }

    /** True for a file in the platform folders Flutter generates beside its pubspec.yaml. */
    public static boolean platformScaffold(Path folder, String path) {
        String[] parts = path.split("/");
        Path at = folder;
        for (int i = 0; i < parts.length - 1; i++) {
            if (PLATFORMS.contains(parts[i]) && Files.isRegularFile(at.resolve("pubspec.yaml"))) return true;
            at = at.resolve(parts[i]);
        }
        return false;
    }

    /** Relative paths using '/', with "" for the folder itself, which is always first. */
    public static List<String> find(Path folder) throws IOException {
        List<String> modules = new ArrayList<>(List.of(""));
        walk(folder, "", 0, modules);
        return modules;
    }

    private static void walk(Path directory, String relative, int depth, List<String> modules) throws IOException {
        if (depth >= MAX_DEPTH || modules.size() >= MAX_MODULES || !Files.isDirectory(directory)) return;
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) && !name.startsWith(".")
                    && !(PLATFORMS.contains(name) && Files.isRegularFile(directory.resolve("pubspec.yaml")))
                    && !ProjectRootFinder.SKIPPED_NAMES.contains(name) && !name.equals("src")) children.add(entry);
            }
        }
        for (Path child : children.stream().sorted().toList()) {
            String path = relative + child.getFileName();
            boolean module = MANIFESTS.stream()
                .anyMatch(name -> Files.isRegularFile(child.resolve(name), LinkOption.NOFOLLOW_LINKS));
            if (module && modules.size() < MAX_MODULES) modules.add(path);
            walk(child, path + "/", depth + 1, modules);
        }
    }
}
