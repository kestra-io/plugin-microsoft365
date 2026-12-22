package io.kestra.plugin.microsoft365.sharepoint;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.GraphRedirect;
import io.kestra.plugin.microsoft365.ProxySupport;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.MockedStatic;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class DownloadTest {
    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    private MockedStatic<ProxySupport> redirect;

    @BeforeEach
    void redirect() {
        redirect = GraphRedirect.to(graph.baseUrl());
    }

    @AfterEach
    void restore() {
        redirect.close();
    }

    @Test
    void shouldReportAMissingItemFromTheMetadataCall() {
        graph.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(404)));

        var exception = assertThrows(IllegalArgumentException.class, () -> task().run(runContextFactory.of()));

        assertThat(exception.getMessage(), containsString("missing-item"));
        assertThat(exception.getMessage(), containsString("not found"));
    }

    @Test
    void shouldFailClearlyWhenNoContentStream() {
        graph.stubFor(get(anyUrl()).willReturn(okJson("{\"id\":\"missing-item\",\"name\":\"a.txt\"}")));
        graph.stubFor(get(urlPathMatching(".*/content")).willReturn(noContent()));

        var exception = assertThrows(IllegalStateException.class, () -> task().run(runContextFactory.of()));

        assertThat(exception.getMessage(), containsString("no content stream"));
        assertThat(exception.getMessage(), containsString("missing-item"));
    }

    private static Download task() {
        return Download.builder()
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1"))
            .itemId(Property.ofValue("missing-item"))
            .build();
    }
}
