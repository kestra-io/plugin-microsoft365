package io.kestra.plugin.microsoft365.characterization;

import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.microsoft365.defender.GetAlert;
import io.kestra.plugin.microsoft365.oneshare.Create;
import io.kestra.plugin.microsoft365.oneshare.Delete;
import io.kestra.plugin.microsoft365.oneshare.Download;
import io.kestra.plugin.microsoft365.oneshare.Export;
import io.kestra.plugin.microsoft365.oneshare.List;
import io.kestra.plugin.microsoft365.oneshare.Upload;
import io.kestra.plugin.microsoft365.oneshare.models.ItemType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Error message of each task for each Graph status, compared with the list recorded in {@code graph-errors.txt}. */
class ErrorCharacterizationTest extends GraphCharacterizationBase {
    private static final int[] STATUSES = {400, 401, 403, 404, 406, 409, 410, 413, 416, 423, 429, 500, 503, 504, 507};

    @Test
    void errorMessagesPerStatus() throws Exception {
        var runContext = runContext();
        var from = store(runContext, "data");

        var tasks = new LinkedHashMap<String, Supplier<RunnableTask<?>>>();
        tasks.put("createFolder", () -> create(ItemType.FOLDER, null));
        tasks.put("createEmptyFile", () -> create(ItemType.FILE, null));
        tasks.put("createFile", () -> create(ItemType.FILE, "x"));
        tasks.put("delete", () -> Delete.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .driveId(value("d1")).itemId(value("i1")).build());
        tasks.put("download", () -> Download.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .driveId(value("d1")).itemId(value("i1")).build());
        tasks.put("export", () -> Export.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .driveId(value("d1")).itemId(value("i1")).format(Property.ofValue(Export.ExportFormat.PDF)).build());
        tasks.put("list", () -> List.builder().id(IdUtils.create()).type("t")
            .tenantId(value("t")).clientId(value("c")).clientSecret(value("s")).driveId(value("d1")).build());
        tasks.put("simpleUpload", () -> upload(from, 1000L));
        tasks.put("resumableUpload", () -> upload(from, 1L));
        tasks.put("sharepointDownload", () -> io.kestra.plugin.microsoft365.sharepoint.Download.builder().id(IdUtils.create()).type("t")
            .tenantId(value("t")).clientId(value("c")).clientSecret(value("s")).siteId(value("s1")).driveId(value("d1")).itemId(value("i1")).build());
        tasks.put("getAlert", () -> GetAlert.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .alertId(value("a1")).build());

        var actual = new ArrayList<String>();
        for (var status : STATUSES) {
            wm.stubFor(any(anyUrl()).willReturn(json(status, graphError("code" + status, "Graph says no")).withHeader("Retry-After", "1")));
            for (var entry : tasks.entrySet()) {
                actual.add(failure(status, entry, runContext));
            }
        }

        try (var expected = getClass().getResourceAsStream("/characterization/graph-errors.txt")) {
            assertThat(String.join("\n", actual), is(new String(expected.readAllBytes(), StandardCharsets.UTF_8).strip()));
        }
    }

    private static String failure(int status, Map.Entry<String, Supplier<RunnableTask<?>>> entry, RunContext runContext) {
        var e = assertThrows(Exception.class, () -> entry.getValue().get().run(runContext));
        return "%s %d %s: %s".formatted(entry.getKey(), status, e.getClass().getSimpleName(), e.getMessage());
    }

    private static Property<String> value(String value) {
        return Property.ofValue(value);
    }

    private static Create create(ItemType itemType, String content) {
        return Create.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .driveId(value("d1")).name(value("a.txt")).itemType(Property.ofValue(itemType))
            .content(content == null ? null : value(content)).build();
    }

    private static Upload upload(String from, long threshold) {
        return Upload.builder().id(IdUtils.create()).type("t").tenantId(value("t")).clientId(value("c")).clientSecret(value("s"))
            .driveId(value("d1")).fileName(value("a.txt")).from(value(from)).largeFileThreshold(Property.ofValue(threshold)).build();
    }
}
