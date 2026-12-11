package io.explainit.cli;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

final class TechnologyEvidence {
    private final String name;
    private final String category;
    private final String source;

    @JsonCreator
    TechnologyEvidence(
        @JsonProperty("name") String name,
        @JsonProperty("category") String category,
        @JsonProperty("source") String source
    ) {
        this.name = requireText(name);
        this.category = requireText(category);
        this.source = requireText(source);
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
}
