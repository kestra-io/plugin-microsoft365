package io.kestra.plugin.microsoft365.teams.adaptivecards;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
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
class SendToUserTest {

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
    void sendCardToUserByEmail() throws Exception {
        var runContext = runContextFactory.of();

        stubChat();

        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .username(Property.ofValue("caller@company.com"))
            .password(Property.ofValue("mock-password"))
            .userEmail(Property.ofValue("oncall@company.com"))
            .card(Property.ofValue(CARD_JSON))
            .build();
        var output = task.run(runContext);

        var chat = postedChat();
        assertThat(chat.get("chatType").asText(), is("oneOnOne"));
        assertThat(chat.get("members").size(), is(2));
        assertThat(odataBind(chat, 0), is("https://graph.microsoft.com/v1.0/users('caller@company.com')"));
        assertThat(odataBind(chat, 1), is("https://graph.microsoft.com/v1.0/users('oncall@company.com')"));
        graph.verify(postRequestedFor(urlEqualTo("/v1.0/chats/19%3Achat-id%40unq.gbl.spaces/messages")));

        assertThat(output, is(notNullValue()));
        assertThat(output.getChatId(), is("19:chat-id@unq.gbl.spaces"));
        assertThat(output.getMessageId(), is("msg-id"));
    }

    @Test
    void sendCardToUserByIdWithQuoteEscapesODataBind() throws Exception {
        var runContext = runContextFactory.of();

        stubChat();

        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .username(Property.ofValue("caller'id"))
            .password(Property.ofValue("mock-password"))
            .userId(Property.ofValue("target'id"))
            .card(Property.ofValue(CARD_JSON))
            .build();
        task.run(runContext);

        var chat = postedChat();
        assertThat(odataBind(chat, 0), is("https://graph.microsoft.com/v1.0/users('caller''id')"));
        assertThat(odataBind(chat, 1), is("https://graph.microsoft.com/v1.0/users('target''id')"));
    }

    private static void stubChat() {
        graph.stubFor(post(urlEqualTo("/v1.0/chats")).willReturn(okJson("{\"id\":\"19:chat-id@unq.gbl.spaces\"}")));
        graph.stubFor(post(urlPathMatching("/v1.0/chats/.+/messages")).willReturn(okJson("{\"id\":\"msg-id\"}")));
    }

    private static JsonNode postedChat() throws Exception {
        var request = graph.findAll(postRequestedFor(urlEqualTo("/v1.0/chats"))).getFirst();
        return JacksonMapper.ofJson().readTree(request.getBodyAsString());
    }

    private static String odataBind(JsonNode chat, int member) {
        return chat.get("members").get(member).get("user@odata.bind").asText();
    }

    @Test
    void neitherUserIdNorEmailThrows() {
        var runContext = runContextFactory.of();
        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .card(Property.ofValue(CARD_JSON))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> task.run(runContext));
        assertThat(exception.getMessage(), containsString("Exactly one"));
    }

    @Test
    void bothUserIdAndEmailThrows() {
        var runContext = runContextFactory.of();
        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .userId(Property.ofValue("user-1"))
            .userEmail(Property.ofValue("oncall@company.com"))
            .card(Property.ofValue(CARD_JSON))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> task.run(runContext));
        assertThat(exception.getMessage(), containsString("Exactly one"));
    }

    @Test
    void blankUsernameThrows() {
        var runContext = runContextFactory.of();
        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .userEmail(Property.ofValue("oncall@company.com"))
            .card(Property.ofValue(CARD_JSON))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> task.run(runContext));
        assertThat(exception.getMessage(), containsString("delegated (username/password) authentication"));
    }

    @Test
    void usernameWithBlankPasswordAndClientSecretThrows() {
        var runContext = runContextFactory.of();
        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .clientSecret(Property.ofValue("mock-client-secret"))
            .username(Property.ofValue("caller@company.com"))
            .userEmail(Property.ofValue("oncall@company.com"))
            .card(Property.ofValue(CARD_JSON))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> task.run(runContext));
        assertThat(exception.getMessage(), containsString("delegated (username/password) authentication"));
    }

    @Test
    void selfChatThrows() {
        var runContext = runContextFactory.of();
        var task = SendToUser.builder()
            .tenantId(Property.ofValue("mock-tenant-id"))
            .clientId(Property.ofValue("mock-client-id"))
            .username(Property.ofValue("Oncall@Company.com"))
            .password(Property.ofValue("mock-password"))
            .userEmail(Property.ofValue("oncall@company.com"))
            .card(Property.ofValue(CARD_JSON))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> task.run(runContext));
        assertThat(exception.getMessage(), containsString("Cannot open a 1:1 chat with yourself"));
    }
}
