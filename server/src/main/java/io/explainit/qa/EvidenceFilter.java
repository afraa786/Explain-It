package io.explainit.qa;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Files that say little about how a project is put together. */
final class EvidenceFilter {
    private static final Set<String> DIRECTORIES = Set.of("node_modules", "target", "build", "dist", "out",
        "coverage", "generated", "generated-sources", "vendor", "__pycache__");
    private static final Set<String> FILES = Set.of("package-lock.json", "yarn.lock", "pnpm-lock.yaml",
        "poetry.lock", "cargo.lock", "gemfile.lock", "composer.lock", "go.sum",
        "mvnw", "mvnw.cmd", "gradlew", "gradlew.bat");
    private static final Pattern MINIFIED_OR_GENERATED = Pattern.compile(".*(\\.min\\.(js|css)|\\.generated\\..*|\\.d\\.ts)");
    private static final Pattern TEST_FILE = Pattern.compile(
        "(.*(Test|Tests|IT)\\.(java|kt|cs))|(.*[._](test|spec)\\.[A-Za-z]+)|(test_.*\\.py)");
    private static final Pattern BROAD = Pattern.compile("(?i)\\b(?:architecture|overview|structure|high[- ]level)\\b"
        + "|\\bhow\\s+does\\s+.{1,60}\\bwork\\b"
        + "|\\bwhat\\s+does\\s+(?:this|the|my)\\s+(?:project|codebase|repo|repository|app)\\s+do\\b");
    private static final Pattern ABOUT_TESTS = Pattern.compile("(?i)\\btest(?:s|ed|ing)?\\b");

    private EvidenceFilter() { }

    /** True for questions about the shape of a project instead of one particular thing in it. */
    static boolean isBroad(String question) {
        return BROAD.matcher(question).find();
    }

    static boolean excluded(String path, String question) {
        String[] parts = path.split("/");
        boolean tests = ABOUT_TESTS.matcher(question).find();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].toLowerCase(Locale.ROOT);
            if (part.startsWith(".") || i < parts.length - 1 && DIRECTORIES.contains(part)) return true;
            if (!tests && i < parts.length - 1 && (part.equals("test") || part.equals("tests")
                || part.equals("__tests__"))) return true;
        }
        String name = parts[parts.length - 1];
        String lower = name.toLowerCase(Locale.ROOT);
        return FILES.contains(lower) || MINIFIED_OR_GENERATED.matcher(lower).matches()
            || !tests && TEST_FILE.matcher(name).matches();
    }
}
