package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.core.type.TypeReference;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.FileSerde;
import io.kestra.core.serializers.JacksonMapper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.BufferedInputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

// Real Graph SDK client against WireMock (no token call), so tests check the actual requests and the parsing of the responses
abstract class AbstractGraphApiTest {
    static final String GRAPH = "/v1.0";

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    protected RunContextFactory runContextFactory;

    static GraphServiceClient wireMockClient() {
        var client = new GraphServiceClient(new AnonymousAuthenticationProvider());
        client.getRequestAdapter().setBaseUrl("%s%s".formatted(wm.baseUrl(), GRAPH));
        return client;
    }

    static <T extends AbstractGraphApiTask> T withWireMock(T task) throws Exception {
        var spied = spy(task);
        doReturn(wireMockClient()).when(spied).graphClient(any());
        return spied;
    }

    RunContext runContext() {
        return runContextFactory.of(Map.of());
    }

    /**
     * A templated property deserialized like in a flow. {@code Property.ofValue()} cannot be used for expressions:
     * since Kestra 2.x, a property built from a value is returned as is, without being rendered.
     */
    static Property<Map<String, Object>> template(Map<String, Object> template) {
        return JacksonMapper.ofJson().convertValue(template, new TypeReference<>() {});
    }

    /** Reads an ION file of internal storage, text (Kestra 1.x) or binary (Kestra 2.x). */
    static List<Map<String, Object>> readIon(RunContext runContext, URI uri) throws Exception {
        try (var in = new BufferedInputStream(runContext.storage().getFile(uri), FileSerde.BUFFER_SIZE)) {
            return FileSerde.readAll(in, new TypeReference<Map<String, Object>>() {}).collectList().block();
        }
    }
}
