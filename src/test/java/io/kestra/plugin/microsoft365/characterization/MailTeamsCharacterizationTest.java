package io.kestra.plugin.microsoft365.characterization;

import io.kestra.core.models.property.Property;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.microsoft365.outlook.Get;
import io.kestra.plugin.microsoft365.outlook.MailReceivedTrigger;
import io.kestra.plugin.microsoft365.outlook.Send;
import io.kestra.plugin.microsoft365.teams.adaptivecards.SendToUser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MailTeamsCharacterizationTest extends GraphCharacterizationBase {
    static final String MESSAGE = """
        {"@odata.type":"#microsoft.graph.message","id":"m1","subject":"Hello","bodyPreview":"Hi","importance":"normal",
         "body":{"contentType":"html","content":"<p>Hi</p>"},
         "sender":{"emailAddress":{"address":"s@example.com","name":"Sender"}},
         "from":{"emailAddress":{"address":"f@example.com","name":"From"}},
         "toRecipients":[{"emailAddress":{"address":"to@example.com"}},{}],"ccRecipients":[],
         "receivedDateTime":"2026-10-24T10:00:00.1234567Z","sentDateTime":"2026-10-24T09:00:00Z",
         "isRead":false,"hasAttachments":true,"conversationId":"conv","conversationIndex":"AQID","internetMessageId":"<id@example.com>"}""";

    static final String ATTACHMENTS = """
        {"value":[{"@odata.type":"#microsoft.graph.fileAttachment","id":"a1","name":"a.txt","contentType":"text/plain","size":5,"isInline":false,"contentBytes":"aGVsbG8="},
         {"@odata.type":"#microsoft.graph.itemAttachment","id":"a2","name":"item","contentType":null,"size":7,"isInline":true}]}""";

    private static final String SELECT = "&$select=id,subject,sender,receivedDateTime,isRead,bodyPreview,body,toRecipients,ccRecipients,bccRecipients,importance,hasAttachments";

    private Get.Output runGet(String userEmail) throws Exception {
        return Get.builder().id(IdUtils.create()).type(Get.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .messageId(Property.ofValue("AAMk=/1"))
            .userEmail(userEmail == null ? null : Property.ofValue(userEmail))
            .includeAttachments(Property.ofValue(true))
            .build().run(runContext());
    }

    @Test
    void getMessage() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, MESSAGE)));
        wm.stubFor(get(urlPathMatching(".*/attachments")).willReturn(json(200, ATTACHMENTS)));

        var output = runGet("u+1@example.com");
        runGet(null);

        assertRequests(
            "GET /v1.0/users/u%2B1%40example.com/messages/AAMk%3D%2F1",
            "GET /v1.0/users/u%2B1%40example.com/messages/AAMk%3D%2F1/attachments",
            "GET /v1.0/me/messages/AAMk%3D%2F1",
            "GET /v1.0/me/messages/AAMk%3D%2F1/attachments"
        );
        assertOutput(output, """
            {"message":{"id":"m1","subject":"Hello","bodyContent":"<p>Hi</p>","bodyType":"Html","bodyPreview":"Hi",
             "senderMail":"s@example.com","fromMail":"f@example.com","toRecipients":["to@example.com"],"ccRecipients":[],"bccRecipients":[],
             "receivedDateTime":"2026-10-24T10:00:00.1234567Z","sentDateTime":"2026-10-24T09:00:00Z","isRead":false,"hasAttachments":true,
             "importance":"Normal","conversationId":"conv","conversationIndex":"[1, 2, 3]","internetMessageId":"<id@example.com>",
             "attachments":[{"id":"a1","name":"a.txt","contentType":"text/plain","size":5},{"id":"a2","name":"item","size":7}]}}""");
    }

    @Test
    void listMessages() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, "{\"value\":[%s],\"@odata.nextLink\":\"%s/more\"}".formatted(MESSAGE, base()))));

        var output = io.kestra.plugin.microsoft365.outlook.List.builder().id(IdUtils.create()).type("list")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .userEmail(Property.ofValue("u@example.com")).filter(Property.ofValue("from/emailAddress/address eq 'a+b@example.com'"))
            .top(Property.ofValue(5))
            .build().run(runContext());

        assertRequests("GET /v1.0/users/u%40example.com/mailFolders/inbox/messages?$filter=receivedDateTime%20ge%201970-01-01T00%3A00%3A00Z%20and%20%28from%2FemailAddress%2Faddress%20eq%20%27a%2Bb%40example.com%27%29"
            + "&$orderby=receivedDateTime%20DESC&$select=id,subject,from,sender,receivedDateTime,sentDateTime,isRead,hasAttachments,bodyPreview,importance,conversationId&$top=5");
        assertOutput(output, """
            {"messages":[{"id":"m1","subject":"Hello","senderMail":"s@example.com","fromMail":"f@example.com",
             "receivedDateTime":"2026-10-24T10:00:00.1234567Z","sentDateTime":"2026-10-24T09:00:00Z","isRead":false,"hasAttachments":true,
             "bodyPreview":"Hi","importance":"Normal","conversationId":"conv"}],"count":1,"folderId":"inbox","hasNextPage":true}""");
    }

    @Test
    void mailTrigger() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, "{\"value\":[%s]}".formatted(MESSAGE))));
        wm.stubFor(get(urlPathMatching(".*/attachments")).willReturn(json(200, ATTACHMENTS)));

        for (var user : new String[]{"u@example.com", null}) {
            var trigger = MailReceivedTrigger.builder().id("mail" + IdUtils.create()).type(MailReceivedTrigger.class.getName())
                .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
                .userEmail(user == null ? null : Property.ofValue(user))
                .includeAttachments(Property.ofValue(true))
                .build();
            var context = TestsUtils.mockTrigger(runContextFactory, trigger);
            var execution = trigger.evaluate(context.getKey(), context.getValue()).orElseThrow();

            @SuppressWarnings("unchecked")
            var messages = (List<Map<String, Object>>) execution.getTrigger().getVariables().get("messages");
            var message = utcDates(messages.getFirst());
            @SuppressWarnings("unchecked")
            var attachments = (List<Map<String, Object>>) message.remove("attachments");
            assertThat(attachments.size(), is(2));
            assertThat(attachments.getFirst().containsKey("uri"), is(true));
            assertThat(attachments.getLast().containsKey("uri"), is(false));
            assertOutput(message, """
                {"id":"m1","subject":"Hello","from":"f@example.com","fromName":"From","toRecipients":["to@example.com"],"ccRecipients":[],
                 "receivedDateTime":"2026-10-24T10:00:00.123456700Z","sentDateTime":"2026-10-24T09:00:00Z","hasAttachments":true,"isRead":false,
                 "importance":"Normal","bodyPreview":"Hi","body":"<p>Hi</p>","bodyContentType":"Html"}""");
        }

        assertRequests(
            "GET /v1.0/users/u%40example.com/mailFolders/inbox/messages?$orderby=receivedDateTime%20DESC&$top=10",
            "GET /v1.0/users/u%40example.com/messages/m1/attachments",
            "GET /v1.0/me/mailFolders/inbox/messages?$orderby=receivedDateTime%20DESC&$top=10",
            "GET /v1.0/me/messages/m1/attachments"
        );
    }

    @Test
    void sendMail() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(202)));
        var runContext = runContext();
        var uri = store(runContext, "hello");

        var output = Send.builder().id(IdUtils.create()).type(Send.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .from(Property.ofValue("from@example.com")).to(Property.ofValue(List.of("to@example.com")))
            .cc(Property.ofValue(List.of("cc@example.com"))).bcc(Property.ofValue(List.of("bcc@example.com")))
            .subject(Property.ofValue("Subject")).body(Property.ofValue("<p>Body</p>"))
            .attachments(Property.ofValue(List.of(Map.of("name", "a.txt", "uri", uri, "contentType", "text/plain"))))
            .build().run(runContext);

        assertRequests("POST /v1.0/users/from%40example.com/sendMail");
        assertJson(body("POST", "/v1.0"), """
            {"Message":{"@odata.type":"#microsoft.graph.message","subject":"Subject","body":{"contentType":"html","content":"<p>Body</p>"},
             "toRecipients":[{"emailAddress":{"address":"to@example.com"}}],"ccRecipients":[{"emailAddress":{"address":"cc@example.com"}}],
             "bccRecipients":[{"emailAddress":{"address":"bcc@example.com"}}],
             "attachments":[{"@odata.type":"#microsoft.graph.fileAttachment","name":"a.txt","contentType":"text/plain","contentBytes":"aGVsbG8="}]},"SaveToSentItems":false}""");
        assertOutput(output, "{\"subject\":\"Subject\",\"toCount\":1,\"ccCount\":1,\"bccCount\":1,\"bodyType\":\"Html\"}");
    }

    @Test
    void channelMessage() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(json(201, "{\"id\":\"msg-1\",\"createdDateTime\":\"2026-10-24T10:00:00.123Z\"}")));

        var task = io.kestra.plugin.microsoft365.teams.adaptivecards.Send.builder().id(IdUtils.create()).type("send")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).username(Property.ofValue("me@example.com")).password(Property.ofValue("p"))
            .teamId(Property.ofValue("team-1")).channelId(Property.ofValue("19:abc@thread.tacv2")).card(Property.ofValue("{\"type\":\"AdaptiveCard\"}"))
            .build();
        var output = task.run(runContext());

        assertRequests("POST /v1.0/teams/team-1/channels/19%3Aabc%40thread.tacv2/messages");
        assertCardBody(body("POST", "/v1.0"));
        assertOutput(output, "{\"messageId\":\"msg-1\",\"createdDateTime\":\"2026-10-24T10:00:00.123Z\"}");

        wm.stubFor(post(anyUrl()).willReturn(json(403, graphError("Forbidden", "Nope"))));
        assertThat(assertThrows(IllegalStateException.class, () -> task.run(runContext())).getMessage(), is(
            "Failed to send Adaptive Card to team 'team-1', channel '19:abc@thread.tacv2' (HTTP 403): Nope. Verify the teamId/channelId and that the app has ChannelMessage.Send permission"));
    }

    @Test
    void chatMessage() throws Exception {
        wm.stubFor(post(urlEqualTo("/v1.0/chats")).willReturn(json(201, "{\"id\":\"19:chat@unq\"}")));
        wm.stubFor(post(urlPathMatching("/v1.0/chats/.+/messages")).willReturn(json(201, "{\"id\":\"msg-2\"}")));

        var output = SendToUser.builder().id(IdUtils.create()).type("send")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).username(Property.ofValue("me@example.com")).password(Property.ofValue("p"))
            .userEmail(Property.ofValue("o'b@example.com")).card(Property.ofValue("{\"type\":\"AdaptiveCard\"}"))
            .build().run(runContext());

        assertRequests("POST /v1.0/chats", "POST /v1.0/chats/19%3Achat%40unq/messages");
        assertJson(body("POST", "/v1.0/chats"), """
            {"chatType":"oneOnOne","members":[
             {"@odata.type":"#microsoft.graph.aadUserConversationMember","user@odata.bind":"https://graph.microsoft.com/v1.0/users('me@example.com')","roles":["owner"]},
             {"@odata.type":"#microsoft.graph.aadUserConversationMember","user@odata.bind":"https://graph.microsoft.com/v1.0/users('o''b@example.com')","roles":["owner"]}]}""");
        assertOutput(output, "{\"chatId\":\"19:chat@unq\",\"messageId\":\"msg-2\"}");
    }

    private static void assertCardBody(String body) throws Exception {
        var tree = JacksonMapper.ofJson().readTree(body);
        var id = tree.at("/attachments/0/id").asText();
        assertJson(body, """
            {"body":{"contentType":"html","content":"<attachment id=\\"%1$s\\"></attachment>"},
             "attachments":[{"id":"%1$s","contentType":"application/vnd.microsoft.card.adaptive","content":"{\\"type\\":\\"AdaptiveCard\\"}"}]}""".formatted(id));
    }
}
