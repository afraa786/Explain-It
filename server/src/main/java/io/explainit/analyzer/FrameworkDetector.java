package io.explainit.analyzer;

import io.explainit.dto.DetectionResult;
import io.explainit.dto.FrameworkDetectionResult;
import io.explainit.util.ProjectAnalysisContext;
import io.explainit.util.PomParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Detects frameworks, build systems, and primary language across multiple technology stacks.
 * Works with Java, Python, JavaScript/TypeScript, and more.
 * Returns confidence-scored results for production-grade analysis.
 */
public class FrameworkDetector {
    
    // Language detection
    private static final Map<String, Integer> JAVA_FILE_WEIGHTS = Map.of(
        "java", 3,
        "gradle", 2,
        "maven", 2
    );
    
    private static final Map<String, Integer> PYTHON_FILE_WEIGHTS = Map.of(
        "py", 3,
        "requirements.txt", 2,
        "pyproject.toml", 2,
        "setup.py", 2
    );
    
    private static final Map<String, Integer> JAVASCRIPT_FILE_WEIGHTS = Map.of(
        "js", 2,
        "jsx", 2,
        "package.json", 3,
        "npm", 2
    );
    
    private static final Map<String, Integer> TYPESCRIPT_FILE_WEIGHTS = Map.of(
        "ts", 3,
        "tsx", 3,
        "tsconfig.json", 3
    );
    
    // Framework signatures
    private static final Map<String, FrameworkSignature> JAVA_FRAMEWORKS = Map.ofEntries(
        Map.entry("spring-boot", new FrameworkSignature(
            "Spring Boot",
            Arrays.asList("spring-boot", "spring-boot-starter"),
            Arrays.asList("spring-boot-maven-plugin", "org.springframework.boot")
        )),
        Map.entry("quarkus", new FrameworkSignature(
            "Quarkus",
            Arrays.asList("quarkus-core", "io.quarkus"),
            Arrays.asList("quarkus-maven-plugin")
        )),
        Map.entry("micronaut", new FrameworkSignature(
            "Micronaut",
            Arrays.asList("micronaut-core", "io.micronaut"),
            Arrays.asList("micronaut.version")
        )),
        Map.entry("hibernate", new FrameworkSignature(
            "Hibernate",
            Arrays.asList("hibernate-core", "hibernate-jpa"),
            Arrays.asList()
        )),
        Map.entry("jpa", new FrameworkSignature(
            "JPA",
            Arrays.asList("spring-data-jpa", "javax.persistence", "jakarta.persistence"),
            Arrays.asList()
        ))
    );
    
    private static final Map<String, FrameworkSignature> PYTHON_FRAMEWORKS = Map.ofEntries(
        Map.entry("django", new FrameworkSignature(
            "Django",
            Arrays.asList("django"),
            Arrays.asList("manage.py")
        )),
        Map.entry("flask", new FrameworkSignature(
            "Flask",
            Arrays.asList("flask"),
            Arrays.asList("app.py")
        )),
        Map.entry("fastapi", new FrameworkSignature(
            "FastAPI",
            Arrays.asList("fastapi", "pydantic"),
            Arrays.asList()
        )),
        Map.entry("sqlalchemy", new FrameworkSignature(
            "SQLAlchemy",
            Arrays.asList("sqlalchemy"),
            Arrays.asList()
        )),
        Map.entry("django-orm", new FrameworkSignature(
            "Django ORM",
            Arrays.asList("django"),
            Arrays.asList("models.py")
        ))
    );
    
    private static final Map<String, FrameworkSignature> NODE_FRAMEWORKS = Map.ofEntries(
        Map.entry("express", new FrameworkSignature(
            "Express.js",
            Arrays.asList("express"),
            Arrays.asList()
        )),
        Map.entry("nestjs", new FrameworkSignature(
            "NestJS",
            Arrays.asList("@nestjs/core"),
            Arrays.asList()
        )),
        Map.entry("react", new FrameworkSignature(
            "React",
            Arrays.asList("react"),
            Arrays.asList()
        )),
        Map.entry("nextjs", new FrameworkSignature(
            "Next.js",
            Arrays.asList("next"),
            Arrays.asList()
        )),
        Map.entry("vue", new FrameworkSignature(
            "Vue.js",
            Arrays.asList("vue"),
            Arrays.asList()
        )),
        Map.entry("fastify", new FrameworkSignature(
            "Fastify",
            Arrays.asList("fastify"),
            Arrays.asList()
        )),
        Map.entry("prisma", new FrameworkSignature(
            "Prisma",
            Arrays.asList("@prisma/client"),
            Arrays.asList("prisma.schema")
        )),
        Map.entry("typeorm", new FrameworkSignature(
            "TypeORM",
            Arrays.asList("typeorm"),
            Arrays.asList()
        ))
    );
    
