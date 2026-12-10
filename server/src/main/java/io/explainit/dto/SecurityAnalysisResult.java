package io.explainit.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public class SecurityAnalysisResult extends AnalysisResult {
    @JsonProperty("detections")
    private List<DetectionResult> detections;

    public SecurityAnalysisResult() {
        super("Security");
    }

    public List<DetectionResult> getDetections() {
        return detections;
    }

    public void setDetections(List<DetectionResult> detections) {
        this.detections = detections;
    }
}
