package io.explainit.analyzer;

import io.explainit.dto.AnalysisResult;
import io.explainit.dto.BuildAnalysisResult;
import io.explainit.util.PomParser;
import io.explainit.util.DependencySafety;
import io.explainit.util.ProjectAnalysisContext;
import io.explainit.util.ProjectSizeCalculator;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

/**
 * Analyzes build configuration, project size, dependencies, and multi-module setup.
 */
public class BuildInfoAnalyzer implements IProjectAnalyzer {
    
    @Override
    public AnalysisResult analyze(Path projectRoot) throws Exception {
        return analyze(ProjectAnalysisContext.scan(projectRoot));
    }

    @Override
    public AnalysisResult analyze(ProjectAnalysisContext context) {
        BuildAnalysisResult result = new BuildAnalysisResult();
        
        // Detect build tool
        detectBuildTool(context, result);
        
        // Calculate project size
        long[] sizeData = ProjectSizeCalculator.calculateProjectSize(context);
        result.setProjectSizeKB(sizeData[0] / 1024);
        result.setProjectSizeMB(ProjectSizeCalculator.bytesToMB(sizeData[0]));
        result.setTotalFileCount(sizeData[1]);
        
        // Collect dependency names and derive the count from the collected results.
        Set<String> dependencies = collectDependencies(context);
        result.setDependencies(new ArrayList<>(dependencies));
        result.setDependencyCount(dependencies.size());
        
        // Detect multi-module
        result.setMultiModule(isMultiModule(context));
        if (result.isMultiModule()) {
            result.setModuleCount(countModules(context));
        }
        
        result.setSuccess(true);
        return result;
    }
    
    private void detectBuildTool(ProjectAnalysisContext context, BuildAnalysisResult result) {
        // Check for Maven
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            result.setBuildTool("Maven");
            
            String pomContent = context.readFileAsString(pomPath.get());
            String javaVersion = PomParser.parsePomProperties(pomContent)
                .getOrDefault("java.version", 
                    PomParser.parsePomProperties(pomContent)
                        .getOrDefault("maven.compiler.source", "Unknown"));
            result.setJavaVersion(javaVersion);
            return;
        }
        
        // Check for Gradle
        Optional<Path> gradlePath = context.findFile("build.gradle");
        if (gradlePath.isPresent()) {
            result.setBuildTool("Gradle");
            
            String gradleContent = context.readFileAsString(gradlePath.get());
            if (gradleContent.contains("sourceCompatibility")) {
                String[] lines = gradleContent.split("\n");
                for (String line : lines) {
                    if (line.contains("sourceCompatibility")) {
                        String[] parts = line.split("=");
                        if (parts.length > 1) {
                            result.setJavaVersion(parts[1].trim().replaceAll("['\"]", ""));
                        }
                    }
                }
            }
            return;
        }
        
        // Check for npm/yarn
        Optional<Path> packageJsonPath = context.findFile("package.json");
        if (packageJsonPath.isPresent()) {
            result.setBuildTool("npm");
            return;
        }
        
