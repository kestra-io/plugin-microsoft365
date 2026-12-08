package io.kestra.plugin.microsoft365.graph;

public enum ApiVersion {
    V1_0("v1.0"),
    BETA("beta");

    private final String segment;

    ApiVersion(String segment) {
        this.segment = segment;
    }

    public String segment() {
        return segment;
    }
}
