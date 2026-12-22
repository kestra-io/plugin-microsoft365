package io.kestra.plugin.microsoft365.characterization;

import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.microsoft365.defender.*;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefenderCharacterizationTest extends GraphCharacterizationBase {
    static final String ALERT = """
        {"@odata.type":"#microsoft.graph.security.alert","id":"a1","title":"T","severity":"high","status":"inProgress",
         "classification":null,"determination":"malware","serviceSource":"microsoftDefenderForEndpoint",
         "createdDateTime":"2026-10-24T10:00:00.1200000Z","lastUpdateDateTime":"2026-10-24T10:00:00.1234567Z","resolvedDateTime":"2026-10-24T11:00:00+00:00",
         "comments":[{"@odata.type":"#microsoft.graph.security.alertComment","comment":"c","createdByDisplayName":"x","createdDateTime":"2026-10-24T10:00:00.5000000Z"}],
         "mitreTechniques":["T1059"],"recommendedActions":"","systemTags":[],"additionalDataProperty":{"a":"b","n":null},
         "someNewField":"kept","someNewNull":null,
         "evidence":[{"@odata.type":"#microsoft.graph.security.deviceEvidence","deviceDnsName":"host-1","createdDateTime":"2026-10-24T10:00:00.0000000Z",
           "loggedOnUsers":[{"accountName":"u","domainName":null}],"roles":["attacked"],"riskScore":null,"remediationStatus":"none"}]}""";

    // As today: nulls are dropped at any depth, the top-level @odata.type is removed and dates are re-rendered
    static final String ALERT_OUTPUT = """
        {"id":"a1","title":"T","severity":"high","status":"inProgress","determination":"malware","serviceSource":"microsoftDefenderForEndpoint",
         "createdDateTime":"2026-10-24T10:00:00.12Z","lastUpdateDateTime":"2026-10-24T10:00:00.1234567Z","resolvedDateTime":"2026-10-24T11:00:00Z",
         "comments":[{"@odata.type":"#microsoft.graph.security.alertComment","comment":"c","createdByDisplayName":"x","createdDateTime":"2026-10-24T10:00:00.5Z"}],
         "mitreTechniques":["T1059"],"recommendedActions":"","systemTags":[],"additionalDataProperty":{"a":"b"},"someNewField":"kept",
         "evidence":[{"@odata.type":"#microsoft.graph.security.deviceEvidence","deviceDnsName":"host-1","createdDateTime":"2026-10-24T10:00:00Z",
           "loggedOnUsers":[{"accountName":"u"}],"roles":["attacked"],"remediationStatus":"none"}]}""";

    @Test
    void listAlerts() throws Exception {
        wm.stubFor(get(urlPathEqualTo("/v1.0/security/alerts_v2"))
            .willReturn(json(200, "{\"value\":[%s],\"@odata.nextLink\":\"%s/next?$skiptoken=2\"}".formatted(ALERT, base()))));
        wm.stubFor(get(urlPathEqualTo("/v1.0/next")).willReturn(json(200, "{\"value\":[%s]}".formatted(ALERT))));

        var output = ListAlerts.builder().id(IdUtils.create()).type(ListAlerts.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .filter(Property.ofValue("title eq 'a b&c+d'")).status(Property.ofValue(AlertStatus.IN_PROGRESS)).severity(Property.ofValue(Severity.HIGH))
            .top(Property.ofValue(10))
            .build().run(runContext());

        assertRequests(
            "GET /v1.0/security/alerts_v2?$filter=%28title%20eq%20%27a%20b%26c%2Bd%27%29%20and%20%28severity%20eq%20%27high%27%29%20and%20%28status%20eq%20%27inProgress%27%29&$top=10",
            "GET /v1.0/next?$skiptoken=2"
        );
        assertOutput(output, "{\"alerts\":[%1$s,%1$s],\"count\":2}".formatted(ALERT_OUTPUT));
    }

    @Test
    void getAndUpdateAlert() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, ALERT)));
        wm.stubFor(patch(anyUrl()).willReturn(json(200, ALERT)));

        var got = GetAlert.builder().id(IdUtils.create()).type(GetAlert.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .alertId(Property.ofValue("da/1"))
            .build().run(runContext());
        UpdateAlert.builder().id(IdUtils.create()).type(UpdateAlert.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .alertId(Property.ofValue("a1")).status(Property.ofValue(AlertStatus.RESOLVED))
            .classification(Property.ofValue(Classification.INFORMATIONAL_EXPECTED_ACTIVITY))
            .determination(Property.ofValue(Determination.LINE_OF_BUSINESS_APPLICATION)).assignedTo(Property.ofValue("u@example.com"))
            .build().run(runContext());

        assertRequests("GET /v1.0/security/alerts_v2/da%2F1", "PATCH /v1.0/security/alerts_v2/a1");
        assertJson(body("PATCH", "/v1.0"), """
            {"status":"resolved","classification":"informationalExpectedActivity",
             "determination":"lineOfBusinessApplication","assignedTo":"u@example.com"}""");
        assertOutput(got, "{\"alert\":%s}".formatted(ALERT_OUTPUT));
    }

    @Test
    void incidents() throws Exception {
        var incident = """
            {"@odata.type":"#microsoft.graph.security.incident","id":"42","displayName":"I","status":"active","severity":"low","priorityScore":12,
             "createdDateTime":"2026-10-24T10:00:00Z","lastUpdateDateTime":"2026-10-24T10:00:00Z","customTags":["a"],"assignedTo":null}""";
        var expected = """
            {"id":"42","displayName":"I","status":"active","severity":"low","priorityScore":12,
             "createdDateTime":"2026-10-24T10:00:00Z","lastUpdateDateTime":"2026-10-24T10:00:00Z","customTags":["a"]}""";
        wm.stubFor(get(urlPathEqualTo("/v1.0/security/incidents")).willReturn(json(200, "{\"value\":[%s]}".formatted(incident))));
        wm.stubFor(get(urlPathEqualTo("/v1.0/security/incidents/42")).willReturn(json(200, incident)));
        wm.stubFor(patch(anyUrl()).willReturn(json(200, incident)));
        wm.stubFor(post(anyUrl()).willReturn(json(200, "{\"value\":[{\"comment\":\"done\"}]}")));

        var listed = ListIncidents.builder().id(IdUtils.create()).type(ListIncidents.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .expandAlerts(Property.ofValue(true)).status(Property.ofValue(IncidentStatus.AWAITING_ACTION))
            .build().run(runContext());
        var got = GetIncident.builder().id(IdUtils.create()).type(GetIncident.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .incidentId(Property.ofValue("42")).expandAlerts(Property.ofValue(true))
            .build().run(runContext());
        UpdateIncident.builder().id(IdUtils.create()).type(UpdateIncident.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .incidentId(Property.ofValue("42")).status(Property.ofValue(IncidentStatus.RESOLVED))
            .customTags(Property.ofValue(List.of())).comment(Property.ofValue("done"))
            .build().run(runContext());

        assertRequests(
            "GET /v1.0/security/incidents?$expand=alerts&$filter=status%20eq%20%27awaitingAction%27&$top=50",
            "GET /v1.0/security/incidents/42?$expand=alerts",
            "PATCH /v1.0/security/incidents/42",
            "POST /v1.0/security/incidents/42/comments",
            "GET /v1.0/security/incidents/42"
        );
        assertJson(body("PATCH", "/v1.0"), "{\"status\":\"resolved\",\"customTags\":[]}");
        assertJson(body("POST", "/v1.0"), "{\"comment\":\"done\"}");
        assertOutput(listed, "{\"incidents\":[%s],\"count\":1}".formatted(expected));
        assertOutput(got, "{\"incident\":%s}".formatted(expected));
    }

    @Test
    void huntingQuery() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(json(200, """
            {"schema":[{"name":"Timestamp","type":"DateTime"},{"name":"Big","type":"Int64"},{"name":"Name","type":"String"},{"name":"Score","type":"Double"}],
             "results":[{"Timestamp":"2026-10-24T10:00:00.1234567Z","Big":9007199254740993,"Name":"n","Score":1.5,"Empty":null,"RawDateTime":"2026-10-24T10:00:00.1200000+00:00","Dyn":{"a":null,"b":[1.5,"x"]}}]}""")));

        var output = HuntingQuery.builder().id(IdUtils.create()).type(HuntingQuery.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .query(Property.ofValue("DeviceEvents | take 1")).timespan(Property.ofValue(Duration.ofDays(3))).fetchType(Property.ofValue(FetchType.FETCH))
            .build().run(runContext());

        assertRequests("POST /v1.0/security/microsoft.graph.security.runHuntingQuery");
        assertJson(body("POST", "/v1.0"), "{\"query\":\"DeviceEvents | take 1\",\"timespan\":\"P3D\"}");
        assertOutput(output, """
            {"schema":[{"name":"Timestamp","type":"DateTime"},{"name":"Big","type":"Int64"},{"name":"Name","type":"String"},{"name":"Score","type":"Double"}],
             "rows":[{"Timestamp":"2026-10-24T10:00:00.123456700Z","Big":9007199254740993,"Name":"n","Score":1.5,"RawDateTime":"2026-10-24T10:00:00.1200000+00:00","Dyn":{"b":[1.5,"x"]}}],"count":1}""");
    }

    @Test
    void errorMessages() {
        var task = GetAlert.builder().id(IdUtils.create()).type(GetAlert.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .alertId(Property.ofValue("a1")).build();

        wm.stubFor(get(anyUrl()).willReturn(json(404, graphError("NotFound", "No alert"))));
        assertThat(assertThrows(IllegalStateException.class, () -> task.run(runContext())).getMessage(),
            is("Not found while trying to get alert 'a1' (HTTP 404). NotFound: No alert"));

        wm.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(409)));
        assertThat(assertThrows(IllegalStateException.class, () -> task.run(runContext())).getMessage(), is("Microsoft Graph error while trying to get alert 'a1' (HTTP 409). service returned status code409 but no response body was found"));
    }
}
