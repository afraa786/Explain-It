package io.explainit.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

public class ProjectMetadata {
    @JsonProperty("projectRootName")
    private String projectRootName;
    
    @JsonProperty("projectType")
    private String projectType;
    
    @JsonProperty("languages")
    private List<String> languages;

    @JsonProperty("primaryLanguage")
    private String primaryLanguage;

    @JsonProperty("languageVersion")
    private String languageVersion;
    
    @JsonProperty("frameworks")
    private List<String> frameworks;

    @JsonProperty("frameworkConfidence")
    private String frameworkConfidence;

    @JsonProperty("ecosystemType")
    private String ecosystemType;
    
    @JsonProperty("entryPoints")
    private List<EntryPoint> entryPoints;

    @JsonProperty("entryType")
    private String entryType;

    @JsonProperty("totalEntryPoints")
    private int totalEntryPoints;
    
    @JsonProperty("configFiles")
    private List<ConfigFile> configFiles;

    @JsonProperty("totalConfigFiles")
    private int totalConfigFiles;

    @JsonProperty("configComplexity")
    private String configComplexity;
    
    @JsonProperty("apiDetected")
    private boolean apiDetected;
    
    @JsonProperty("apiRoutes")
    private List<ApiRoute> apiRoutes;

    @JsonProperty("controllerCount")
    private int controllerCount;

    @JsonProperty("endpointCount")
    private int endpointCount;

    @JsonProperty("endpointsByMethod")
    private Map<String, Integer> endpointsByMethod;

    @JsonProperty("securedEndpoints")
    private int securedEndpoints;

    @JsonProperty("publicEndpoints")
    private int publicEndpoints;

    @JsonProperty("restMaturityLevel")
    private String restMaturityLevel;
    
    @JsonProperty("dataLayerHints")
    private List<String> dataLayerHints;
    
    @JsonProperty("dataLayerDetections")
    private List<DetectionResult> dataLayerDetections;

    @JsonProperty("entityCount")
    private int entityCount;

    @JsonProperty("repositoryCount")
    private int repositoryCount;

    @JsonProperty("connectionPooling")
    private String connectionPooling;
    
    @JsonProperty("securityHints")
    private List<String> securityHints;
    
    @JsonProperty("securityDetections")
    private List<DetectionResult> securityDetections;
    
    @JsonProperty("buildInfo")
    private BuildInfo buildInfo;

    @JsonProperty("dependencyCount")
    private int dependencyCount;

    @JsonProperty("multiModule")
    private boolean multiModule;

    @JsonProperty("moduleCount")
    private int moduleCount;
    
    @JsonProperty("projectStructure")
    private ProjectStructure projectStructure;
    
    @JsonProperty("frameworkDetection")
    private FrameworkDetectionResult frameworkDetection;
    
    @JsonProperty("projectSize")
    private ProjectSizeInfo projectSize;
    
    @JsonProperty("summary")
    private String summary;

    public ProjectMetadata() {
    }

    public String getProjectRootName() {
        return projectRootName;
    }

    public void setProjectRootName(String projectRootName) {
        this.projectRootName = projectRootName;
    }

    public String getProjectType() {
        return projectType;
    }

    public void setProjectType(String projectType) {
        this.projectType = projectType;
    }

    public List<String> getLanguages() {
        return languages;
    }

    public void setLanguages(List<String> languages) {
        this.languages = languages;
    }

    public String getPrimaryLanguage() {
        return primaryLanguage;
    }

    public void setPrimaryLanguage(String primaryLanguage) {
        this.primaryLanguage = primaryLanguage;
    }

    public String getLanguageVersion() {
        return languageVersion;
    }

    public void setLanguageVersion(String languageVersion) {
        this.languageVersion = languageVersion;
    }

    public List<String> getFrameworks() {
        return frameworks;
    }

    public void setFrameworks(List<String> frameworks) {
        this.frameworks = frameworks;
    }

    public String getFrameworkConfidence() {
        return frameworkConfidence;
    }

    public void setFrameworkConfidence(String frameworkConfidence) {
        this.frameworkConfidence = frameworkConfidence;
    }

    public String getEcosystemType() {
        return ecosystemType;
    }

    public void setEcosystemType(String ecosystemType) {
        this.ecosystemType = ecosystemType;
    }

    public List<EntryPoint> getEntryPoints() {
        return entryPoints;
    }

    public void setEntryPoints(List<EntryPoint> entryPoints) {
        this.entryPoints = entryPoints;
    }

    public String getEntryType() {
        return entryType;
    }

    public void setEntryType(String entryType) {
        this.entryType = entryType;
    }

    public int getTotalEntryPoints() {
        return totalEntryPoints;
    }

    public void setTotalEntryPoints(int totalEntryPoints) {
        this.totalEntryPoints = totalEntryPoints;
    }

