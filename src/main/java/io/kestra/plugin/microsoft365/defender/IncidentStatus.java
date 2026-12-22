package io.kestra.plugin.microsoft365.defender;

public enum IncidentStatus implements GraphEnum {
    ACTIVE("active"),
    IN_PROGRESS("inProgress"),
    RESOLVED("resolved"),
    REDIRECTED("redirected"),
    AWAITING_ACTION("awaitingAction");

    private final String graphValue;

    IncidentStatus(String graphValue) {
        this.graphValue = graphValue;
    }

    @Override
    public String toGraph() {
        return graphValue;
    }
}
