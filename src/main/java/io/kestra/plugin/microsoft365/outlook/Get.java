package io.kestra.plugin.microsoft365.outlook;

import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.Attachment;
import io.kestra.plugin.microsoft365.graph.Message;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.microsoft365.outlook.domain.AttachmentInfo;
import io.kestra.plugin.microsoft365.outlook.domain.MessageDetail;
import io.kestra.plugin.microsoft365.outlook.utils.GraphMailUtils;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get Outlook email message",
    description = "Retrieves one email by message ID with optional attachments. Requires Microsoft Graph permission Mail.Read (application)."
)
@Plugin(
    examples = {
        @Example(
            title = "Get a specific email message",
            full = true,
            code = """
                id: get_outlook_message
                namespace: company.team

                tasks:
                  - id: get_message
                    type: io.kestra.plugin.microsoft365.outlook.Get
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    userPrincipalName: "user@example.com"
                    messageId: "AAMkAGVmMDEzMTM4LTZmYWUtNDdkNC1hMDZiLTU1OGY5OTZhYmY4OABGAAAAAAAiQ8W967B7TKBjgx9rVEURBwAiIsqMbYjsT5e"
                """
        ),
        @Example(
            title = "Get message from specific user mailbox",
            full = true,
            code = """
                id: get_user_message
                namespace: company.team

                tasks:
                  - id: get_message
                    type: io.kestra.plugin.microsoft365.outlook.Get
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    userPrincipalName: "user@example.com"
                    userEmail: "specific.user@example.com"
                    messageId: "{{ vars.messageId }}"
                    includeAttachments: true
                """
        )
    }
)
public class Get extends AbstractMicrosoftGraphIdentityConnection implements RunnableTask<Get.Output> {


    @Schema(
        title = "Message ID",
        description = "Graph message ID to retrieve"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> messageId;

    @Schema(
        title = "Include attachments",
        description = "If true, returns attachment metadata; content is not downloaded here"
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<Boolean> includeAttachments = Property.ofValue(false);

    @Schema(
        title = "User email",
        description = "Mailbox to read; defaults to app mailbox when omitted"
    )
    @PluginProperty(group = "advanced")
    private Property<String> userEmail;

    @Override
    public Output run (RunContext runContext) throws Exception {
        Logger logger = runContext.logger();

        GraphClient graphClient = this.createGraphClient(runContext);

        String rMsgId = runContext.render(messageId).as(String.class).orElseThrow();
        String rUser = userEmail != null ? runContext.render(userEmail).as(String.class).orElse(null) : null;
        Boolean rIncludeAttachment = runContext.render(includeAttachments).as(Boolean.class).orElse(false);

        if (rUser != null && !rUser.matches("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+$")) {
            throw new IllegalArgumentException("Invalid email format for userEmail: " + rUser);
        }

        logger.info("Retrieving message '{}' for user: {}", rMsgId, rUser != null ? rUser : "current user");

        // Get the message
        Message message = GraphMailUtils.fetchMessage(graphClient, rUser, rMsgId);

        if (message == null) {
            throw new IllegalStateException("Failed to retrieve message from Microsoft Graph API");
        }

        logger.info("Retrieved message: {}", message.subject());

        // Get attachments if requested
        java.util.List<AttachmentInfo> attachmentInfos = new ArrayList<>();
        if (rIncludeAttachment && Boolean.TRUE.equals(message.hasAttachments())) {
            logger.debug("Retrieving attachment information");

            List<Attachment> attachments = GraphMailUtils.fetchAttachments(graphClient, rUser, rMsgId);
            if (attachments == null || attachments.isEmpty()) {
                logger.debug("No attachments found or failed to retrieve attachments");
                attachments = new ArrayList<>();
            }
            attachmentInfos = attachments.stream()
                .map(att -> AttachmentInfo.builder()
                    .id(att.id())
                    .name(att.name())
                    .contentType(att.contentType())
                    .size(att.size() != null ? att.size().longValue() : null)
                    .build())
                .toList();
        }

        MessageDetail detail = MessageDetail.builder()
            .id(message.id())
            .subject(message.subject())
            .bodyContent(Objects.requireNonNull(message.body()).content())
            .bodyType(String.valueOf(message.body().contentTypeName()))
            .bodyPreview(message.bodyPreview())
            .senderMail(message.sender() != null && message.sender().emailAddress() != null ? message.sender().emailAddress().address() : null)
            .fromMail(message.from() != null && message.from().emailAddress() != null ? message.from().emailAddress().address() : null)
            .toRecipients(message.toRecipients() != null ? message.toRecipients().stream().map(r -> r.emailAddress() != null ? r.emailAddress().address() : null).filter(Objects::nonNull).toList() : java.util.List.of())
            .ccRecipients(message.ccRecipients() != null ? message.ccRecipients().stream().map(r -> r.emailAddress() != null ? r.emailAddress().address() : null).filter(Objects::nonNull).toList() : java.util.List.of())
            .bccRecipients(message.bccRecipients() != null ? message.bccRecipients().stream().map(r -> r.emailAddress() != null ? r.emailAddress().address() : null).filter(Objects::nonNull).toList() : java.util.List.of())
            .receivedDateTime(message.receivedDateTime())
            .sentDateTime(message.sentDateTime())
            .isRead(message.isRead())
            .hasAttachments(message.hasAttachments())
            .importance(message.importanceName())
            .conversationId(message.conversationId())
            .conversationIndex(Arrays.toString(message.conversationIndex()))
            .internetMessageId(message.internetMessageId())
            .attachments(attachmentInfos)
            .build();

        return Output.builder()
            .message(detail)
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "Message",
            description = "Full message detail including recipients and attachments"
        )
        private final MessageDetail message;

    }
}
