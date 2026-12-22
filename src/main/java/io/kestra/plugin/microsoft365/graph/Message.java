package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.OffsetDateTime;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record Message(
    String id,
    String subject,
    String bodyPreview,
    String importance,
    Body body,
    Recipient sender,
    Recipient from,
    List<Recipient> toRecipients,
    List<Recipient> ccRecipients,
    List<Recipient> bccRecipients,
    OffsetDateTime receivedDateTime,
    OffsetDateTime sentDateTime,
    Boolean isRead,
    Boolean hasAttachments,
    String conversationId,
    byte[] conversationIndex,
    String internetMessageId
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Body(String contentType, String content) {
        /** The casing of the task outputs: {@code Text} or {@code Html}, {@code null} for anything else. */
        public String contentTypeName() {
            return contentType == null ? null : switch (contentType) {
                case "text" -> "Text";
                case "html" -> "Html";
                default -> null;
            };
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Recipient(EmailAddress emailAddress) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmailAddress(String address, String name) {
    }

    /** The casing of the task outputs: {@code Low}, {@code Normal} or {@code High}, {@code null} for anything else. */
    public String importanceName() {
        return importance == null ? null : switch (importance) {
            case "low" -> "Low";
            case "normal" -> "Normal";
            case "high" -> "High";
            default -> null;
        };
    }
}
