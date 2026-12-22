package io.kestra.plugin.microsoft365.defender;

public enum AlertStatus implements GraphEnum {
    NEW("new"),
    IN_PROGRESS("inProgress"),
    RESOLVED("resolved");

    private final String graphValue;

    AlertStatus(String graphValue) {
        this.graphValue = graphValue;
    }

    @Override
    public String toGraph() {
        return graphValue;
    }
}
