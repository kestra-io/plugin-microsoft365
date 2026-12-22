package io.kestra.plugin.microsoft365.characterization;

import io.kestra.core.models.property.Property;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.microsoft365.sharepoint.Create;
import io.kestra.plugin.microsoft365.sharepoint.Delete;
import io.kestra.plugin.microsoft365.sharepoint.Download;
import io.kestra.plugin.microsoft365.sharepoint.Export;
import io.kestra.plugin.microsoft365.sharepoint.List;
import io.kestra.plugin.microsoft365.sharepoint.Move;
import io.kestra.plugin.microsoft365.sharepoint.Upload;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.kestra.plugin.microsoft365.characterization.DriveCharacterizationTest.ITEM;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class SharepointCharacterizationTest extends GraphCharacterizationBase {

    @Test
    void createFolderAndFileInDefaultDrive() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, "{\"value\":[{\"id\":\"d1\",\"name\":\"Documents\"}]}")));
        wm.stubFor(post(anyUrl()).willReturn(json(201, ITEM)));
        wm.stubFor(put(anyUrl()).willReturn(json(201, ITEM)));

        var folder = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("contoso.sharepoint.com,1,2"))
            .parentId(Property.ofValue("root")).name(Property.ofValue("Folder")).itemType(Property.ofValue(Create.ItemType.FOLDER))
            .build().run(runContext());
        Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d2"))
            .parentId(Property.ofValue("root")).name(Property.ofValue("a.txt"))
            .build().run(runContext());

        assertRequests(
            "GET /v1.0/sites/contoso.sharepoint.com%2C1%2C2/drives",
            "POST /v1.0/drives/d1/items/root/children",
            "PUT /v1.0/drives/d2/items/root%3A%2Fa.txt%3A/content"
        );
        assertJson(body("POST", "/v1.0"), "{\"@odata.type\":\"#microsoft.graph.driveItem\",\"name\":\"Folder\",\"folder\":{}}");
        assertOutput(folder, "{\"itemId\":\"item-1\",\"itemName\":\"report.docx\",\"webUrl\":\"https://example.com/report.docx\"}");
    }

    @Test
    void deleteAndMove() throws Exception {
        wm.stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
        wm.stubFor(patch(anyUrl()).willReturn(json(200, ITEM)));

        Delete.builder().id(IdUtils.create()).type(Delete.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .build().run(runContext());
        var moved = Move.builder().id(IdUtils.create()).type(Move.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .destinationParentId(Property.ofValue("parent-1")).newName(Property.ofValue("new.docx"))
            .build().run(runContext());

        assertRequests("DELETE /v1.0/drives/d1/items/item-1", "PATCH /v1.0/drives/d1/items/item-1");
        assertJson(body("PATCH", "/v1.0"), "{\"@odata.type\":\"#microsoft.graph.driveItem\",\"name\":\"new.docx\",\"parentReference\":{\"id\":\"parent-1\"}}");
        assertOutput(moved, "{\"itemId\":\"item-1\",\"itemName\":\"report.docx\",\"parentId\":\"parent-1\",\"webUrl\":\"https://example.com/report.docx\"}");
    }

    @Test
    void downloadAndExport() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, ITEM)));
        wm.stubFor(get(urlPathMatching(".*/content")).willReturn(binary("content")));
        var runContext = runContext();

        var downloaded = Download.builder().id(IdUtils.create()).type(Download.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemPath(Property.ofValue("/dir/a b.docx"))
            .build().run(runContext);
        var exported = Export.builder().id(IdUtils.create()).type(Export.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .format(Property.ofValue(Export.FormatType.PDF))
            .build().run(runContext);

        assertRequests(
            "GET /v1.0/drives/d1/items/root%3A%2Fdir%2Fa%20b.docx%3A",
            "GET /v1.0/drives/d1/items/root%3A%2Fdir%2Fa%20b.docx%3A/content",
            "GET /v1.0/drives/d1/items/item-1",
            "GET /v1.0/drives/d1/items/item-1/content?$format=pdf"
        );
        assertThat(read(runContext, URI.create(downloaded.getUri())), is("content"));
        assertThat(downloaded.getItemId(), is("item-1"));
        assertThat(downloaded.getName(), is("report.docx"));
        assertThat(downloaded.getSize(), is(5000000000L));
        assertThat(downloaded.getWebUrl(), is("https://example.com/report.docx"));
        assertThat(exported.getName(), is("report.pdf"));
        assertThat(exported.getOriginalName(), is("report.docx"));
        assertThat(exported.getOriginalSize(), is(5000000000L));
    }

    @Test
    void moveWithoutNewName() throws Exception {
        wm.stubFor(patch(anyUrl()).willReturn(json(200, ITEM)));

        var moved = Move.builder().id(IdUtils.create()).type(Move.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .destinationParentId(Property.ofValue("parent-1"))
            .build().run(runContext());

        assertRequests("PATCH /v1.0/drives/d1/items/item-1");
        assertJson(body("PATCH", "/v1.0"), "{\"@odata.type\":\"#microsoft.graph.driveItem\",\"parentReference\":{\"id\":\"parent-1\"}}");
        assertOutput(moved, "{\"itemId\":\"item-1\",\"itemName\":\"report.docx\",\"parentId\":\"parent-1\",\"webUrl\":\"https://example.com/report.docx\"}");
    }

    @Test
    void exportByItemPath() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, ITEM)));
        wm.stubFor(get(urlPathMatching(".*/content")).willReturn(binary("content")));
        var runContext = runContext();

        var exported = Export.builder().id(IdUtils.create()).type(Export.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemPath(Property.ofValue("/dir/a b.docx"))
            .format(Property.ofValue(Export.FormatType.PDF))
            .build().run(runContext);

        assertRequests(
            "GET /v1.0/drives/d1/items/root%3A%2Fdir%2Fa%20b.docx%3A",
            "GET /v1.0/drives/d1/items/item-1/content?$format=pdf"
        );
        assertThat(read(runContext, URI.create(exported.getUri())), is("content"));
        assertThat(exported.getItemId(), is("item-1"));
        assertThat(exported.getName(), is("report.pdf"));
    }

    @Test
    void exportToHtml() throws Exception {
        wm.stubFor(get(anyUrl()).willReturn(json(200, ITEM)));
        wm.stubFor(get(urlPathMatching(".*/content")).willReturn(binary("<html/>")));
        var runContext = runContext();

        var exported = Export.builder().id(IdUtils.create()).type(Export.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).itemId(Property.ofValue("item-1"))
            .format(Property.ofValue(Export.FormatType.HTML))
            .build().run(runContext);

        assertRequests("GET /v1.0/drives/d1/items/item-1", "GET /v1.0/drives/d1/items/item-1/content?$format=html");
        assertThat(read(runContext, URI.create(exported.getUri())), is("<html/>"));
        assertThat(exported.getName(), is("report.html"));
        assertThat(exported.getFormat(), is("html"));
    }

    @Test
    void createEmptyFile() throws Exception {
        wm.stubFor(put(anyUrl()).willReturn(json(201, ITEM)));

        var created = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1"))
            .parentId(Property.ofValue("root")).name(Property.ofValue("empty.txt"))
            .build().run(runContext());

        assertRequests("PUT /v1.0/drives/d1/items/root%3A%2Fempty.txt%3A/content");
        assertThat(body("PUT", "/v1.0"), is(""));
        assertOutput(created, "{\"itemId\":\"item-1\",\"itemName\":\"report.docx\",\"webUrl\":\"https://example.com/report.docx\"}");
    }

    @Test
    void list() throws Exception {
        wm.stubFor(get(urlPathEqualTo("/v1.0/sites/s1/drives")).willReturn(json(200, "{\"value\":[{\"id\":\"d1\",\"name\":\"Documents\"}]}")));
        wm.stubFor(get(urlPathEqualTo("/v1.0/drives/d1/items/root/children")).willReturn(json(200, "{\"value\":[%s]}".formatted(ITEM))));

        var output = List.builder().id(IdUtils.create()).type("list")
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1"))
            .build().run(runContext());

        assertRequests("GET /v1.0/sites/s1/drives", "GET /v1.0/drives/d1/items/root/children");
        assertOutput(output, """
            {"items":[{"id":"item-1","name":"report.docx","size":5000000000,"createdDateTime":"2026-10-24T10:00:00.1234567Z",
             "lastModifiedDateTime":"2026-10-25T11:00:00Z","webUrl":"https://example.com/report.docx","isFolder":false,"isFile":true}],"size":1}""");
    }

    @Test
    void uploads() throws Exception {
        wm.stubFor(put(anyUrl()).willReturn(json(201, ITEM)));
        wm.stubFor(post(anyUrl()).willReturn(json(200,
            "{\"uploadUrl\":\"%s/upload\",\"expirationDateTime\":\"2099-01-01T00:00:00Z\",\"nextExpectedRanges\":[\"0-\"]}".formatted(wm.baseUrl()))));
        var runContext = runContext();
        var from = store(runContext, "data");

        var simple = Upload.builder().id(IdUtils.create()).type(Upload.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).from(Property.ofValue(from)).to(Property.ofValue("dir/a b.txt"))
            .build().run(runContext);
        Upload.builder().id(IdUtils.create()).type(Upload.class.getName())
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1")).from(Property.ofValue(from)).to(Property.ofValue("big.txt"))
            .largeFileThreshold(Property.ofValue(1L))
            .build().run(runContext);

        assertRequests(
            "PUT /v1.0/drives/d1/items/root%3A%2Fdir%2Fa%20b.txt%3A/content",
            "POST /v1.0/drives/d1/items/root%3A%2Fbig.txt%3A/createUploadSession",
            "PUT /upload"
        );
        assertJson(body("POST", "/v1.0"), "{\"item\":{\"@microsoft.graph.conflictBehavior\":\"fail\"}}");
        assertOutput(simple, "{\"itemId\":\"item-1\",\"name\":\"report.docx\",\"webUrl\":\"https://example.com/report.docx\",\"size\":5000000000}");
    }
}
