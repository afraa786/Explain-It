package io.explainit.indexing.parser;

import io.explainit.indexing.IndexedLanguage;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

public final class SourceParserFactory {

    public enum FileType { SOURCE, METADATA, BINARY, UNSUPPORTED, UNKNOWN }

    public record Classification(FileType type, IndexedLanguage language) { }

    private static final Map<String, IndexedLanguage> SOURCE_EXTENSIONS = Map.ofEntries(
        Map.entry("java", IndexedLanguage.JAVA),
        Map.entry("js", IndexedLanguage.JAVASCRIPT), Map.entry("jsx", IndexedLanguage.JAVASCRIPT),
        Map.entry("mjs", IndexedLanguage.JAVASCRIPT), Map.entry("cjs", IndexedLanguage.JAVASCRIPT),
        Map.entry("ts", IndexedLanguage.TYPESCRIPT), Map.entry("tsx", IndexedLanguage.TYPESCRIPT),
        Map.entry("py", IndexedLanguage.PYTHON), Map.entry("go", IndexedLanguage.GO),
        Map.entry("kt", IndexedLanguage.KOTLIN), Map.entry("kts", IndexedLanguage.KOTLIN),
        Map.entry("cs", IndexedLanguage.CSHARP));
    private static final Map<IndexedLanguage, Supplier<SourceIndexParser>> PARSERS = Map.of(
        IndexedLanguage.JAVA, JavaSourceParser::new,
        IndexedLanguage.JAVASCRIPT, () -> new JavaScriptTypeScriptSourceParser(IndexedLanguage.JAVASCRIPT),
        IndexedLanguage.TYPESCRIPT, () -> new JavaScriptTypeScriptSourceParser(IndexedLanguage.TYPESCRIPT),
        IndexedLanguage.PYTHON, PythonSourceParser::new,
        IndexedLanguage.GO, GoSourceParser::new,
        IndexedLanguage.KOTLIN, KotlinSourceParser::new,
        IndexedLanguage.CSHARP, CSharpSourceParser::new);
    private static final Set<String> METADATA_NAMES = Set.of(
        "pom.xml", "package.json", "pyproject.toml", "setup.cfg", "pipfile",
        "requirements.txt", "go.mod", "gemfile", "composer.json", "mix.exs",
        "pubspec.yaml", "build.gradle", "build.gradle.kts", "settings.gradle",
        "settings.gradle.kts", "cargo.toml", "pnpm-workspace.yaml", "readme.md",
        "license", "dockerfile");
    private static final Set<String> METADATA_EXTENSIONS = Set.of(
        "xml", "json", "toml", "yaml", "yml", "ini", "cfg", "properties",
        "lock", "md", "txt", "sln", "csproj", "gradle");
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
        "png", "jpg", "jpeg", "webp", "avif", "gif", "ico", "bmp", "tif", "tiff",
        "woff", "woff2", "ttf", "otf", "eot", "mp4", "webm", "mp3", "wav", "ogg",
        "mov", "avi", "flac", "pdf", "zip", "jar", "war", "gz", "7z", "rar", "tar",
        "exe", "dll", "so", "dylib", "class", "wasm", "sqlite", "db");
    private static final Set<String> UNSUPPORTED_EXTENSIONS = Set.of(
        "c", "h", "cc", "cpp", "cxx", "hpp", "hxx", "rs", "php",
        "html", "htm", "css", "vue", "svelte", "astro", "svg", "mdoc");

    private SourceParserFactory() {
    }

    public static Classification classify(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String extension = dot >= 0 ? name.substring(dot + 1) : "";
        if (METADATA_NAMES.contains(name) || METADATA_EXTENSIONS.contains(extension)) {
            return new Classification(FileType.METADATA, IndexedLanguage.UNKNOWN);
        }
        if (BINARY_EXTENSIONS.contains(extension)) {
            return new Classification(FileType.BINARY, IndexedLanguage.UNKNOWN);
        }
        IndexedLanguage language = SOURCE_EXTENSIONS.get(extension);
        if (language != null) {
            return new Classification(FileType.SOURCE, language);
        }
        return new Classification(UNSUPPORTED_EXTENSIONS.contains(extension)
            ? FileType.UNSUPPORTED : FileType.UNKNOWN, IndexedLanguage.UNKNOWN);
    }

    public static ParsedSource parse(
        IndexedLanguage language,
        String content,
        String relativePath
    ) {
        Supplier<SourceIndexParser> parser = PARSERS.get(language);
        if (parser == null) throw new IllegalArgumentException("Unsupported source language.");
        return parser.get().parse(content, relativePath);
    }
}
