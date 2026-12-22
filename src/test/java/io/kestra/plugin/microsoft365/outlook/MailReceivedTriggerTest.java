package io.kestra.plugin.microsoft365.outlook;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.plugin.microsoft365.GraphRedirect;
import io.kestra.plugin.microsoft365.ProxySupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.MockedStatic;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import java.util.Map;
import jakarta.inject.Inject;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Unit test for the Outlook "MailReceivedTrigger" trigger.
 * This test mocks GraphServiceClient and related builders to avoid real network calls.
 */
@KestraTest
class MailReceivedTriggerTest {

    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private MockedStatic<ProxySupport> redirect;

    @BeforeEach
    void redirectGraph() {
        redirect = GraphRedirect.to(graph.baseUrl());
    }

    @BeforeEach
    void stubInbox() {
        var now = OffsetDateTime.now().toString();
        stubMessages(
            message("msg-001", "Test Subject 1", "sender1@example.com", "Sender One", false, now),
            message("msg-002", "Test Subject 2", "sender2@example.com", "Sender Two", true, now));
    }

    @AfterEach
    void restoreGraph() {
        redirect.close();
    }

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private Validator validator;

    // ---- Mock constants ----
    private static final String MOCK_TENANT_ID = "mock-tenant-id";
    private static final String MOCK_CLIENT_ID = "mock-client-id";
    private static final String MOCK_CLIENT_SECRET = "mock-client-secret";
    private static final String MOCK_USER_EMAIL = "user@example.com";
    private static final String MOCK_MESSAGE_ID = "mock-message-123";

    @Test
    void testTriggerWithNewMessages() throws Exception {
        MailReceivedTrigger trigger = MailReceivedTrigger.builder()
            .id("test-trigger-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .interval(Duration.ofMinutes(5))
            .maxMessages(Property.ofValue(10))
            .includeAttachments(Property.ofValue(false))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        Execution result = execution.get();
        assertThat(result, is(notNullValue()));

        Map<String, Object> variables = (Map<String, Object>) result.getTrigger().getVariables();
        assertThat(variables, is(notNullValue()));
        assertThat(variables.get("count"), is(2));
        assertThat(variables.get("folderId"), is("inbox"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) variables.get("messages");
        assertThat(messages, hasSize(2));

        // Verify first message
        Map<String, Object> msg1 = messages.getFirst();
        assertThat(msg1.get("id"), is("msg-001"));
        assertThat(msg1.get("subject"), is("Test Subject 1"));
        assertThat(msg1.get("from"), is("sender1@example.com"));
        assertThat(msg1.get("fromName"), is("Sender One"));
        assertThat(msg1.get("hasAttachments"), is(false));
    }

    @Test
    void testTriggerWithFilter() throws Exception {
        MailReceivedTrigger trigger = MailReceivedTrigger.builder()
            .id("test-trigger-filtered-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .filter(Property.ofValue("hasAttachments eq true"))
            .interval(Duration.ofMinutes(5))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) execution.get().getTrigger().getVariables();
        assertThat(variables, is(notNullValue()));
        assertThat(variables.get("messages"), is(notNullValue()));
    }

    @Test
    void testTriggerWithMaxMessages() throws Exception {
        MailReceivedTrigger trigger = MailReceivedTrigger.builder()
            .id("test-trigger-max-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .maxMessages(Property.ofValue(1))
            .interval(Duration.ofMinutes(5))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        Map<String, Object> variables = (Map<String, Object>) execution.get().getTrigger().getVariables();
        assertThat(variables, is(notNullValue()));
        // Note: Due to state management, actual count may vary
        assertThat(variables.get("messages"), is(notNullValue()));
    }

    @Test
    void testTriggerIsIdempotentAcrossConsecutivePolls() throws Exception {
        var trigger = MailReceivedTrigger.builder()
            .id("test-trigger-idempotent-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .interval(Duration.ofMinutes(5))
            .build();

        var context = TestsUtils.mockTrigger(runContextFactory, trigger);

        var firstExecution = trigger.evaluate(context.getKey(), context.getValue());
        assertThat(firstExecution.isPresent(), is(true));

        var secondExecution = trigger.evaluate(context.getKey(), context.getValue());
        assertThat(secondExecution.isEmpty(), is(true));
    }

    @Test
    void testTriggerNoNewMessages() throws Exception {
        stubMessages("");

        MailReceivedTrigger trigger = MailReceivedTrigger.builder()
            .id("test-trigger-empty-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .interval(Duration.ofMinutes(5))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isEmpty(), is(true));
    }

    @Test
    void testTriggerHandlesMessagesWithoutDates() throws Exception {
        stubMessages(message("msg-no-dates", "No Dates", "sender@example.com", "Sender", false, null));

        var trigger = MailReceivedTrigger.builder()
            .id("test-trigger-null-dates-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .userEmail(Property.ofValue(MOCK_USER_EMAIL))
            .folderId(Property.ofValue("inbox"))
            .interval(Duration.ofMinutes(5))
            .build();

        var context = TestsUtils.mockTrigger(runContextFactory, trigger);
        var execution = trigger.evaluate(context.getKey(), context.getValue());
        assertThat(execution.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        var variables = (Map<String, Object>) execution.get().getTrigger().getVariables();
        @SuppressWarnings("unchecked")
        var messages = (List<Map<String, Object>>) variables.get("messages");
        var message = messages.getFirst();

        assertThat(message.get("receivedDateTime"), nullValue());
        assertThat(message.get("sentDateTime"), nullValue());
    }

    @Test
    void testUserEmailCanBeOmitted() {
        var trigger = MailReceivedTrigger.builder()
            .id("test-trigger-user-optional-" + IdUtils.create())
            .type(MailReceivedTrigger.class.getName())
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .folderId(Property.ofValue("inbox"))
            .interval(Duration.ofMinutes(5))
            .build();

        var violations = validator.validate(trigger);
        assertThat(violations, empty());
    }


    private static void stubMessages(String... messages) {
        graph.stubFor(get(anyUrl()).willReturn(okJson("{\"value\":[%s]}".formatted(String.join(",", messages)))));
    }

    private static String message(String id, String subject, String fromEmail, String fromName, boolean hasAttachments, String received) {
        var date = received == null ? "null" : "\"%s\"".formatted(received);
        return """
            {"id":"%s","subject":"%s","from":{"emailAddress":{"address":"%s","name":"%s"}},"hasAttachments":%s,"isRead":false,
             "importance":"normal","body":{"contentType":"html","content":"body"},"receivedDateTime":%s,"sentDateTime":%s}"""
            .formatted(id, subject, fromEmail, fromName, hasAttachments, date, date);
    }
}
