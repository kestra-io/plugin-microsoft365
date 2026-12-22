package io.kestra.plugin.microsoft365.defender;


public enum Determination implements GraphEnum {
    UNKNOWN("unknown"),
    APT("apt"),
    MALWARE("malware"),
    SECURITY_PERSONNEL("securityPersonnel"),
    SECURITY_TESTING("securityTesting"),
    UNWANTED_SOFTWARE("unwantedSoftware"),
    OTHER("other"),
    MULTI_STAGED_ATTACK("multiStagedAttack"),
    COMPROMISED_ACCOUNT("compromisedAccount"),
    PHISHING("phishing"),
    MALICIOUS_USER_ACTIVITY("maliciousUserActivity"),
    NOT_MALICIOUS("notMalicious"),
    NOT_ENOUGH_DATA_TO_VALIDATE("notEnoughDataToValidate"),
    CONFIRMED_ACTIVITY("confirmedActivity"),
    LINE_OF_BUSINESS_APPLICATION("lineOfBusinessApplication");

    private final String graphValue;

    Determination(String graphValue) {
        this.graphValue = graphValue;
    }

    @Override
    public String toGraph() {
        return graphValue;
    }
}
