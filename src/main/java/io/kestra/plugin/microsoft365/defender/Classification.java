package io.kestra.plugin.microsoft365.defender;


public enum Classification implements GraphEnum {
    UNKNOWN("unknown"),
    FALSE_POSITIVE("falsePositive"),
    TRUE_POSITIVE("truePositive"),
    INFORMATIONAL_EXPECTED_ACTIVITY("informationalExpectedActivity");

    private final String graphValue;

    Classification(String graphValue) {
        this.graphValue = graphValue;
    }

    @Override
    public String toGraph() {
        return graphValue;
    }
}
