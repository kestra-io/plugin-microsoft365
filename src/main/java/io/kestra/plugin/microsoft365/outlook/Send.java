package io.kestra.plugin.microsoft365.outlook;

import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.GraphClient;
import java.util.LinkedHashMap;
import java.util.Locale;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.slf4j.Logger;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Send email via Microsoft Graph",
    description = "Sends an email with optional CC/BCC, HTML or text body, and attachments from Kestra storage. Requires Microsoft Graph permission Mail.Send (application)."
)
@Plugin(
    examples = {
        @Example(
            title = "Send a simple email",
            full = true,
            code = """
                id: send_outlook_email
                namespace: company.team

                tasks:
                  - id: send_email
                    type: io.kestra.plugin.microsoft365.outlook.Send
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    from: "sender@example.com"
                    to:
                      - "recipient@example.com"
                    subject: "Hello from Kestra"
                    body: "<h1>Hello!</h1><p>This email was sent from a Kestra workflow.</p>"
                    bodyType: "Html"
                """
        ),
        @Example(
            title = "Send email with CC, BCC, and plain text",
            full = true,
            code = """
                id: send_detailed_email
                namespace: company.team

                tasks:
                  - id: send_email
                    type: io.kestra.plugin.microsoft365.outlook.Send
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    from: "sender@example.com"
                    to:
                      - "primary@example.com"
                    cc:
                      - "cc1@example.com"
                      - "cc2@example.com"
                    bcc:
                      - "bcc@example.com"
                    subject: "Important Notification"
                    body: "This is a plain text email sent from Kestra workflow."
                    bodyType: "Text"
                """
        ),
        @Example(
            title = "Send email with an attachment",
            full = true,
            code = """
                id: send_email_with_attachment
                namespace: company.team

                inputs:
                  - id: report_uri
                    type: STRING

                tasks:
                  - id: send_email
                    type: io.kestra.plugin.microsoft365.outlook.Send
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    from: "sender@example.com"
                    to:
                      - "recipient@example.com"
                    subject: "Weekly report"
                    body: "See attached report."
                    attachments:
                      - name: "report.csv"
                        uri: "{{ inputs.report_uri }}"
                        contentType: "text/csv"
                """
        ),
        @Example(
            title = "Send an email through an authenticated HTTP proxy",
            full = true,
            code = """
                id: send_email_via_proxy
                namespace: company.team

                tasks:
                  - id: send_email
                    type: io.kestra.plugin.microsoft365.outlook.Send
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    proxy:
                      type: HTTP
                      address: proxy.example.com
                      port: 3128
                      username: "{{ secret('PROXY_USERNAME') }}"
                      password: "{{ secret('PROXY_PASSWORD') }}"
                    from: "sender@example.com"
                    to:
                      - "recipient@example.com"
                    subject: "Hello from Kestra"
                    body: "Sent through a proxy."
                    bodyType: "Text"
                """
        )
    }
)
public class Send extends AbstractMicrosoftGraphIdentityConnection implements RunnableTask<Send.Output> {

