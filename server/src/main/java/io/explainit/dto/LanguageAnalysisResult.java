package io.explainit.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public class LanguageAnalysisResult extends AnalysisResult {
    @JsonProperty("languages")
    private List<String> languages;

    public LanguageAnalysisResult() {
        super("Language");
    }

    public List<String> getLanguages() {
        return languages;
    }

    public void setLanguages(List<String> languages) {
        this.languages = languages;
    }
}
