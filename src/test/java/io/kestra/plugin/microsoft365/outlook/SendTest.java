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
import java.util.Base64;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@KestraTest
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

    @BeforeEach
    void acceptMails() {
        graph.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(202)));
    }

    @AfterEach
    void restoreGraph() {
        redirect.close();
    }

    @Inject
    private RunContextFactory runContextFactory;

    // ---- Mock constants ----
    private static final String MOCK_TENANT_ID = "mock-tenant-id";
    private static final String MOCK_CLIENT_ID = "mock-client-id";
    private static final String MOCK_CLIENT_SECRET = "mock-client-secret";
    private static final String MOCK_FROM_EMAIL = "sender@example.com";

    @Test
    void sendSimpleEmail() throws Exception {
        RunContext runContext = runContextFactory.of();

        List<String> toRecipients = List.of("recipient@example.com");
        String subject = "Test Subject";
        String body = "<h1>Hello from Kestra</h1>";

        Send task = Send.builder()
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .from(Property.ofValue(MOCK_FROM_EMAIL))
            .to(Property.ofValue(toRecipients))
            .subject(Property.ofValue(subject))
            .body(Property.ofValue(body))
            .bodyType(Property.ofValue("Html"))
            .build();

        Send.Output output = task.run(runContext);

        assertThat(output, is(notNullValue()));
        assertThat(output.getSubject(), is(subject));
        assertThat(output.getToCount(), is(1));
        assertThat(output.getCcCount(), is(0));
        assertThat(output.getBccCount(), is(0));
        assertThat(output.getBodyType(), is("Html"));
    }

    @Test
    void sendEmailWithCcAndBcc() throws Exception {
        RunContext runContext = runContextFactory.of();

        List<String> toRecipients = Arrays.asList("recipient1@example.com", "recipient2@example.com");
        List<String> ccRecipients = List.of("cc@example.com");
        List<String> bccRecipients = Arrays.asList("bcc1@example.com", "bcc2@example.com");
        String subject = "Test with CC and BCC";
        String body = "Plain text body content";

        Send task = Send.builder()
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .from(Property.ofValue(MOCK_FROM_EMAIL))
            .to(Property.ofValue(toRecipients))
            .cc(Property.ofValue(ccRecipients))
            .bcc(Property.ofValue(bccRecipients))
            .subject(Property.ofValue(subject))
            .body(Property.ofValue(body))
            .bodyType(Property.ofValue("Text"))
            .build();

        Send.Output output = task.run(runContext);

        assertThat(output, is(notNullValue()));
        assertThat(output.getSubject(), is(subject));
        assertThat(output.getToCount(), is(2));
        assertThat(output.getCcCount(), is(1));
        assertThat(output.getBccCount(), is(2));
        assertThat(output.getBodyType(), is("Text"));
    }

    @Test
    void sendEmailWithDefaultBodyType() throws Exception {
        RunContext runContext = runContextFactory.of();

        List<String> toRecipients = List.of("recipient@example.com");
        String subject = "Test Default Body Type";
        String body = "Body content without explicit type";

        Send task = Send.builder()
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .from(Property.ofValue(MOCK_FROM_EMAIL))
            .to(Property.ofValue(toRecipients))
            .subject(Property.ofValue(subject))
            .body(Property.ofValue(body))
            .build();

        Send.Output output = task.run(runContext);

        assertThat(output, is(notNullValue()));
        assertThat(output.getSubject(), is(subject));
        assertThat(output.getToCount(), is(1));
        assertThat(output.getBodyType(), is("Html")); // Default value
    }

    @Test
    void sendEmailMultipleRecipients() throws Exception {
        RunContext runContext = runContextFactory.of();

        List<String> toRecipients = Arrays.asList(
            "recipient1@example.com",
            "recipient2@example.com",
            "recipient3@example.com"
        );
        String subject = "Broadcast Message";
        String body = "This is a broadcast email";

        Send task = Send.builder()
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .from(Property.ofValue(MOCK_FROM_EMAIL))
            .to(Property.ofValue(toRecipients))
            .subject(Property.ofValue(subject))
            .body(Property.ofValue(body))
            .bodyType(Property.ofValue("Html"))
            .build();

        Send.Output output = task.run(runContext);

        assertThat(output, is(notNullValue()));
        assertThat(output.getToCount(), is(3));
        assertThat(output.getCcCount(), is(0));
        assertThat(output.getBccCount(), is(0));
    }

    @Test
    void sendEmailWithAttachment() throws Exception {
        var runContext = runContextFactory.of();
        var attachmentContent = "col1,col2\nvalue1,value2\n";
        var attachmentUri = runContext.storage().putFile(
            new ByteArrayInputStream(attachmentContent.getBytes(StandardCharsets.UTF_8)),
            "report.csv"
        );

        var attachments = new ArrayList<Map<String, Object>>();
        attachments.add(Map.of(
            "name", "report.csv",
            "uri", attachmentUri.toString(),
            "contentType", "text/csv"
        ));

        var task = Send.builder()
            .tenantId(Property.ofValue(MOCK_TENANT_ID))
            .clientId(Property.ofValue(MOCK_CLIENT_ID))
            .clientSecret(Property.ofValue(MOCK_CLIENT_SECRET))
            .from(Property.ofValue(MOCK_FROM_EMAIL))
            .to(Property.ofValue(List.of("recipient@example.com")))
            .subject(Property.ofValue("Report"))
            .body(Property.ofValue("Please find attached report"))
            .attachments(Property.ofValue(attachments))
            .build();
        var output = task.run(runContext);

        graph.verify(postRequestedFor(urlEqualTo("/v1.0/users/sender%40example.com/sendMail"))
            .withRequestBody(matchingJsonPath("$.Message.attachments[0]['@odata.type']", equalTo("#microsoft.graph.fileAttachment")))
            .withRequestBody(matchingJsonPath("$.Message.attachments[0].name", equalTo("report.csv")))
            .withRequestBody(matchingJsonPath("$.Message.attachments[0].contentType", equalTo("text/csv")))
            .withRequestBody(matchingJsonPath("$.Message.attachments[0].contentBytes",
                equalTo(Base64.getEncoder().encodeToString(attachmentContent.getBytes(StandardCharsets.UTF_8))))));

        assertThat(output, is(notNullValue()));
        assertThat(output.getSubject(), is("Report"));
        assertThat(output.getToCount(), is(1));
    }
}