    /**
     * Detects frameworks and build systems in a project.
     * 
     * @param projectRoot The root path of the project
     * @return A FrameworkDetectionResult with confidence scores
     * @throws IOException If an I/O error occurs
     */
    public static FrameworkDetectionResult detect(Path projectRoot) throws IOException {
        return detect(ProjectAnalysisContext.scan(projectRoot));
    }

    public static FrameworkDetectionResult detect(ProjectAnalysisContext context) {
        // Detect languages with weights
        String primaryLanguage = detectPrimaryLanguage(context);
        String languageVersion = detectLanguageVersion(context, primaryLanguage);
        List<String> allLanguages = detectAllLanguages(context);
        
        // Detect frameworks based on primary language
        List<DetectionResult> frameworks = detectFrameworksByLanguage(context, primaryLanguage);
        
        // Detect build system
        DetectionResult buildSystem = detectBuildSystem(context, primaryLanguage);
        
        return new FrameworkDetectionResult(primaryLanguage, languageVersion, frameworks, buildSystem, allLanguages);
    }
    
    private static String detectPrimaryLanguage(ProjectAnalysisContext context) {
        Map<String, Integer> scores = new HashMap<>();
        
        scores.put("Java", scoreLanguage(context, JAVA_FILE_WEIGHTS));
        scores.put("Python", scoreLanguage(context, PYTHON_FILE_WEIGHTS));
        scores.put("TypeScript", scoreLanguage(context, TYPESCRIPT_FILE_WEIGHTS));
        scores.put("JavaScript", scoreLanguage(context, JAVASCRIPT_FILE_WEIGHTS));
        
        return scores.entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(Map.Entry::getKey)
            .orElse("Unknown");
    }
    
    private static int scoreLanguage(ProjectAnalysisContext context, Map<String, Integer> weights) {
        int score = 0;
        Set<String> extensions = context.getAllFileExtensions();
        
        for (Map.Entry<String, Integer> entry : weights.entrySet()) {
            if (extensions.contains(entry.getKey())) {
                score += entry.getValue();
            }
        }
        
        // Check for specific config files
        for (String ext : extensions) {
            if (weights.containsKey(ext)) {
                score += weights.get(ext);
            }
        }
        
        return score;
    }
    
    private static String detectLanguageVersion(ProjectAnalysisContext context, String primaryLanguage) {
        switch (primaryLanguage) {
            case "Java":
                return detectJavaVersion(context);
            case "Python":
                return detectPythonVersion(context);
            case "JavaScript":
            case "TypeScript":
                return detectNodeVersion(context);
            default:
                return "Unknown";
        }
    }
    
    private static String detectJavaVersion(ProjectAnalysisContext context) {
        // Check pom.xml
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            String pomContent = context.readFileAsString(pomPath.get());
            Pattern versionPattern = Pattern.compile("<java\\.version>([^<]+)</java\\.version>");
            var matcher = versionPattern.matcher(pomContent);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        
        // Check gradle
        Optional<Path> gradlePath = context.findFile("build.gradle");
        if (gradlePath.isPresent()) {
            String gradleContent = context.readFileAsString(gradlePath.get());
            Pattern versionPattern = Pattern.compile("sourceCompatibility = '([^']+)'|sourceCompatibility = \"([^\"]+)\"");
            var matcher = versionPattern.matcher(gradleContent);
            if (matcher.find()) {
                return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            }
        }
        
        return "Unknown";
    }
    
