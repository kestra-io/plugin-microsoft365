package io.kestra.plugin.microsoft365.sharepoint;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.GraphRedirect;
import io.kestra.plugin.microsoft365.ProxySupport;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

@KestraTest
class ListTest {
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

    @ParameterizedTest
    @CsvSource({
        "FETCH, 2, 2, false, false",
        "FETCH_ONE, 2, 1, true, false",
        "FETCH_ONE, 0, 0, false, false",
        "STORE, 2, 2, false, true",
        "NONE, 2, 0, false, false",
        "FETCH, 0, 0, false, false"
    })
    void fetchTypes(FetchType fetchType, int items, int size, boolean hasItem, boolean hasUri) throws Exception {
        var value = items == 0 ? "" : "{\"id\":\"file-1\",\"name\":\"a.txt\",\"file\":{}},{\"id\":\"folder-1\",\"name\":\"sub\",\"folder\":{}}";
        graph.stubFor(get(anyUrl()).willReturn(okJson("{\"value\":[%s]}".formatted(value))));

        var output = io.kestra.plugin.microsoft365.sharepoint.List.builder()
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1"))
            .fetchType(Property.ofValue(fetchType))
            .build()
            .run(runContextFactory.of());

        assertThat(output.getSize(), is(size));
        assertThat(output.getItem() != null, is(hasItem));
        assertThat(output.getUri() != null, is(hasUri));
        if (!hasUri) {
            assertThat(output.getItems(), hasSize(size));
        }
    }
}
