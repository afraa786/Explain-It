package io.explainit.discovery;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Cheap, bounded search for project roots. It stops at a root and never follows links or junctions. */
public final class ProjectRootFinder {
    public static final int DEFAULT_DEPTH = 4;
    public static final int DEFAULT_PROJECTS = 50;
    private static final int MAX_DIRECTORIES = 20_000;
    public static final Set<String> SKIPPED_NAMES = Set.of("node_modules", "target", "dist", "build", "out",
        "venv", "env", "__pycache__", "coverage", "vendor", "pods", "bin", "obj", "appdata");
    private static final Set<String> MARKERS = Set.of("pom.xml", "build.gradle", "build.gradle.kts",
        "package.json", "requirements.txt", "pyproject.toml", "setup.py", "go.mod", "cargo.toml",
        "composer.json", "gemfile");

    public record Found(List<Path> roots, List<String> notes) { }

    private record Node(Path path, int depth) { }

    private ProjectRootFinder() { }

    public static Found find(Path folder, int maxDepth, int maxProjects) {
        Path root = folder.toAbsolutePath().normalize();
        List<Path> roots = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        ArrayDeque<Node> pending = new ArrayDeque<>(List.of(new Node(root, 0)));
        int visited = 0;
        boolean tooDeep = false;
        while (!pending.isEmpty() && !Thread.currentThread().isInterrupted()) {
            Node node = pending.removeFirst();
            if (++visited > MAX_DIRECTORIES) {
                notes.add("Stopped searching after " + MAX_DIRECTORIES + " directories.");
                break;
            }
            List<Path> children = new ArrayList<>();
            boolean project = false;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(node.path())) {
                for (Path entry : entries) {
                    BasicFileAttributes attributes;
                    try {
                        attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    } catch (IOException e) {
                        continue;
                    }
                    String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (attributes.isRegularFile()) {
                        project |= MARKERS.contains(name) || name.endsWith(".csproj") || name.endsWith(".sln");
                    } else if (attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther()
                        && !name.startsWith(".") && !SKIPPED_NAMES.contains(name)) {
                        children.add(entry);
                    }
                }
            } catch (IOException | SecurityException e) {
                notes.add("Could not read " + root.relativize(node.path()));
                continue;
            }
            if (project) {
                if (roots.size() == maxProjects) {
                    notes.add("Reached --max-projects " + maxProjects + "; more projects were not scanned.");
                    break;
                }
                roots.add(node.path());
            } else if (node.depth() < maxDepth) {
                children.stream().sorted().forEach(child -> pending.add(new Node(child, node.depth() + 1)));
            } else {
                tooDeep |= !children.isEmpty();
            }
        }
        if (tooDeep) notes.add("Folders deeper than --max-depth " + maxDepth + " were not searched.");
        return new Found(roots, notes);
    }
}