        result.setBuildTool("Unknown");
    }
    
    private Set<String> collectDependencies(ProjectAnalysisContext context) {
        Set<String> dependencies = new LinkedHashSet<>();
        
        // Maven dependencies
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            for (PomParser.Dependency dependency : PomParser.parsePomDependencies(
                context.readFileAsString(pomPath.get())
            )) {
                String name = dependency.groupId + ":" + dependency.artifactId;
                if (DependencySafety.safeDeclaration(dependency.version)) addDependency(dependencies, name);
            }
        }
        
        // Gradle dependencies
        Optional<Path> gradlePath = context.findFile("build.gradle");
        if (gradlePath.isPresent()) {
            String gradleContent = context.readFileAsString(gradlePath.get());
            Pattern depPattern = Pattern.compile("(?m)^\\s*(?:implementation|compile|compileOnly|testImplementation)\\s+['\\\"]([^'\\\"]+)['\\\"]");
            Matcher matcher = depPattern.matcher(gradleContent);
            while (matcher.find()) {
                addGradleDependency(dependencies, matcher.group(1));
            }
        }
        
        // npm dependencies
        Optional<Path> packageJsonPath = context.findFile("package.json");
        if (packageJsonPath.isPresent()) {
            String pkgContent = context.readFileAsString(packageJsonPath.get());
            Map<?, ?> manifest = new ObjectMapper().readValue(pkgContent, Map.class);
            for (String section : List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies")) {
                Object value = manifest.get(section);
                if (value instanceof Map<?, ?>) {
                    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                        if (entry.getKey() instanceof String && entry.getValue() instanceof String
                            && DependencySafety.safeDeclaration((String) entry.getValue())) {
                            addDependency(dependencies, (String) entry.getKey());
                        }
                    }
                }
            }
        }

        Optional<Path> yarnLockPath = context.findFile("yarn.lock");
        if (yarnLockPath.isPresent()) {
            String yarnContent = context.readFileAsString(yarnLockPath.get());
            Pattern depPattern = Pattern.compile("(?m)^([a-zA-Z0-9_.-]+)@[^\\s:]+:");
            Matcher matcher = depPattern.matcher(yarnContent);
            while (matcher.find()) {
                if (DependencySafety.safeDeclaration(matcher.group(0))) addDependency(dependencies, matcher.group(1));
            }
        }

        Optional<Path> pipfilePath = context.findFile("Pipfile");
        if (pipfilePath.isPresent()) {
            String pipfileContent = context.readFileAsString(pipfilePath.get());
            addTomlDependencies(dependencies, pipfileContent, Set.of("packages", "dev-packages"));
        }

        Optional<Path> requirementsPath = context.findFile("requirements.txt");
        if (requirementsPath.isPresent()) {
            String requirementsContent = context.readFileAsString(requirementsPath.get());
            String[] lines = requirementsContent.split("\n");
            for (String line : lines) {
                line = line.trim();
                if (DependencySafety.safeDeclaration(line)) {
                    Matcher requirement = Pattern.compile(
                        "^([A-Za-z0-9][A-Za-z0-9_.-]*)(?:\\[[A-Za-z0-9_,.-]+\\])?(?:\\s*(?:==|>=|<=|~=|!=|>|<)\\s*[A-Za-z0-9.*+_-]+(?:\\s*,\\s*(?:==|>=|<=|~=|!=|>|<)\\s*[A-Za-z0-9.*+_-]+)*)?\\s*$"
                    ).matcher(line);
                    if (requirement.matches()) addDependency(dependencies, requirement.group(1));
                }
            }
        }

        Optional<Path> setupPyPath = context.findFile("setup.py");
        if (setupPyPath.isPresent()) {
            String setupContent = context.readFileAsString(setupPyPath.get());
            Pattern depPattern = Pattern.compile("install_requires\\s*=\\s*\\[(.*?)\\]", Pattern.DOTALL);
            Matcher matcher = depPattern.matcher(setupContent);
            if (matcher.find()) {
                String depsBlock = matcher.group(1);
                Pattern singleDepPattern = Pattern.compile("(['\"])([^'\"]+)\\1");
                Matcher singleMatcher = singleDepPattern.matcher(depsBlock);
                while (singleMatcher.find()) {
                    String declaration = singleMatcher.group(2).trim();
                    Matcher name = Pattern.compile("^([A-Za-z0-9][A-Za-z0-9_.-]*)(?:[<>=!~].*)?$").matcher(declaration);
                    if (DependencySafety.safeDeclaration(declaration) && name.matches()) addDependency(dependencies, name.group(1));
                }
            }
        }

        Optional<Path> cargoTomlPath = context.findFile("Cargo.toml");
        if (cargoTomlPath.isPresent()) {
            String cargoContent = context.readFileAsString(cargoTomlPath.get());
            addTomlDependencies(dependencies, cargoContent, Set.of("dependencies", "dev-dependencies", "build-dependencies"));
        }

        Optional<Path> buildGradleKtsPath = context.findFile("build.gradle.kts");

        if (buildGradleKtsPath.isPresent()) {
            String gradleKtsContent = context.readFileAsString(buildGradleKtsPath.get());
            Pattern depPattern = Pattern.compile("(?m)^\\s*(?:implementation|compile|compileOnly|testImplementation)\\s*\\(\\s*['\\\"]([^'\\\"]+)['\\\"]\\s*\\)");
            Matcher matcher = depPattern.matcher(gradleKtsContent);
            while (matcher.find()) {
                addGradleDependency(dependencies, matcher.group(1));
            }
        }

        Optional<Path> buildSbtPath = context.findFile("build.sbt");
        if (buildSbtPath.isPresent()) {
            String buildSbtContent = context.readFileAsString(buildSbtPath.get());
            Pattern depPattern = Pattern.compile(
                "(?m)^\\s*libraryDependencies\\s*\\+?=\\s*\\(?\\s*\"([^\"]+)\"\\s*%%?\\s*\"([^\"]+)\"\\s*%\\s*\"([^\"]+)\"\\s*\\)?\\s*$");
            Matcher matcher = depPattern.matcher(buildSbtContent);
            while (matcher.find()) {
                if (DependencySafety.safeDeclaration(matcher.group(3))) {
                    addDependency(dependencies, matcher.group(1) + ":" + matcher.group(2));
                }
            }
        }

        Optional<Path> gemfilePath = context.findFile("Gemfile");
        if (gemfilePath.isPresent()) {
            String gemfileContent = context.readFileAsString(gemfilePath.get());
            Pattern depPattern = Pattern.compile("(?m)^\\s*gem\\s+['\\\"]([^'\\\"]+)['\\\"]([^\\r\\n]*)$");
            Matcher matcher = depPattern.matcher(gemfileContent);
            while (matcher.find()) {
                if (DependencySafety.safeDeclaration(matcher.group(0))) {
                    addDependency(dependencies, matcher.group(1).trim());
                }
            }
        }

        return dependencies;
    }

    private void addDependency(Set<String> dependencies, String value) {
        if (DependencySafety.safeIdentifier(value)) dependencies.add(value);
    }

    private void addGradleDependency(Set<String> dependencies, String declaration) {
        if (!DependencySafety.safeDeclaration(declaration)) return;
        String[] parts = declaration.split(":", -1);
        if (parts.length == 2 || parts.length == 3) {
            addDependency(dependencies, parts[0] + ":" + parts[1]);
        }
    }

    private void addTomlDependencies(Set<String> dependencies, String content, Set<String> sections) {
        boolean selected = false;
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                selected = sections.contains(trimmed.substring(1, trimmed.length() - 1));
            } else if (selected) {
                Matcher entry = Pattern.compile("^([A-Za-z0-9_.-]+)\\s*=\\s*\"([^\"]+)\"\\s*(?:#.*)?$").matcher(trimmed);
                if (entry.matches() && DependencySafety.safeDeclaration(entry.group(2))) {
                    addDependency(dependencies, entry.group(1));
                }
            }
        }
    }
    
    private boolean isMultiModule(ProjectAnalysisContext context) {
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            String pomContent = context.readFileAsString(pomPath.get());
            return pomContent.contains("<modules>") && pomContent.contains("<module>");
        }
        return false;
    }
    
    private int countModules(ProjectAnalysisContext context) {
        Optional<Path> pomPath = context.findFile("pom.xml");
        if (pomPath.isPresent()) {
            String pomContent = context.readFileAsString(pomPath.get());
            Pattern modulePattern = Pattern.compile("<module>([^<]+)</module>");
            Matcher matcher = modulePattern.matcher(pomContent);
            int count = 0;
            while (matcher.find()) {
                count++;
            }
            return count;
        }
        return 0;
    }
}
