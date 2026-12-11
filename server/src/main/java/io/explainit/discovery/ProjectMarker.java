package io.explainit.discovery;

import java.util.Objects;

public final class ProjectMarker {

    public enum Type {
        POM_XML,
        GRADLE_BUILD,
        GRADLE_SETTINGS,
        PACKAGE_JSON,
        PNPM_WORKSPACE,
        PYPROJECT_TOML,
        SETUP_PY,
        SETUP_CFG,
        PIPFILE,
        REQUIREMENTS,
        CARGO_TOML,
        GO_MOD,
        GEMFILE,
        COMPOSER_JSON,
        CSHARP_PROJECT,
        SOLUTION,
        MIX_EXS,
        PUBSPEC_YAML,
        PACKAGE_LOCK,
        LOCKFILE,
        DOCKERFILE,
        SOURCE_FILE
    }

    public enum Strength {
        STRONG,
        SUPPORTING
    }

    private final Type type;
    private final Strength strength;
    private final ProjectEcosystem ecosystem;
    private final String relativePath;
    private final String evidence;

    public ProjectMarker(
        Type type,
        Strength strength,
        ProjectEcosystem ecosystem,
        String relativePath,
        String evidence
    ) {
        this.type = Objects.requireNonNull(type, "type");
        this.strength = Objects.requireNonNull(strength, "strength");
        this.ecosystem = Objects.requireNonNull(ecosystem, "ecosystem");
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.evidence = Objects.requireNonNull(evidence, "evidence");
    }

    public Type getType() {
        return type;
    }

    public Strength getStrength() {
        return strength;
    }

    public ProjectEcosystem getEcosystem() {
        return ecosystem;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public String getEvidence() {
        return evidence;
    }
}
