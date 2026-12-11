package io.explainit.util;

import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative validation for dependency identifiers and declaration values. */
public final class DependencySafety {
    private static final Pattern IDENTIFIER = Pattern.compile(
        "(?:@[a-zA-Z0-9_.-]+/)?[a-zA-Z0-9][a-zA-Z0-9_.-]{0,79}"
            + "(?::[a-zA-Z0-9][a-zA-Z0-9_.-]{0,79})?");
    private static final Pattern SECRET_WORD = Pattern.compile(
        "(?i)(?:^|[_.:/-])(password|passwd|secret|credential|api[_-]?key|access[_-]?token|auth[_-]?token|token)(?:$|[_.:/-])");
    private static final Pattern TOKEN = Pattern.compile(
        "(?i)(?:gh[pousr]_|github_pat_|sk-|xox[baprs]-)[a-z0-9_-]{8,}|[a-z0-9]{40,}");
    private static final Pattern ASSIGNMENT = Pattern.compile(
        "(?i)(?:^|\\s)[a-z_][a-z0-9_]*\\s*=(?!=)");

    private DependencySafety() {
    }

    public static boolean safeDeclaration(String value) {
        if (value == null || value.length() > 256) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        return !lower.contains("://") && !lower.contains("${") && !lower.contains("$")
            && !lower.contains("\\") && !lower.contains("\n") && !lower.contains("\r")
            && !SECRET_WORD.matcher(value).find() && !TOKEN.matcher(value).find()
            && !ASSIGNMENT.matcher(value).find();
    }

    public static boolean safeIdentifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches() && safeDeclaration(value);
    }

    public static boolean safeVersion(String value) {
        if (value != null && value.matches("\\$\\{[A-Za-z0-9_.-]+\\}")) {
            String property = value.substring(2, value.length() - 1);
            return !property.toLowerCase(Locale.ROOT).startsWith("env.")
                && safeIdentifier(property);
        }
        return safeDeclaration(value);
    }
}
