package io.kestra.plugin.microsoft365.teams.adaptivecards;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.microsoft365.GraphRedirect;
import io.kestra.plugin.microsoft365.ProxySupport;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.MockedStatic;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;



@KestraTest
@Execution(ExecutionMode.SAME_THREAD)
class SendTest {

    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private MockedStatic<ProxySupport> redirect;

    @BeforeEach
    void redirectGraph() {
        redirect = GraphRedirect.to(graph.baseUrl());
    }

    @AfterEach
    void restoreGraph() {
        redirect.close();
    }

    @Inject
    private RunContextFactory runContextFactory;

    private static final String CARD_JSON = """
        {"type": "AdaptiveCard", "version": "1.4", "body": []}""";

    @Test
    void sendCardToChannel() throws Exception {
        RunContext runContext = runContextFactory.of();

        graph.stubFor(post(anyUrl()).willReturn(okJson("{\"id\":\"19:message-id@thread.tacv2\",\"createdDateTime\":\"2026-07-23T10:15:30Z\"}")));

        var task = Send.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .teamId(Property.ofValue("team-1"))
            .channelId(Property.ofValue("channel-1"))
            .card(Property.ofValue(CARD_JSON))
            .build();
        var output = task.run(runContext);

        var request = graph.getAllServeEvents().getFirst().getRequest();
        assertThat(request.getUrl(), is("/v1.0/teams/team-1/channels/channel-1/messages"));
        var posted = JacksonMapper.ofJson().readTree(request.getBodyAsString());
        var attachment = posted.at("/attachments/0");
        assertThat(posted.at("/attachments").size(), is(1));
        assertThat(attachment.get("contentType").asText(), is("application/vnd.microsoft.card.adaptive"));
        assertThat(attachment.get("content").asText(), is(CARD_JSON));
        assertThat(posted.at("/body/content").asText(), containsString(attachment.get("id").asText()));

        assertThat(output, is(notNullValue()));
        assertThat(output.getMessageId(), is("19:message-id@thread.tacv2"));
        assertThat(output.getCreatedDateTime(), is("2026-07-23T10:15:30Z"));
    }

    @Test
    void invalidCardJsonThrows() {
        var runContext = runContextFactory.of();

        var task = Send.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .teamId(Property.ofValue("team-1"))
            .channelId(Property.ofValue("channel-1"))
            .card(Property.ofValue("not-json"))
            .build();

        assertThrows(Exception.class, () -> task.run(runContext));
    }
}
