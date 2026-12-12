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
        "build.gradle.kts", "requirements.txt", "pyproject.toml", "go.mod", "cargo.toml");
    private static final int MAX_MODULES = 12;
    private static final int MAX_DEPTH = 3;

    private ProjectModules() { }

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