    private static String detectPythonVersion(ProjectAnalysisContext context) {
        // Check pyproject.toml
        Optional<Path> pyprojectPath = context.findFile("pyproject.toml");
        if (pyprojectPath.isPresent()) {
            String content = context.readFileAsString(pyprojectPath.get());
            Pattern versionPattern = Pattern.compile("python\\s*=\\s*\"([^\"]+)\"");
            var matcher = versionPattern.matcher(content);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        
        // Check .python-version file
        Optional<Path> pythonVersionPath = context.findFile(".python-version");
        if (pythonVersionPath.isPresent()) {
            String version = context.readFileAsString(pythonVersionPath.get()).trim();
            return version.split("\n")[0]; // First line
        }
        
        return "Unknown";
    }
    
    private static String detectNodeVersion(ProjectAnalysisContext context) {
        Optional<Path> packageJsonPath = context.findFile("package.json");
        if (packageJsonPath.isPresent()) {
            String content = context.readFileAsString(packageJsonPath.get());
            Pattern versionPattern = Pattern.compile("\"engines\"\\s*:\\s*\\{\\s*\"node\"\\s*:\\s*\"([^\"]+)\"");
            var matcher = versionPattern.matcher(content);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        
        // Check .nvmrc file
        Optional<Path> nvmrcPath = context.findFile(".nvmrc");
        if (nvmrcPath.isPresent()) {
            String version = context.readFileAsString(nvmrcPath.get()).trim();
            return version.split("\n")[0];
        }
        
        return "Unknown";
    }
    
    private static List<String> detectAllLanguages(ProjectAnalysisContext context) {
        Set<String> extensions = context.getAllFileExtensions();
        Set<String> languages = new LinkedHashSet<>();
        
        if (extensions.contains("java")) languages.add("Java");
        if (extensions.contains("py")) languages.add("Python");
        if (extensions.contains("ts") || extensions.contains("tsx")) languages.add("TypeScript");
        if (extensions.contains("js") || extensions.contains("jsx")) languages.add("JavaScript");
        if (extensions.contains("go")) languages.add("Go");
        if (extensions.contains("rs")) languages.add("Rust");
        if (extensions.contains("cs")) languages.add("C#");
        if (extensions.contains("rb")) languages.add("Ruby");
        if (extensions.contains("php")) languages.add("PHP");
        
        return new ArrayList<>(languages);
    }
    
    private static List<DetectionResult> detectFrameworksByLanguage(
        ProjectAnalysisContext context,
        String primaryLanguage
    ) {
        List<DetectionResult> results = new ArrayList<>();
        
        switch (primaryLanguage) {
            case "Java":
                results.addAll(detectJavaFrameworks(context));
                break;
            case "Python":
                results.addAll(detectPythonFrameworks(context));
                break;
            case "JavaScript":
            case "TypeScript":
                results.addAll(detectNodeFrameworks(context));
                break;
        }
        
        return results;
    }
    
    private static List<DetectionResult> detectJavaFrameworks(ProjectAnalysisContext context) {
        List<DetectionResult> results = new ArrayList<>();
        
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            List<PomParser.Dependency> deps = PomParser.parsePomDependencies(
                context.readFileAsString(pomPath.get())
            );
            
            for (FrameworkSignature sig : JAVA_FRAMEWORKS.values()) {
                for (PomParser.Dependency dep : deps) {
                    for (String keyword : sig.dependencies) {
                        if (dep.artifactId.contains(keyword) || dep.groupId.contains(keyword)) {
                            results.add(new DetectionResult(
                                sig.name,
                                "Framework",
                                DetectionResult.Confidence.HIGH,
                                keyword + " dependency found in pom.xml",
                                Arrays.asList("Dependency: " + dep.groupId + ":" + dep.artifactId + ":" + dep.version),
                                dep.version
                            ));
                            break;
                        }
                    }
                }
            }
        }
        
        Optional<Path> gradlePath = context.findFile("build.gradle");
        if (gradlePath.isPresent()) {
            String gradleContent = context.readFileAsString(gradlePath.get());
            
            for (String key : JAVA_FRAMEWORKS.keySet()) {
                if (gradleContent.contains(key)) {
                    FrameworkSignature sig = JAVA_FRAMEWORKS.get(key);
                    results.add(new DetectionResult(
                        sig.name,
                        "Framework",
                        DetectionResult.Confidence.HIGH,
                        key + " found in build.gradle",
                        Arrays.asList("Gradle dependency: " + key)
                    ));
                }
            }
        }
        
        return results;
    }
    
    private static List<DetectionResult> detectPythonFrameworks(ProjectAnalysisContext context) {
        List<DetectionResult> results = new ArrayList<>();
        
        Optional<Path> requirementsPath = context.findFile("requirements.txt");
        if (requirementsPath.isPresent()) {
            String content = context.readFileAsString(requirementsPath.get());
            
            for (String key : PYTHON_FRAMEWORKS.keySet()) {
                if (content.contains(key)) {
                    FrameworkSignature sig = PYTHON_FRAMEWORKS.get(key);
                    results.add(new DetectionResult(
                        sig.name,
                        "Framework",
                        DetectionResult.Confidence.HIGH,
                        key + " found in requirements.txt",
                        Arrays.asList("Package: " + key)
                    ));
                }
            }
        }
        
        // Check for common Python framework files
        Optional<Path> managePyPath = context.findFile("manage.py");
        if (managePyPath.isPresent()) {
            results.add(new DetectionResult(
                "Django",
                "Framework",
                DetectionResult.Confidence.HIGH,
                "Django manage.py file found",
                Arrays.asList("File: manage.py")
            ));
        }
        
        Optional<Path> appPyPath = context.findFile("app.py");
        if (appPyPath.isPresent()) {
            results.add(new DetectionResult(
                "Flask",
                "Framework",
                DetectionResult.Confidence.MEDIUM,
                "app.py file found (common Flask pattern)",
                Arrays.asList("File: app.py")
            ));
        }
        
        return results;
    }
    
    private static List<DetectionResult> detectNodeFrameworks(ProjectAnalysisContext context) {
        List<DetectionResult> results = new ArrayList<>();
        
        Optional<Path> packageJsonPath = context.findFile("package.json");
        if (packageJsonPath.isPresent()) {
            String content = context.readFileAsString(packageJsonPath.get());
            
            for (String key : NODE_FRAMEWORKS.keySet()) {
                if (content.contains(key)) {
                    FrameworkSignature sig = NODE_FRAMEWORKS.get(key);
                    results.add(new DetectionResult(
                        sig.name,
                        "Framework",
                        DetectionResult.Confidence.HIGH,
                        key + " dependency found in package.json",
                        Arrays.asList("NPM dependency: " + key)
                    ));
                }
            }
        }
        
        return results;
    }
    
    private static DetectionResult detectBuildSystem(ProjectAnalysisContext context, String primaryLanguage) {
        switch (primaryLanguage) {
            case "Java":
                if (context.fileExists("pom.xml")) {
                    return new DetectionResult(
                        "Maven",
                        "Build System",
                        DetectionResult.Confidence.HIGH,
                        "pom.xml found",
                        Arrays.asList("File: pom.xml")
                    );
                }
                if (context.fileExists("build.gradle")) {
                    return new DetectionResult(
                        "Gradle",
                        "Build System",
                        DetectionResult.Confidence.HIGH,
                        "build.gradle found",
                        Arrays.asList("File: build.gradle")
                    );
                }
                break;
                
            case "Python":
                if (context.fileExists("pyproject.toml")) {
                    return new DetectionResult(
                        "Poetry/Pip",
                        "Build System",
                        DetectionResult.Confidence.HIGH,
                        "pyproject.toml found",
                        Arrays.asList("File: pyproject.toml")
                    );
                }
                if (context.fileExists("requirements.txt")) {
                    return new DetectionResult(
                        "Pip",
                        "Build System",
                        DetectionResult.Confidence.HIGH,
                        "requirements.txt found",
                        Arrays.asList("File: requirements.txt")
                    );
                }
                break;
                
            case "JavaScript":
            case "TypeScript":
                if (context.fileExists("package.json")) {
                    return new DetectionResult(
                        "NPM",
                        "Build System",
                        DetectionResult.Confidence.HIGH,
                        "package.json found",
                        Arrays.asList("File: package.json")
                    );
                }
                break;
        }
        
        return new DetectionResult(
            "Unknown",
            "Build System",
            DetectionResult.Confidence.LOW,
            "No standard build system detected",
            Arrays.asList()
        );
    }
    
    /**
     * Helper class to represent framework signatures.
     */
    private static class FrameworkSignature {
        String name;
        List<String> dependencies;
        List<String> configPatterns;
        
        FrameworkSignature(String name, List<String> dependencies, List<String> configPatterns) {
            this.name = name;
            this.dependencies = dependencies;
            this.configPatterns = configPatterns;
        }
    }
}
