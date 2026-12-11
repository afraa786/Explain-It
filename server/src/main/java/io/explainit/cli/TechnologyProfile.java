package io.explainit.cli;

import io.explainit.dto.BuildInfo;
import io.explainit.dto.ConfigFile;
import io.explainit.dto.DetectionResult;
import io.explainit.dto.FrameworkDetectionResult;
import io.explainit.dto.ProjectMetadata;
import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanProjectStatus;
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
        if ((project.getStatus() != ProjectScanProjectStatus.SUCCEEDED
            && project.getStatus() != ProjectScanProjectStatus.PARTIAL)
            || project.getMetadata() == null) {
            return null;
        }
        ProjectMetadata metadata = project.getMetadata();
        List<TechnologyEvidence> evidence = new ArrayList<>();
        if (metadata.getLanguages() != null) {
            for (String language : metadata.getLanguages()) {
                add(evidence, language, "Languages", "source file extensions");
            }
        }
        FrameworkDetectionResult frameworks = metadata.getFrameworkDetection();
        if (frameworks != null) {
            addDetections(evidence, frameworks.getFrameworks(), "Frameworks");
            if (frameworks.getBuildSystem() != null) {
                addDetection(evidence, frameworks.getBuildSystem(), "Build tools");
            }
        }
        BuildInfo build = metadata.getBuildInfo();
        if (build != null) {
            add(evidence, build.getBuildTool(), "Build tools", "project metadata");
            // The build analyzer parses Maven coordinates structurally. Its other
            // dependency collectors also match arbitrary manifest fields.
            if ("Maven".equalsIgnoreCase(build.getBuildTool())
                && build.getDependencies() != null) {
                for (String dependency : build.getDependencies()) {
                    if (dependency != null && dependency.matches(
                        "[A-Za-z0-9_.-]{1,80}:[A-Za-z0-9_.-]{1,80}")) {
                        add(evidence, dependency, "Libraries and dependencies",
                            "manifest dependency (analyzer result)");
                    }
                }
            }
        }
        addDetections(evidence, metadata.getDataLayerDetections(), null);
        addDetections(evidence, metadata.getSecurityDetections(), "Security");
        if (metadata.getConfigFiles() != null) {
            for (ConfigFile file : metadata.getConfigFiles()) {
                if (file == null || !"Infrastructure".equals(file.getPurpose())) {
                    continue;
                }
                String name = infrastructureName(file.getFile());
                if (name != null) {
                    add(evidence, name, "Infrastructure", "configuration file: " + file.getFile());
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
        List<TechnologyEvidence> evidence, List<DetectionResult> detections, String category
    ) {
        if (detections != null) {
            for (DetectionResult detection : detections) {
                if (detection != null) {
                    addDetection(evidence, detection, category);
                }
            }
        }
    }

    private static void addDetection(
        List<TechnologyEvidence> evidence, DetectionResult detection, String category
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
            add(evidence, detection.getName(), actualCategory, "project metadata");
            return;
        }
        for (String item : detection.getEvidence()) {
            if (item == null) continue;
            String lower = item.toLowerCase(Locale.ROOT);
            String source;
            if (lower.startsWith("dependency:") || lower.contains("package:")
                || lower.contains("dependency:")) {
                source = "manifest heuristic";
            } else if (lower.startsWith("config:")) {
                source = "configuration heuristic";
            } else if (lower.equals("file: corsconfig.java")) {
                source = "source filename: CorsConfig.java";
            } else if (lower.equals("file: application.properties")
                || lower.equals("file: schema.prisma")) {
                source = "configuration file: " + item.substring("File: ".length());
            } else {
                source = "project file or directory heuristic";
            }
            add(evidence, detection.getName(), actualCategory, source);
        }
    }

    private static void add(List<TechnologyEvidence> evidence, String name, String category, String source) {
        if (name != null && !name.isBlank() && !"Unknown".equalsIgnoreCase(name)) {
            evidence.add(new TechnologyEvidence(name.trim(), category, source));
        }
    }

    static Map<String, Map<String, Map<String, TreeSet<String>>>> aggregate(LatestScanMetadata metadata) {
        Map<String, Map<String, Map<String, TreeSet<String>>>> result = new TreeMap<>();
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
                    .add(item.getSource());
            }
        }
        return result;
    }
}
