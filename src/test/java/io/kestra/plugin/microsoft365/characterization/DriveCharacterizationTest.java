package io.kestra.plugin.microsoft365.characterization;

import io.kestra.core.models.property.Property;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.microsoft365.oneshare.Create;
import io.kestra.plugin.microsoft365.oneshare.Delete;
import io.kestra.plugin.microsoft365.oneshare.Download;
import io.kestra.plugin.microsoft365.oneshare.Export;
import io.kestra.plugin.microsoft365.oneshare.Trigger;
import io.kestra.plugin.microsoft365.oneshare.Upload;
import io.kestra.plugin.microsoft365.oneshare.models.ItemType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DriveCharacterizationTest extends GraphCharacterizationBase {
    static final String ITEM = """
        {"@odata.type":"#microsoft.graph.driveItem","id":"item-1","name":"report.docx","size":5000000000,"eTag":"v1",
         "createdDateTime":"2026-10-24T10:00:00.1234567Z","lastModifiedDateTime":"2026-10-25T11:00:00Z",
         "webUrl":"https://example.com/report.docx","file":{"mimeType":"application/msword"},"parentReference":{"id":"parent-1"}}""";

    static final String ONE_SHARE_FILE = """
        {"id":"item-1","name":"report.docx","mimeType":"application/msword","createdDateTime":"2026-10-24T10:00:00.1234567Z",
         "lastModifiedDateTime":"2026-10-25T11:00:00Z","webUrl":"https://example.com/report.docx","size":5000000000,"folder":false}""";

    @Test
    void createFolder() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(json(201, ITEM)));

        var output = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("b!drive_1"))
            .parentId(Property.ofValue("root:/a b:"))
            .name(Property.ofValue("New folder"))
            .itemType(Property.ofValue(ItemType.FOLDER))
            .build().run(runContext());

        assertRequests("POST /v1.0/drives/b%21drive_1/items/root%3A%2Fa%20b%3A/children");
        assertJson(body("POST", "/v1.0"), "{\"@odata.type\":\"#microsoft.graph.driveItem\",\"name\":\"New folder\",\"folder\":{}}");
        assertOutput(output, "{\"file\":%s}".formatted(ONE_SHARE_FILE));
    }

    @Test
    void createEmptyFile() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(json(201, ITEM)));

        Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).name(Property.ofValue("empty.txt"))
            .build().run(runContext());

        assertRequests("POST /v1.0/drives/d1/items/root/children");
        assertJson(body("POST", "/v1.0"), "{\"@odata.type\":\"#microsoft.graph.driveItem\",\"name\":\"empty.txt\",\"file\":{}}");
    }

    @Test
    void createFileWithContent() throws Exception {
        wm.stubFor(put(anyUrl()).willReturn(json(201, ITEM)));

        var output = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).name(Property.ofValue("a #1 é.txt")).content(Property.ofValue("héllo"))
            .build().run(runContext());

        assertRequests("PUT /v1.0/drives/d1/items/root%3A%2Fa%20%231%20%C3%A9.txt%3A/content");
        assertThat(body("PUT", "/v1.0"), is("héllo"));
        assertOutput(output, "{\"file\":%s}".formatted(ONE_SHARE_FILE));
    }

    @Test
    void deleteItem() throws Exception {
        wm.stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));

        Delete.builder().id(IdUtils.create()).type(Delete.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .build().run(runContext());

        assertRequests("DELETE /v1.0/drives/d1/items/item-1");
    }

    @Test
    void download() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(binary("content")));
        var runContext = runContext();

        var output = Download.builder().id(IdUtils.create()).type(Download.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .build().run(runContext);

        assertRequests("GET /v1.0/drives/d1/items/item-1/content");
        assertThat(read(runContext, output.getUri()), is("content"));
    }

    @Test
    void export() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(binary("pdf")));
        var runContext = runContext();

        var output = Export.builder().id(IdUtils.create()).type(Export.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1")).format(Property.ofValue(Export.ExportFormat.PDF))
            .build().run(runContext);

        assertRequests("GET /v1.0/drives/d1/items/item-1/content?$format=pdf");
        assertThat(read(runContext, output.getUri()), is("pdf"));
    }

    @Test
    void listFollowsNextLink() throws Exception {
        wm.stubFor(get(urlEqualTo("/v1.0/drives/d1/items/root/children"))
            .willReturn(json(200, "{\"value\":[%s],\"@odata.nextLink\":\"%s/next?$skiptoken=a%%2Bb\"}".formatted(ITEM, base()))));
        wm.stubFor(get(urlPathEqualTo("/v1.0/next"))
            .willReturn(json(200, "{\"value\":[{\"id\":\"f\",\"name\":\"dir\",\"folder\":{\"childCount\":1}}]}")));

        var output = io.kestra.plugin.microsoft365.oneshare.List.builder().id(IdUtils.create()).type("list")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1"))
            .build().run(runContext());

        assertRequests("GET /v1.0/drives/d1/items/root/children", "GET /v1.0/next?$skiptoken=a%2Bb");
        assertOutput(output, "{\"files\":[%s,{\"id\":\"f\",\"name\":\"dir\",\"folder\":true}],\"count\":2}".formatted(ONE_SHARE_FILE));
    }

    @Test
    void errorMessages() {
        wm.stubFor(get(anyUrl()).willReturn(json(500, graphError("generalException", "Boom"))));
        var list = io.kestra.plugin.microsoft365.oneshare.List.builder().id(IdUtils.create()).type("list")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).build();
        assertThat(assertThrows(RuntimeException.class, () -> list.run(runContext())).getMessage(),
            is("Unexpected error while listing files in drive 'd1': Failed to list files in drive 'd1' from item 'root': Boom"));

        var download = Download.builder().id(IdUtils.create()).type(Download.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1")).build();
        assertThat(assertThrows(RuntimeException.class, () -> download.run(runContext())).getMessage(),
            is("Unexpected error while downloading item 'item-1' from drive 'd1': Failed to download item 'item-1' from drive 'd1': Boom"));
    }

    @Test
    void emptyErrorBody() {
        var list = io.kestra.plugin.microsoft365.oneshare.List.builder().id(IdUtils.create()).type("list")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).build();

        wm.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(403)));
        assertThat(assertThrows(RuntimeException.class, () -> list.run(runContext())).getMessage(),
            is("Permission denied. Insufficient permissions to list files in drive 'd1'"));
    }

    @Test
    void simpleUpload() throws Exception {
        wm.stubFor(put(anyUrl()).willReturn(json(201, ITEM)));
        var runContext = runContext();

        var output = Upload.builder().id(IdUtils.create()).type(Upload.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).fileName(Property.ofValue("a b.txt")).from(Property.ofValue(store(runContext, "data")))
            .build().run(runContext);

        assertRequests("PUT /v1.0/drives/d1/items/root%3A%2Fa%2520b.txt%3A/content");
        assertThat(body("PUT", "/v1.0"), is("data"));
        assertOutput(output, "{\"file\":%s}".formatted(ONE_SHARE_FILE));
    }

    @Test
    void resumableUpload() throws Exception {
        wm.stubFor(post(anyUrl()).willReturn(json(200,
            "{\"uploadUrl\":\"%s/upload\",\"expirationDateTime\":\"2099-01-01T00:00:00Z\",\"nextExpectedRanges\":[\"0-\"]}".formatted(wm.baseUrl()))));
        wm.stubFor(put(urlEqualTo("/upload")).willReturn(json(201, ITEM)));
        var runContext = runContext();

        var output = Upload.builder().id(IdUtils.create()).type(Upload.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .driveId(Property.ofValue("d1")).fileName(Property.ofValue("big.txt")).from(Property.ofValue(store(runContext, "data")))
            .largeFileThreshold(Property.ofValue(1L))
            .build().run(runContext);

        assertRequests("POST /v1.0/drives/d1/items/root%3A%2Fbig.txt%3A/createUploadSession", "PUT /upload");
        assertJson(body("POST", "/v1.0"), "{\"item\":{\"@microsoft.graph.conflictBehavior\":\"replace\"}}");
        wm.verify(putRequestedFor(urlEqualTo("/upload"))
            .withHeader("Content-Range", equalTo("bytes 0-3/4"))
            .withoutHeader("Authorization"));
        assertOutput(output, "{\"file\":%s}".formatted(ONE_SHARE_FILE));
    }

    @Test
    void deltaTriggerFollowsLinksAndResetsOnGone() throws Exception {
        wm.stubFor(get(urlEqualTo("/v1.0/sites/site%2C1/drive")).willReturn(json(200, "{\"id\":\"d9\"}")));
        wm.stubFor(get(urlEqualTo("/v1.0/drives/d9/items/root%3A%2FDocs%20x%3A/delta()"))
            .willReturn(json(200, "{\"value\":[{\"id\":\"old\",\"file\":{}}],\"@odata.nextLink\":\"%s/page?token=1\"}".formatted(base()))));
        wm.stubFor(get(urlEqualTo("/v1.0/page?token=1"))
            .willReturn(json(200, "{\"value\":[],\"@odata.deltaLink\":\"%s/delta?token=2\"}".formatted(base()))));
        wm.stubFor(get(urlEqualTo("/v1.0/delta?token=2")).willReturn(json(200,
            "{\"value\":[%s,{\"id\":\"gone\",\"file\":{},\"deleted\":{}},{\"id\":\"f\",\"folder\":{}}],\"@odata.deltaLink\":\"%s/delta?token=3\"}".formatted(ITEM, base()))));
        wm.stubFor(get(urlEqualTo("/v1.0/delta?token=3")).willReturn(json(410, graphError("resyncRequired", "Resync"))));

        var trigger = Trigger.builder().id("delta" + IdUtils.create()).type(Trigger.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("site,1")).path(Property.ofValue("/Docs x"))
            .build();
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);

        assertThat(trigger.evaluate(context.getKey(), context.getValue()).isPresent(), is(false));
        var fired = trigger.evaluate(context.getKey(), context.getValue()).orElseThrow();
        assertThat(trigger.evaluate(context.getKey(), context.getValue()).isPresent(), is(false));
        // The expired link was dropped, so the next poll starts a full sync again
        trigger.evaluate(context.getKey(), context.getValue());

        @SuppressWarnings("unchecked")
        var files = (List<Map<String, Object>>) fired.getTrigger().getVariables().get("files");
        assertOutput(files.stream().map(GraphCharacterizationBase::utcDates).toList(),
            "[%s]".formatted(ONE_SHARE_FILE.replace(".1234567Z", ".123456700Z")));
        assertRequests(
            "GET /v1.0/sites/site%2C1/drive",
            "GET /v1.0/drives/d9/items/root%3A%2FDocs%20x%3A/delta()",
            "GET /v1.0/page?token=1",
            "GET /v1.0/delta?token=2",
            "GET /v1.0/delta?token=3",
            "GET /v1.0/sites/site%2C1/drive",
            "GET /v1.0/drives/d9/items/root%3A%2FDocs%20x%3A/delta()",
            "GET /v1.0/page?token=1"
        );
    }
}
