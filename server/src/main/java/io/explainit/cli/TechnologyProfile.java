package io.explainit.cli;

import io.explainit.dto.BuildInfo;
import io.explainit.dto.ConfigFile;
import io.explainit.dto.DetectionResult;
import io.explainit.dto.FrameworkDetectionResult;
import io.explainit.dto.ProjectMetadata;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.util.DependencySafety;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

final class TechnologyProfile {
    private TechnologyProfile() {
    }

    static List<TechnologyEvidence> evidenceFor(ProjectScanProjectResult project) {
        if (project.getStatus() != ProjectScanProjectStatus.SUCCEEDED
            && project.getStatus() != ProjectScanProjectStatus.PARTIAL) {
            return List.of();
        }
        if (project.getMetadata() == null) {
            return null;
        }
        ProjectMetadata metadata = project.getMetadata();
        List<TechnologyEvidence> evidence = new ArrayList<>();
        String path = project.getRelativePath();
        if (metadata.getLanguages() != null) {
            for (String language : metadata.getLanguages()) {
                add(evidence, language, "Languages", "filename/extension inference", "Language inferred from file extensions.", path);
            }
        }
        FrameworkDetectionResult frameworks = metadata.getFrameworkDetection();
        if (frameworks != null) {
            addDetections(evidence, frameworks.getFrameworks(), "Frameworks", path);
            if (frameworks.getBuildSystem() != null) {
                addDetection(evidence, frameworks.getBuildSystem(), "Build tools", path);
            }
        }
        BuildInfo build = metadata.getBuildInfo();
        if (build != null) {
            add(evidence, build.getBuildTool(), "Build tools", "inferred metadata", "Build tool inferred from project metadata.", path);
            if (build.getDependencies() != null) {
                for (String dependency : build.getDependencies()) {
                    if (DependencySafety.safeIdentifier(dependency)) {
                        add(evidence, dependency, "Libraries and dependencies", "dependency manifest",
                            "Dependency declaration collected from a manifest; exact file unavailable.", path);
                    }
                }
            }
        }
        addDetections(evidence, metadata.getDataLayerDetections(), null, path);
        addDetections(evidence, metadata.getSecurityDetections(), "Security", path);
        if (metadata.getConfigFiles() != null) {
            for (ConfigFile file : metadata.getConfigFiles()) {
                if (file == null || !"Infrastructure".equals(file.getPurpose())) {
                    continue;
                }
                String name = infrastructureName(file.getFile());
                if (name != null) {
                    add(evidence, name, "Infrastructure", "filename/extension inference",
                        "Infrastructure configuration filename detected.", path);
                }
            }
        }
        return evidence;
    }

    private static String infrastructureName(String file) {
        if (file == null) return null;
        switch (file) {
            case "Dockerfile":
            case "docker-compose.yml":
            case "docker-compose.yaml": return "Docker";
            case "kubernetes.yml":
            case "k8s.yml": return "Kubernetes";
            case "terraform.tf": return "Terraform";
            default: return null;
        }
    }

    private static void addDetections(
        List<TechnologyEvidence> evidence, List<DetectionResult> detections, String category, String path
    ) {
        if (detections != null) {
            for (DetectionResult detection : detections) {
                if (detection != null) {
                    addDetection(evidence, detection, category, path);
                }
            }
        }
    }

    private static void addDetection(
        List<TechnologyEvidence> evidence, DetectionResult detection, String category, String path
    ) {
        String actualCategory = category;
        if (actualCategory == null) {
            String type = detection.getType();
            if ("Database".equals(type)) actualCategory = "Databases";
            else if ("ORM".equals(type)) actualCategory = "ORMs";
            else if ("Migration Tool".equals(type)) actualCategory = "Data tools";
            else if ("Connection Pool".equals(type)) actualCategory = "Data tools";
            else return;
        }
        if (detection.getEvidence() == null || detection.getEvidence().isEmpty()) {
            add(evidence, detection.getName(), actualCategory, "inferred metadata",
                "Analyzer supplied no detailed evidence.", path);
            return;
        }
        for (String item : detection.getEvidence()) {
            if (item == null) continue;
            String lower = item.toLowerCase(Locale.ROOT);
            String source;
            String explanation;
            if (lower.startsWith("dependency:") || lower.contains("package:")
                || lower.contains("dependency:")) {
                source = "dependency manifest";
                explanation = "Analyzer matched a dependency or package marker; declaration may not be verified.";
            } else if (lower.startsWith("config:")) {
                source = "configuration";
                explanation = "Analyzer matched configuration text; contents are not stored.";
            } else if (lower.equals("file: application.properties")) {
                source = "configuration";
                explanation = "Analyzer matched configuration text; contents are not stored.";
            } else if (lower.equals("file: schema.prisma")) {
                source = "filename/extension inference";
                explanation = "Analyzer detected a configuration filename.";
            } else {
                source = "filename/extension inference";
                explanation = "Analyzer inferred this from a project file or directory.";
            }
            if (detection.getReason() != null
                && TechnologyEvidence.SAFE_REASONS.contains(detection.getReason())) {
                explanation = detection.getReason();
            }
            add(evidence, detection.getName(), actualCategory, source, explanation, path);
        }
    }

    private static void add(List<TechnologyEvidence> evidence, String name, String category, String source, String explanation, String path) {
        if (name != null && !name.isBlank() && !"Unknown".equalsIgnoreCase(name)) {
            evidence.add(new TechnologyEvidence(name.trim(), category, source, path, explanation));
        }
    }

    static Map<String, Map<String, Map<String, TreeSet<String>>>> aggregate(LatestScanMetadata metadata) {
        Map<String, Map<String, Map<String, TreeSet<String>>>> result = new TreeMap<>();
        if (metadata.getSchemaVersion() == 1) return result;
        for (LatestScanMetadata.Project project : metadata.getProjects()) {
            if (project.getStatus() != ProjectScanProjectStatus.SUCCEEDED
                && project.getStatus() != ProjectScanProjectStatus.PARTIAL) continue;
            if (project.getTechnologyEvidence() == null) continue;
            String projectLabel = project.getName() + " [" + project.getRelativePath() + "]";
            for (TechnologyEvidence item : project.getTechnologyEvidence()) {
                if (item == null) throw new IllegalArgumentException("Null technology evidence.");
                result.computeIfAbsent(item.getCategory(), ignored -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER))
                    .computeIfAbsent(item.getName(), ignored -> new TreeMap<>())
                    .computeIfAbsent(projectLabel, ignored -> new TreeSet<>())
                    .add(item.getSource() + ": " + item.getExplanation());
            }
        }
        return result;
    }
}
