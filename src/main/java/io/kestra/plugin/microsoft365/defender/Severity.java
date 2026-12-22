package io.kestra.plugin.microsoft365.defender;


public enum Severity implements GraphEnum {
    INFORMATIONAL("informational"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    private final String graphValue;

    Severity(String graphValue) {
        this.graphValue = graphValue;
    }

    @Override
    public String toGraph() {
        return graphValue;
    }
}
