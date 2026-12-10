package io.explainit.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public class ProjectStructureAnalysisResult extends AnalysisResult {
    @JsonProperty("projectStructure")
    private ProjectStructure projectStructure;

    public ProjectStructureAnalysisResult() {
        super("ProjectStructure");
    }

    public ProjectStructure getProjectStructure() {
        return projectStructure;
    }

    public void setProjectStructure(ProjectStructure projectStructure) {
        this.projectStructure = projectStructure;
    }
}
