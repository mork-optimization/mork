package es.urjc.etsii.grafo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * Configuration properties related to intances
 */
@Configuration
@ConfigurationProperties(prefix = "instances")
public class InstanceConfiguration {
    /** Experiment input sources, plus the optional shared {@code reference} instance override. */
    private Map<String, String> path;

    private String forSelection;

    private double preliminarPercentage = 0.15;

    private String preliminarOutputPath = "output";
    private String propertiesOutput = "instance_properties.csv";

    public String getPropertiesOutput() { return propertiesOutput; }
    public void setPropertiesOutput(String path) { propertiesOutput = path; }

    private boolean preload = true;
    private boolean preserveIndexOrder;

    public boolean isPreserveIndexOrder() { return preserveIndexOrder; }
    public void setPreserveIndexOrder(boolean preserveIndexOrder) { this.preserveIndexOrder = preserveIndexOrder; }

    /**
     * Set instances folder for each experiment
     *
     * @param paths instance paths for each experiment
     */
    public void setPath(Map<String, String> paths) {
        this.path = paths;
    }

    /**
     * Get instances path for a given experiment
     *
     * @param experimentName experiment name
     * @return Instance path as a string
     */
    public String getPath(String experimentName) {
        return path.getOrDefault(experimentName, this.path.get("default"));
    }

    /**
     * Get instances paths for all experiments
     *
     * @return Instance path as a string
     */
    public Map<String, String> getPaths() {
        return path;
    }

    /**
     * Loads all instances in RAM before starting each experiment.
     * Can be disabled for example in problems where instances are huge in order to save some RAM.
     *
     * @return is preloading instances enabled?
     */
    public boolean isPreload() {
        return preload;
    }

    /**
     * Loads all instances in RAM before starting each experiment.
     * Can be disabled for example in problems where instances are huge in order to save some RAM.
     * Warning: Disabling it reverts instance solve order to instance load path (lexicographically)
     *
     * @param preload change preload configuration to the value given by this parameter
     */
    public void setPreload(boolean preload) {
        this.preload = preload;
    }

    public String getForSelection() {
        return forSelection;
    }

    public void setForSelection(String forSelection) {
        this.forSelection = forSelection;
    }

    public double getPreliminarPercentage() {
        return preliminarPercentage;
    }

    public void setPreliminarPercentage(double preliminarPercentage) {
        this.preliminarPercentage = preliminarPercentage;
    }

    public String getPreliminarOutputPath() {
        return preliminarOutputPath;
    }

    public void setPreliminarOutputPath(String preliminarOutputPath) {
        this.preliminarOutputPath = preliminarOutputPath;
    }
}
