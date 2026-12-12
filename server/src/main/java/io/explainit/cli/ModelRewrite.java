package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks the local model to say the facts in plain sentences. The result is optional and is never
 * presented as verified: it is dropped whole if it names anything the facts do not.
 */
final class ModelRewrite {
    static final String HEADING = "Plain-language summary by the model (not verified; the facts above are):";
    private static final int MAX_FACT_BYTES = 3800;
    private static final String SYSTEM = """
        Rewrite the facts as 3 to 5 short plain sentences for a developer. Use only what the facts
        say. Name no language, framework, technology or class that the facts do not name. No lists,
        no headings, no file paths, no line numbers.""";
    private static final Pattern NAME = Pattern.compile(
        "(?<![\\w$])(?:[A-Z][\\w$]*|[a-z][\\w$]*[A-Z][\\w$]*)(?![\\w$])");
    private static final Pattern TECHNOLOGY = Pattern.compile("(?i)(?<![\\w$])(java|javascript|typescript|python"
        + "|kotlin|golang|rust|ruby|php|react|vue|angular|svelte|astro|spring|django|flask|express|node|nodejs|maven"
        + "|gradle|npm|docker|kubernetes|sqlite|mysql|postgres|postgresql|mongodb|redis|ollama|openai|picocli|vite"
        + "|tailwind|aws|azure|graphql|kafka)(?![\\w$])");
    private static final java.util.Set<String> PLAIN = java.util.Set.of("The", "This", "These", "That", "It", "Its",
        "In", "For", "From", "When", "If", "As", "A", "An", "There", "Each", "Also", "Then", "Finally", "First",
        "Second", "Next", "Together", "To", "They", "Here", "Other", "Another", "Both", "After", "Before",
        "Users", "Code", "Project", "Overall", "Additionally", "Several", "Some", "One", "Two", "Main", "Core");

    private ModelRewrite() { }

    /** The sentences, or null if the model is unavailable, too slow or adds something of its own. */
    static String of(String facts, LocalInference model, String name) throws InterruptedException {
        byte[] bytes = facts.getBytes(StandardCharsets.UTF_8);
        String shortened = bytes.length <= MAX_FACT_BYTES ? facts
            : facts.substring(0, Math.min(facts.length(), MAX_FACT_BYTES * facts.length() / bytes.length));
        try {
            return accept(model.complete(name, List.of(new LocalInference.Message(LocalInference.Role.SYSTEM, SYSTEM),
                new LocalInference.Message(LocalInference.Role.USER, shortened))), facts);
        } catch (InferenceException | IllegalArgumentException e) {
            return null;
        }
    }

    static String accept(String reply, String facts) {
        if (reply == null) return null;
        String text = reply.replaceAll("\\p{Cntrl}+", " ").strip();
        if (text.isEmpty() || text.length() > 1200) return null;
        List<String> sentences = List.of(text.split("(?<=[.!?])\\s+"));
        if (sentences.size() > 5 || !text.matches(".*[.!?]$")) return null;
        String known = facts.toLowerCase(Locale.ROOT);
        Matcher technology = TECHNOLOGY.matcher(text);
        while (technology.find()) {
            if (!Pattern.compile("(?<![a-z])" + technology.group().toLowerCase(Locale.ROOT) + "(?![a-z])")
                .matcher(known).find()) return null;
        }
        Matcher names = NAME.matcher(text);
        while (names.find()) {
            if (!PLAIN.contains(names.group()) && !known.contains(names.group().toLowerCase(Locale.ROOT))) return null;
        }
        return String.join("\n", sentences);
    }
}
