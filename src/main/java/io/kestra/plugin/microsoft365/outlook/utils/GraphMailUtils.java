package io.kestra.plugin.microsoft365.outlook.utils;

import com.microsoft.kiota.HttpMethod;
import com.microsoft.kiota.RequestInformation;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.Attachment;
import io.kestra.plugin.microsoft365.graph.Message;
import io.kestra.plugin.microsoft365.graph.Page;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Utility class for common Microsoft Graph email operations.
 * Provides reusable methods for fetching messages, attachments, and handling user/me contexts.
 */
public class GraphMailUtils {

    private GraphMailUtils() {
        // Utility class - prevent instantiation
    }

    public static Message fetchMessage(GraphClient graphClient, String userId, String messageId) {
        return graphClient.send(request(graphClient, userId, "/messages/{}", messageId), Message.class);
    }

    public static List<Attachment> fetchAttachments(GraphClient graphClient, String userId, String messageId) {
        var response = graphClient.page(request(graphClient, userId, "/messages/{}/attachments", messageId), Attachment.class);
        return response != null && response.value() != null ? response.value() : new ArrayList<>();
    }

    public static Page<Message> fetchMessages(
        GraphClient graphClient,
        String userId,
        String folderId,
        String filterExpression,
        Integer maxResults,
        Logger logger
    ) {
        var request = messagesRequest(graphClient, userId, folderId, filterExpression, maxResults);
        if (logger != null && filterExpression != null && !filterExpression.isEmpty()) {
            logger.debug("Applied filter with receivedDateTime prefix to: {}", filterExpression);
        }
        request.addQueryParameter("%24select", new String[]{
            "id", "subject", "from", "sender", "receivedDateTime", "sentDateTime",
            "isRead", "hasAttachments", "bodyPreview", "importance", "conversationId"
        });
        return graphClient.page(request, Message.class);
    }

    public static List<Message> fetchMessagesForTrigger(
        GraphClient graphClient,
        String userId,
        String folderId,
        String filterExpression,
        Integer maxResults
    ) {
        var response = graphClient.page(messagesRequest(graphClient, userId, folderId, filterExpression, maxResults), Message.class);
        return response != null && response.value() != null ? response.value() : new ArrayList<>();
    }

    private static RequestInformation messagesRequest(GraphClient graphClient, String userId, String folderId,
                                                      String filterExpression, Integer maxResults) {
        var request = request(graphClient, userId, "/mailFolders/{}/messages{?%24filter,%24orderby,%24select,%24top}", folderId);
        if (filterExpression != null) {
            // To use $orderby with $filter, the orderby property must appear in the filter first
            request.addQueryParameter("%24filter", filterExpression.isEmpty()
                ? filterExpression
                : "receivedDateTime ge 1970-01-01T00:00:00Z and (" + filterExpression + ")");
        }
        request.addQueryParameter("%24top", maxResults);
        request.addQueryParameter("%24orderby", new String[]{"receivedDateTime DESC"});
        return request;
    }

    /** A request under {@code /users/{userId}}, or under {@code /me} without a user. */
    private static RequestInformation request(GraphClient graphClient, String userId, String path, String id) {
        return userId != null
            ? graphClient.request(HttpMethod.GET, "/users/{}" + path, userId, id)
            : graphClient.request(HttpMethod.GET, "/me" + path, id);
    }
}
