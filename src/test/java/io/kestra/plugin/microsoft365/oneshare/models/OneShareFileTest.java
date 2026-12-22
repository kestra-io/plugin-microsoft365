package io.kestra.plugin.microsoft365.oneshare.models;

import io.kestra.plugin.microsoft365.graph.DriveItem;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

class OneShareFileTest {
    @Test
    void of() {
        var now = OffsetDateTime.now();
        var file = new DriveItem("id", "name", 100L, null, now, now, "webUrl", new DriveItem.FileFacet("application/json"), null, null, null);

        var oneShareFile = OneShareFile.of(file);

        assertThat(oneShareFile.getId(), is("id"));
        assertThat(oneShareFile.getName(), is("name"));
        assertThat(oneShareFile.getWebUrl(), is("webUrl"));
        assertThat(oneShareFile.getSize(), is(100L));
        assertThat(oneShareFile.getMimeType(), is("application/json"));
        assertThat(oneShareFile.isFolder(), is(false));
        assertThat(oneShareFile.getCreatedDateTime(), is(now));
        assertThat(oneShareFile.getLastModifiedDateTime(), is(now));

        var folder = OneShareFile.of(new DriveItem("id", "name", 100L, null, now, now, "webUrl", null, Map.of(), null, null));

        assertThat(folder.isFolder(), is(true));
        assertThat(folder.getMimeType(), is(nullValue()));
    }
}
