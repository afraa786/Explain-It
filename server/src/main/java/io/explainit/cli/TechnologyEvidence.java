package io.explainit.cli;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;
import java.util.Set;

final class TechnologyEvidence {
    static final Set<String> SAFE_REASONS = Set.of(
        "Database driver dependency detected in pom.xml",
        "Database driver package found in package.json",
        "Database driver package found in requirements.txt",
        "Database URL/config found in application.properties",
        "Database URL/config found in application.yml",
        "ORM dependency detected in pom.xml",
        "Spring Security dependency detected in pom.xml",
        "CORS configuration class detected",
        "Security settings in application.properties",
        "Django manage.py file found",
        "app.py file found (common Flask pattern)",
        "Prisma schema.prisma file found",
        "pom.xml found", "build.gradle found", "package.json found",
        "pyproject.toml found", "requirements.txt found"
    );
    private final String name;
    private final String category;
    private final String source;
    private final String projectPath;
    private final String explanation;

    @JsonCreator
    TechnologyEvidence(
        @JsonProperty("name") String name,
        @JsonProperty("category") String category,
        @JsonProperty("source") String source,
        @JsonProperty("projectPath") String projectPath,
        @JsonProperty("explanation") String explanation
    ) {
        this.name = requireText(name);
        this.category = requireText(category);
        this.source = requireText(source);
        this.projectPath = projectPath;
        this.explanation = explanation;
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "evidence field");
        if (value.isBlank()) {
            throw new IllegalArgumentException("Evidence fields must not be blank.");
        }
        return value;
    }

    public String getName() { return name; }
    public String getCategory() { return category; }
    public String getSource() { return source; }
    public String getProjectPath() { return projectPath; }
    public String getExplanation() { return explanation; }
}