    @Schema(
        title = "To recipients",
        description = "Email addresses for To"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<List<String>> to;

    @Schema(
        title = "CC recipients",
        description = "Email addresses for CC"
    )
    @PluginProperty(group = "advanced")
    private Property<List<String>> cc;

    @Schema(
        title = "BCC recipients",
        description = "Email addresses for BCC"
    )
    @PluginProperty(group = "advanced")
    private Property<List<String>> bcc;

    @Schema(
        title = "Email subject",
        description = "Subject line"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> subject;

    @Schema(
        title = "Email body",
        description = "Body content"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> body;

    @Schema(
        title = "Body type",
        description = "Content type for body (Html or Text); defaults to Html"
    )
    @PluginProperty(group = "advanced")
    private Property<String> bodyType;

    @Schema(
        title = "From address",
        description = "Sender mailbox address used for Graph `sendMail`"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> from;

    @Schema(
        title = "Email attachments",
        description = "Attachments sourced from Kestra internal storage",
        anyOf = {List.class, String.class}
    )
    private Property<Object> attachments;

    @Override
    public Output run(RunContext runContext) throws Exception {
        Logger logger = runContext.logger();

        GraphClient graphClient = this.createGraphClient(runContext);

        // Render properties
        List<String> rToRecipients = runContext.render(to).asList(String.class);
        List<String> rCcRecipients = cc != null ? runContext.render(cc).asList(String.class) : null;
        List<String> rBccRecipients = bcc != null ? runContext.render(bcc).asList(String.class) : null;
        String rEmailSubject = runContext.render(subject).as(String.class).orElseThrow();
        String rEmailBody = runContext.render(body).as(String.class).orElseThrow();
        String rContentType = runContext.render(bodyType).as(String.class).orElse("Html");
        String rFrom = runContext.render(from).as(String.class).orElseThrow();
        Object rAttachments = runContext.render(attachments).as(Object.class).orElse("");

        logger.info("Sending email to {} recipients with subject: {}", rToRecipients.size(), rEmailSubject);

        // Create message
        var message = new LinkedHashMap<String, Object>();
        message.put("@odata.type", "#microsoft.graph.message");
        message.put("subject", rEmailSubject);

        // Set body
        var contentType = BodyType.valueOf(rContentType).name().toLowerCase(Locale.ROOT);
        message.put("body", Map.of("contentType", contentType, "content", rEmailBody));

        // Set recipients
        message.put("toRecipients", rToRecipients.stream().map(Send::recipient).toList());

        if (rCcRecipients != null && !rCcRecipients.isEmpty()) {
            message.put("ccRecipients", rCcRecipients.stream().map(Send::recipient).toList());
        }

        if (rBccRecipients != null && !rBccRecipients.isEmpty()) {
            message.put("bccRecipients", rBccRecipients.stream().map(Send::recipient).toList());
        }

        var attachmentList = this.getAttachments(rAttachments);
        if (!attachmentList.isEmpty()) {
            message.put("attachments", this.createMessageAttachments(attachmentList, runContext));
            logger.debug("Added {} attachment(s) to outgoing email", attachmentList.size());
        }

        // Send email
        var request = graphClient.request(HttpMethod.POST, "/users/{}/sendMail", rFrom);
        graphClient.execute(GraphClient.withBody(request, Map.of("Message", message, "SaveToSentItems", false)));

        logger.info("Email sent successfully from: {}", rFrom);

        return Output.builder()
            .subject(rEmailSubject)
            .toCount(rToRecipients.size())
            .ccCount(rCcRecipients != null ? rCcRecipients.size() : 0)
            .bccCount(rBccRecipients != null ? rBccRecipients.size() : 0)
            .bodyType(rContentType)
            .build();
    }

    private static Map<String, Object> recipient(String email) {
        return Map.of("emailAddress", Map.of("address", email));
    }

    private List<Map<String, Object>> createMessageAttachments(List<AttachmentInput> attachments, RunContext runContext) throws Exception {
        var graphAttachments = new ArrayList<Map<String, Object>>();

        for (var attachment : attachments) {
            var rUri = runContext.render(attachment.getUri()).as(String.class).orElseThrow();
            var rName = runContext.render(attachment.getName()).as(String.class).orElseThrow();
            var rContentType = runContext.render(attachment.getContentType()).as(String.class).orElse("application/octet-stream");

            byte[] content;
            try (var inputStream = runContext.storage().getFile(URI.create(rUri))) {
                content = inputStream.readAllBytes();
            }

            graphAttachments.add(Map.<String, Object>of(
                "@odata.type", "#microsoft.graph.fileAttachment",
                "name", rName,
                "contentType", rContentType,
                "contentBytes", content
            ));
        }

        return graphAttachments;
    }

    private List<AttachmentInput> getAttachments(Object attachments) throws JsonProcessingException {
        switch (attachments) {
            case null -> {
                return List.of();
            }
            case List<?> list -> {
                if (list.isEmpty()) {
                    return List.of();
                }

                if (list.getFirst() instanceof AttachmentInput) {
                    @SuppressWarnings("unchecked")
                    var typed = (List<AttachmentInput>) list;
                    return typed;
                } else {
                    @SuppressWarnings("unchecked")
                    var items = (List<Map<String, Object>>) list;
                    return toAttachments(items);
                }
            }
            case String content -> {
                var trimmed = content.trim();
                if (trimmed.isEmpty()) {
                    return List.of();
                }

                if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                    return parseJsonAttachmentString(trimmed);
                }

                var innerJson = JacksonMapper.ofJson().readValue(trimmed, String.class);
                return parseJsonAttachmentString(innerJson);
            }
            default -> {
            }
        }

        throw new IllegalArgumentException("The `attachments` attribute must be a String or a List");
    }

    private List<AttachmentInput> parseJsonAttachmentString(String json) throws JsonProcessingException {
        var trimmed = json.trim();
        if (trimmed.startsWith("[")) {
            List<Map<String, Object>> items = JacksonMapper.ofJson().readValue(trimmed, new TypeReference<>() {
            });
            return toAttachments(items);
        } else if (trimmed.startsWith("{")) {
            Map<String, Object> item = JacksonMapper.ofJson().readValue(trimmed, new TypeReference<>() {
            });
            return toAttachments(List.of(item));
        } else {
            return List.of();
        }
    }

    private static List<AttachmentInput> toAttachments(List<Map<String, Object>> items) {
        return items.stream()
            .map(item -> AttachmentInput.builder()
                .name(Property.ofValue((String) item.get("name")))
                .uri(Property.ofValue((String) item.get("uri")))
                .contentType(Property.ofValue((String) item.getOrDefault("contentType", "application/octet-stream")))
                .build())
            .toList();
    }

    @Getter
    @Builder
    public static class AttachmentInput {
        @Schema(
            title = "Attachment URI in Kestra internal storage"
        )
        @NotNull
        private Property<String> uri;

        @Schema(
            title = "Attachment file name"
        )
        @NotNull
        private Property<String> name;

        @Schema(
            title = "Attachment content type",
            description = "MIME type; defaults to application/octet-stream"
        )
        @NotNull
        @Builder.Default
        private Property<String> contentType = Property.ofValue("application/octet-stream");
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "Email subject",
            description = "Subject line of the sent email"
        )
        private final String subject;

        @Schema(
            title = "To recipient count",
            description = "Number of recipients in the To field"
        )
        private final int toCount;

        @Schema(
            title = "CC recipient count",
            description = "Number of recipients in the CC field"
        )
        private final int ccCount;

        @Schema(
            title = "BCC recipient count",
            description = "Number of recipients in the BCC field"
        )
        private final int bccCount;

        @Schema(
            title = "Body type",
            description = "Body content type (Html or Text)"
        )
        private final String bodyType;
    }

    private enum BodyType {
        Text,
        Html
    }
}
