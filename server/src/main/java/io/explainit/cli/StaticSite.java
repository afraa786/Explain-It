package io.explainit.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A folder of web pages with nothing to build: a page saved from a browser, or a hand-written static
 * site. It is described by what its pages are titled, never by their file names.
 */
final class StaticSite {
    /** @param line the line of the title or first heading */
    record Page(String path, String title, String heading, int line) { }

    record Site(List<Page> pages, boolean saved, List<String> styles, List<String> scripts) { }

    private static final Pattern PAGE = Pattern.compile("(?i).*\\.x?html?");
    /** Any of these means there is a program here, not just pages. */
    private static final Pattern PROGRAM = Pattern.compile("(?i).*\\.(java|kt|py|go|rs|cs|rb|c|cpp|dart|swift|ts|tsx|jsx"
        + "|vue|svelte|astro|php|sh|ipynb)");
    private static final Pattern MANIFEST = Pattern.compile("package\\.json|pom\\.xml|build\\.gradle(\\.kts)?"
        + "|requirements\\.txt|pyproject\\.toml|setup\\.py|Pipfile|go\\.mod|Cargo\\.toml|composer\\.json|Gemfile"
        + "|pubspec\\.yaml|CMakeLists\\.txt|Makefile|manifest\\.json|.*\\.(csproj|sln)");
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern HEADING = Pattern.compile("(?is)<h1[^>]*>(.*?)</h1>");
    private static final int READ = 512 * 1024;
    private static final int MAX_ENTRIES = 3000;

    private StaticSite() { }

    /** The site in this folder, or null when the folder is something else. */
    static Site of(Path root) throws IOException {
        if (!Files.isDirectory(root)) return null;
        List<String> pages = new ArrayList<>();
        List<String> styles = new ArrayList<>();
        List<String> scripts = new ArrayList<>();
        boolean[] saved = {false};
        boolean[] program = {false};
        int[] seen = {0};
        Files.walkFileTree(root, java.util.Set.of(), 6, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (directory.equals(root)) return FileVisitResult.CONTINUE;
                String name = directory.getFileName().toString();
                if (assets(directory)) {
                    saved[0] = true;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return name.startsWith(".") || name.equals("node_modules") ? FileVisitResult.SKIP_SUBTREE
                    : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String name = file.getFileName().toString();
                String path = root.relativize(file).toString().replace('\\', '/');
                if (MANIFEST.matcher(name).matches() || PROGRAM.matcher(name).matches() && !binary(file)) {
                    program[0] = true;
                } else if (PAGE.matcher(name).matches()) {
                    pages.add(path);
                } else if (name.endsWith(".css")) {
                    styles.add(path);
                } else if (name.matches("(?i).*\\.[cm]?js")) {
                    scripts.add(path);
                    // A script that serves or loads packages belongs to a program.
                    if (head(file).matches("(?s).*(\\brequire\\(|createServer|\\bfrom ['\"][a-z@]).*")) program[0] = true;
                }
                return program[0] || ++seen[0] > MAX_ENTRIES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) {
                return FileVisitResult.CONTINUE;
            }
        });
        if (program[0] || pages.isEmpty()) return null;
        pages.sort(java.util.Comparator.comparing((String path) -> !path.matches("(?i)(.*/)?index\\.x?html?"))
            .thenComparing(path -> path));
        List<Page> described = new ArrayList<>();
        for (String path : pages) described.add(page(root, path));
        return new Site(described, saved[0], styles.stream().sorted().toList(), scripts.stream().sorted().toList());
    }

    /** The folder a browser writes beside a saved page: "name_files" next to "name.html". */
    static boolean assets(Path directory) {
        Path name = directory.getFileName();
        if (name == null || !name.toString().endsWith("_files") || directory.getParent() == null) return false;
        String stem = name.toString().substring(0, name.toString().length() - "_files".length());
        return Files.isRegularFile(directory.getParent().resolve(stem + ".html"))
            || Files.isRegularFile(directory.getParent().resolve(stem + ".htm"));
    }

    private static boolean binary(Path file) throws IOException {
        String start = head(file);
        return start.startsWith("GIF89") || start.indexOf('\0') >= 0;
    }

    private static String head(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "";
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return new String(stream.readNBytes(READ), StandardCharsets.UTF_8);
        }
    }

    private static Page page(Path root, String path) throws IOException {
        String text = head(root.resolve(path));
        Matcher title = TITLE.matcher(text);
        Matcher heading = HEADING.matcher(text);
        boolean titled = title.find();
        boolean headed = heading.find();
        int at = titled ? title.start() : headed ? heading.start() : 0;
        int line = (int) text.substring(0, at).chars().filter(value -> value == '\n').count() + 1;
        return new Page(path, titled ? words(title.group(1)) : "", headed ? words(heading.group(1)) : "", line);
    }

    private static String words(String html) {
        return ProjectParts.clean(html.replace("&amp;", "&").replace("&nbsp;", " ").replace("&#39;", "'")
            .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">"), 90);
    }

    /** What the folder is, and what its pages say they are. */
    static String describe(Site site, String prefix) {
        int count = site.pages().size();
        AnswerLayout layout = new AnswerLayout().text("This looks like " + (site.saved() ? "a web page saved from a browser"
            : "a static web site") + ": " + count + (count == 1 ? " page" : " pages")
            + ", with no build manifest and no program code.");
        Map<String, List<String>> rows = new LinkedHashMap<>();
        for (Page page : site.pages()) {
            String title = page.title().isEmpty() ? "untitled page" : page.title();
            rows.putIfAbsent(title + "|" + page.heading(), List.of(title, page.heading().isEmpty()
                || page.heading().equals(page.title()) ? "" : "\"" + page.heading() + "\"",
                CodeViews.cite(prefix + page.path(), page.line())));
        }
        layout.section("Pages", rows.values().stream().limit(8).toList());
        if (rows.size() > 8) layout.text("  (+" + (rows.size() - 8) + " more)");
        return layout.build();
    }
}
