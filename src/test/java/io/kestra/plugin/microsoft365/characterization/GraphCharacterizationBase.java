package io.kestra.plugin.microsoft365.characterization;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.microsoft365.ProxySupport;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Pins the HTTP requests and task outputs of every Microsoft Graph call. Only {@link TestGraphClients} knows which
 * client runs them, so the expectations hold across client implementations.
 */
@KestraTest
abstract class GraphCharacterizationBase {
    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    protected RunContextFactory runContextFactory;

    private MockedStatic<ProxySupport> proxySupport;

    @BeforeEach
    void redirectGraphToWireMock() {
        proxySupport = Mockito.mockStatic(ProxySupport.class, invocation -> invocation.getMethod().getName().equals("graphClient")
            ? TestGraphClients.create(wm.baseUrl() + "/v1.0")
            : invocation.callRealMethod());
    }

    @AfterEach
    void restore() {
        proxySupport.close();
    }

    RunContext runContext() {
        return runContextFactory.of();
    }

    static String base() {
        return wm.baseUrl() + "/v1.0";
    }

    static ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    static ResponseDefinitionBuilder binary(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/octet-stream").withBody(body);
    }

    static String graphError(String code, String message) {
        return "{\"error\":{\"code\":\"%s\",\"message\":\"%s\"}}".formatted(code, message);
    }

    static void assertRequests(String... expected) {
        var actual = wm.getAllServeEvents().stream()
            .map(event -> event.getRequest().getMethod().getName() + " " + event.getRequest().getUrl())
            .toList();
        // Serve events can share a millisecond, so their order is not asserted
        assertThat(actual.stream().sorted().toList(), is(List.of(expected).stream().sorted().toList()));
    }

    static String body(String method, String path) {
        return wm.getAllServeEvents().stream()
            .map(event -> event.getRequest())
            .filter(request -> request.getMethod().getName().equals(method) && (request.getUrl().equals(path) || path.equals("/v1.0")))
            .findFirst()
            .orElseThrow()
            .getBodyAsString();
    }

    static void assertJson(String actual, String expected) throws IOException {
        assertThat(JacksonMapper.ofJson().readTree(actual), is(JacksonMapper.ofJson().readTree(expected)));
    }

    static void assertOutput(Object output, String expected) throws IOException {
        // Kestra renders dates in the JVM time zone, so pin it to keep the expectations stable across machines
        var mapper = JacksonMapper.ofJson().copy().setTimeZone(TimeZone.getTimeZone("UTC"));
        assertJson(mapper.writeValueAsString(output), expected);
    }

    // Trigger variables hold dates already rendered in the JVM time zone
    static Map<String, Object> utcDates(Map<String, Object> variables) {
        var copy = new HashMap<>(variables);
        copy.replaceAll((key, value) -> key.endsWith("DateTime") ? OffsetDateTime.parse((String) value).toInstant().toString() : value);
        return copy;
    }

    static String read(RunContext runContext, URI uri) throws IOException {
        try (var stream = runContext.storage().getFile(uri)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static String store(RunContext runContext, String content) throws IOException {
        return runContext.storage().putFile(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), "file.txt").toString();
    }
}
