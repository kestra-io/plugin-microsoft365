package io.kestra.plugin.microsoft365.teams.adaptivecards;

import java.util.Map;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.serializers.JacksonMapper;

import java.util.List;
import java.util.UUID;

/**
 * Builds the {@link ChatMessage} payload shared by {@link Send} and {@link SendToUser}: an Adaptive Card
 * attachment linked to the message body via an {@code <attachment>} tag, which is how Teams knows to render
 * the card instead of a blank message.
 */
final class AdaptiveCardMessage {

    private static final String ADAPTIVE_CARD_CONTENT_TYPE = "application/vnd.microsoft.card.adaptive";

    private AdaptiveCardMessage() {
    }

    static Map<String, Object> build(String card) throws JsonProcessingException {
        // Fail fast with a clear error rather than letting Graph reject a malformed card payload.
        JacksonMapper.ofJson().readTree(card);

        var attachmentId = UUID.randomUUID().toString();
        return Map.of(
            "body", Map.of("contentType", "html", "content", "<attachment id=\"" + attachmentId + "\"></attachment>"),
            "attachments", List.of(Map.of("id", attachmentId, "contentType", ADAPTIVE_CARD_CONTENT_TYPE, "content", card))
        );
    }

}