    public List<ConfigFile> getConfigFiles() {
        return configFiles;
    }

    public void setConfigFiles(List<ConfigFile> configFiles) {
        this.configFiles = configFiles;
    }

    public int getTotalConfigFiles() {
        return totalConfigFiles;
    }

    public void setTotalConfigFiles(int totalConfigFiles) {
        this.totalConfigFiles = totalConfigFiles;
    }

    public String getConfigComplexity() {
        return configComplexity;
    }

    public void setConfigComplexity(String configComplexity) {
        this.configComplexity = configComplexity;
    }

    public boolean isApiDetected() {
        return apiDetected;
    }

    public void setApiDetected(boolean apiDetected) {
        this.apiDetected = apiDetected;
    }

    public List<ApiRoute> getApiRoutes() {
        return apiRoutes;
    }

    public void setApiRoutes(List<ApiRoute> apiRoutes) {
        this.apiRoutes = apiRoutes;
    }

    public int getControllerCount() {
        return controllerCount;
    }

    public void setControllerCount(int controllerCount) {
        this.controllerCount = controllerCount;
    }

    public int getEndpointCount() {
        return endpointCount;
    }

    public void setEndpointCount(int endpointCount) {
        this.endpointCount = endpointCount;
    }

    public Map<String, Integer> getEndpointsByMethod() {
        return endpointsByMethod;
    }

    public void setEndpointsByMethod(Map<String, Integer> endpointsByMethod) {
        this.endpointsByMethod = endpointsByMethod;
    }

    public int getSecuredEndpoints() {
        return securedEndpoints;
    }

    public void setSecuredEndpoints(int securedEndpoints) {
        this.securedEndpoints = securedEndpoints;
    }

    public int getPublicEndpoints() {
        return publicEndpoints;
    }

    public void setPublicEndpoints(int publicEndpoints) {
        this.publicEndpoints = publicEndpoints;
    }

    public String getRestMaturityLevel() {
        return restMaturityLevel;
    }

    public void setRestMaturityLevel(String restMaturityLevel) {
        this.restMaturityLevel = restMaturityLevel;
    }

    public List<String> getDataLayerHints() {
        return dataLayerHints;
    }

    public void setDataLayerHints(List<String> dataLayerHints) {
        this.dataLayerHints = dataLayerHints;
    }

    public List<String> getSecurityHints() {
        return securityHints;
    }

    public void setSecurityHints(List<String> securityHints) {
        this.securityHints = securityHints;
    }

    public BuildInfo getBuildInfo() {
        return buildInfo;
    }

    public void setBuildInfo(BuildInfo buildInfo) {
        this.buildInfo = buildInfo;
    }

    public int getDependencyCount() {
        return dependencyCount;
    }

    public void setDependencyCount(int dependencyCount) {
        this.dependencyCount = dependencyCount;
    }

    public boolean isMultiModule() {
        return multiModule;
    }

    public void setMultiModule(boolean multiModule) {
        this.multiModule = multiModule;
    }

    public int getModuleCount() {
        return moduleCount;
    }

    public void setModuleCount(int moduleCount) {
        this.moduleCount = moduleCount;
    }

    public ProjectStructure getProjectStructure() {
        return projectStructure;
    }

    public void setProjectStructure(ProjectStructure projectStructure) {
        this.projectStructure = projectStructure;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public List<DetectionResult> getDataLayerDetections() {
        return dataLayerDetections;
    }

    public void setDataLayerDetections(List<DetectionResult> dataLayerDetections) {
        this.dataLayerDetections = dataLayerDetections;
    }

    public int getEntityCount() {
        return entityCount;
    }

    public void setEntityCount(int entityCount) {
        this.entityCount = entityCount;
    }

    public int getRepositoryCount() {
        return repositoryCount;
    }

    public void setRepositoryCount(int repositoryCount) {
        this.repositoryCount = repositoryCount;
    }

    public String getConnectionPooling() {
        return connectionPooling;
    }

    public void setConnectionPooling(String connectionPooling) {
        this.connectionPooling = connectionPooling;
    }

    public List<DetectionResult> getSecurityDetections() {
        return securityDetections;
    }

    public void setSecurityDetections(List<DetectionResult> securityDetections) {
        this.securityDetections = securityDetections;
    }

    public FrameworkDetectionResult getFrameworkDetection() {
        return frameworkDetection;
    }

    public void setFrameworkDetection(FrameworkDetectionResult frameworkDetection) {
        this.frameworkDetection = frameworkDetection;
    }

    public ProjectSizeInfo getProjectSize() {
        return projectSize;
    }

    public void setProjectSize(ProjectSizeInfo projectSize) {
        this.projectSize = projectSize;
    }
}
