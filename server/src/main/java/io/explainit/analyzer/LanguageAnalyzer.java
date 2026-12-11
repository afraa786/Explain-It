package io.explainit.analyzer;

import io.explainit.dto.LanguageAnalysisResult;
import io.explainit.util.ProjectAnalysisContext;
import java.nio.file.Path;
import java.util.*;

/**
 * Detects programming languages based on file extensions.
 * Note: Framework detection is handled by FrameworkAnalyzer which is more comprehensive.
 */
public class LanguageAnalyzer implements IProjectAnalyzer {
    
    private static final Map<String, String> EXTENSION_TO_LANGUAGE = Map.ofEntries(
        Map.entry("java", "Java"),
        Map.entry("kt", "Kotlin"),
        Map.entry("py", "Python"),
        Map.entry("js", "JavaScript"),
        Map.entry("ts", "TypeScript"),
        Map.entry("go", "Go"),
        Map.entry("rs", "Rust"),
        Map.entry("cs", "C#"),
        Map.entry("rb", "Ruby"),
        Map.entry("php", "PHP")
    );
    
    @Override
    public LanguageAnalysisResult analyze(Path projectRoot) throws Exception {
        return analyze(ProjectAnalysisContext.scan(projectRoot));
    }

    @Override
    public LanguageAnalysisResult analyze(ProjectAnalysisContext context) {
        LanguageAnalysisResult result = new LanguageAnalysisResult();
        
        Set<String> extensions = context.getAllFileExtensions();
        Set<String> languages = new LinkedHashSet<>();
        
        for (String ext : extensions) {
            if (EXTENSION_TO_LANGUAGE.containsKey(ext)) {
                languages.add(EXTENSION_TO_LANGUAGE.get(ext));
            }
        }
        
        result.setLanguages(new ArrayList<>(languages));
        result.setSuccess(true);
        return result;
    }
}
