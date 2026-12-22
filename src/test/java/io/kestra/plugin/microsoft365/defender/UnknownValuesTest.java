package io.kestra.plugin.microsoft365.defender;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasEntry;

@KestraTest
class UnknownValuesTest extends AbstractDefenderTest {
    @Test
    void unknownEnumValuesAndFieldsAreKeptAsReturned() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(okJson("{\"id\":\"a1\",\"severity\":\"brandNewSeverity\",\"brandNewCount\":3}")));

        var output = withWireMock(GetAlert.builder()
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .alertId(Property.ofValue("a1"))
            .build())
            .run(runContext());

        assertThat(output.getAlert(), hasEntry("severity", "brandNewSeverity"));
        assertThat(output.getAlert(), hasEntry("brandNewCount", 3));
    }
}
