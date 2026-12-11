package io.explainit.analyzer;

import io.explainit.dto.AnalysisResult;
import io.explainit.dto.BuildAnalysisResult;
import io.explainit.util.PomParser;
import io.explainit.util.ProjectAnalysisContext;
import io.explainit.util.ProjectSizeCalculator;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
                dependencies.add(dependency.groupId + ":" + dependency.artifactId);
            }
        }
        
        // Gradle dependencies
        Optional<Path> gradlePath = context.findFile("build.gradle");
        if (gradlePath.isPresent()) {
            String gradleContent = context.readFileAsString(gradlePath.get());
            Pattern depPattern = Pattern.compile("(implementation|compile|compileOnly|testImplementation)\\s+['\\\"]([^'\\\"]+)['\\\"]");
            Matcher matcher = depPattern.matcher(gradleContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(2).trim());
            }
        }
        
        // npm dependencies
        Optional<Path> packageJsonPath = context.findFile("package.json");
        if (packageJsonPath.isPresent()) {
            String pkgContent = context.readFileAsString(packageJsonPath.get());
            Pattern depPattern = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]+)\"");
            Matcher matcher = depPattern.matcher(pkgContent);
            while (matcher.find()) {
                if (!matcher.group(1).equals("version") && !matcher.group(1).equals("name")) {
                    dependencies.add(matcher.group(1));
                }
            }
        }

        Optional<Path> yarnLockPath = context.findFile("yarn.lock");
        if (yarnLockPath.isPresent()) {
            String yarnContent = context.readFileAsString(yarnLockPath.get());
            Pattern depPattern = Pattern.compile("^([^@\\s]+)@");
            Matcher matcher = depPattern.matcher(yarnContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(1).trim());
            }
        }

        Optional<Path> pipfilePath = context.findFile("Pipfile");
        if (pipfilePath.isPresent()) {
            String pipfileContent = context.readFileAsString(pipfilePath.get());
            Pattern depPattern = Pattern.compile("^(\\S+)\\s*=\\s*\"([^\"]+)\"", Pattern.MULTILINE);
            Matcher matcher = depPattern.matcher(pipfileContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(1).trim());
            }
        }

        Optional<Path> requirementsPath = context.findFile("requirements.txt");
        if (requirementsPath.isPresent()) {
            String requirementsContent = context.readFileAsString(requirementsPath.get());
            String[] lines = requirementsContent.split("\n");
            for (String line : lines) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    dependencies.add(line.split("==")[0].trim());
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
                Pattern singleDepPattern = Pattern.compile("'([^']+)'");
                Matcher singleMatcher = singleDepPattern.matcher(depsBlock);
                while (singleMatcher.find()) {
                    dependencies.add(singleMatcher.group(1).trim());
                }
            }
        }

        Optional<Path> cargoTomlPath = context.findFile("Cargo.toml");
        if (cargoTomlPath.isPresent()) {
            String cargoContent = context.readFileAsString(cargoTomlPath.get());
            Pattern depPattern = Pattern.compile("^([^=\\s]+)\\s*=\\s*\"([^\"]+)\"", Pattern.MULTILINE);
            Matcher matcher = depPattern.matcher(cargoContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(1).trim());
            }
        }

        Optional<Path> buildGradleKtsPath = context.findFile("build.gradle.kts");

        if (buildGradleKtsPath.isPresent()) {
            String gradleKtsContent = context.readFileAsString(buildGradleKtsPath.get());
            Pattern depPattern = Pattern.compile("(implementation|compile|compileOnly|testImplementation)\\s*\\(\\s*['\\\"]([^'\\\"]+)['\\\"]\\s*\\)");
            Matcher matcher = depPattern.matcher(gradleKtsContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(2).trim());
            }
        }

        Optional<Path> buildSbtPath = context.findFile("build.sbt");
        if (buildSbtPath.isPresent()) {
            String buildSbtContent = context.readFileAsString(buildSbtPath.get());
            Pattern depPattern = Pattern.compile("libraryDependencies\\s*\\+?=\\s*\\([^)]*\\)");
            Matcher matcher = depPattern.matcher(buildSbtContent);
            while (matcher.find()) {
                String depLine = matcher.group(0);
                Pattern singleDepPattern = Pattern.compile("'([^']+)'");
                Matcher singleMatcher = singleDepPattern.matcher(depLine);
                while (singleMatcher.find()) {
                    dependencies.add(singleMatcher.group(1).trim());
                }
            }
        }

        Optional<Path> gemfilePath = context.findFile("Gemfile");
        if (gemfilePath.isPresent()) {
            String gemfileContent = context.readFileAsString(gemfilePath.get());
            Pattern depPattern = Pattern.compile("gem\\s+['\\\"]([^'\\\"]+)['\\\"]");
            Matcher matcher = depPattern.matcher(gemfileContent);
            while (matcher.find()) {
                dependencies.add(matcher.group(1).trim());
            }
        }

        return dependencies;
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
