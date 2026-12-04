package io.kestra.plugin.microsoft365.oneshare;

import com.microsoft.graph.drives.DrivesRequestBuilder;
import com.microsoft.graph.drives.item.DriveItemRequestBuilder;
import com.microsoft.graph.drives.item.items.ItemsRequestBuilder;
import com.microsoft.graph.drives.item.items.item.DriveItemItemRequestBuilder;
import com.microsoft.graph.drives.item.items.item.delta.DeltaGetResponse;
import com.microsoft.graph.drives.item.items.item.delta.DeltaRequestBuilder;
import com.microsoft.graph.models.DriveItem;
import com.microsoft.graph.models.File;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.StatefulTriggerService;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@KestraTest
class TriggerPathScopeTest {
    private static final String DRIVE_ID = "test-drive";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldAddressFolderFromDriveRootWhenDriveIdIsSet() throws Exception {
        GraphServiceClient graphClient = mock(GraphServiceClient.class);
        DrivesRequestBuilder drives = mock(DrivesRequestBuilder.class);
        DriveItemRequestBuilder drive = mock(DriveItemRequestBuilder.class);
        ItemsRequestBuilder items = mock(ItemsRequestBuilder.class);
        DriveItemItemRequestBuilder item = mock(DriveItemItemRequestBuilder.class);
        DeltaRequestBuilder delta = mock(DeltaRequestBuilder.class);
        when(graphClient.drives()).thenReturn(drives);
        when(drives.byDriveId(DRIVE_ID)).thenReturn(drive);
        when(drive.items()).thenReturn(items);
        when(items.byDriveItemId(anyString())).thenReturn(item);
        when(item.delta()).thenReturn(delta);
        when(delta.get()).thenReturn(new DeltaGetResponse());

        triggerFor(IdUtils.create(), "/Documents/Reports").executeDeltaQuery(graphClient, DRIVE_ID, null, "/Documents/Reports", null);

        ArgumentCaptor<String> itemId = ArgumentCaptor.forClass(String.class);
        verify(items).byDriveItemId(itemId.capture());
        assertThat(itemId.getValue()).isEqualTo("root:/Documents/Reports:");
    }

    @Test
    void shouldReuseStoredDeltaLinkWhenPathIsUnchanged() throws Exception {
        String triggerId = IdUtils.create();
        Trigger trigger = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(context.getKey(), context.getValue());
        trigger.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(trigger, 2)).containsExactly(null, "https://delta-link/A");
    }

    @Test
    void shouldStartFreshDeltaQueryWhenPathChanges() throws Exception {
        String triggerId = IdUtils.create();
        Trigger folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        Trigger folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of()));
        folderB.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(folderB, 1)).containsExactly((String) null);
    }

    @Test
    void shouldReuseStoredDeltaLinkWhenPathDiffersOnlyByTrailingSlash() throws Exception {
        String triggerId = IdUtils.create();
        Trigger withoutSlash = stubbedTrigger(triggerId, "/A", Map.of());
        var context = TestsUtils.mockTrigger(runContextFactory, withoutSlash);
        withoutSlash.evaluate(context.getKey(), context.getValue());

        Trigger withSlash = stubbedTrigger(triggerId, "/A/", Map.of());
        withSlash.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(withSlash, 1)).containsExactly("https://delta-link/A");
    }

    @Test
    void shouldStartFreshDeltaQueryWhenDriveAndPathSplitDifferently() throws Exception {
        String triggerId = IdUtils.create();
        Trigger first = stubbedTrigger(triggerId, "d:/a", "/b", Map.of());
        var context = TestsUtils.mockTrigger(runContextFactory, first);
        first.evaluate(context.getKey(), context.getValue());

        Trigger second = stubbedTrigger(triggerId, "d", "/a:/b", Map.of());
        second.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(second, 1)).containsExactly((String) null);
    }

    @Test
    void shouldNotFireForExistingFilesWhenPathChanges() throws Exception {
        String triggerId = IdUtils.create();
        Trigger folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of(file("file-in-a"))));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        Trigger folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of(file("file-in-b"))));
        Optional<Execution> execution = folderB.evaluate(context.getKey(), context.getValue());

        assertThat(execution).isEmpty();
    }

    @Test
    void shouldIgnoreDeltaLinkWhenStoredWithoutScope() throws Exception {
        String triggerId = IdUtils.create();
        Trigger trigger = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Map<String, StatefulTriggerService.Entry> legacyState = new HashMap<>();
        legacyState.put("__graphDeltaLink", new StatefulTriggerService.Entry(
            "__graphDeltaLink", "https://drive-wide-delta-link", Instant.now(), Instant.now()));
        StatefulTriggerService.writeState(context.getKey().getRunContext(), stateKey(triggerId), legacyState, Optional.empty());

        trigger.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(trigger, 1)).containsExactly((String) null);
    }

    private Trigger triggerFor(String triggerId, String path) {
        return triggerFor(triggerId, DRIVE_ID, path);
    }

    private Trigger triggerFor(String triggerId, String driveId, String path) {
        return Trigger.builder()
            .id(triggerId)
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue("mock-tenant"))
            .clientId(Property.ofValue("mock-client"))
            .clientSecret(Property.ofValue("mock-secret"))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue(path))
            .stateKey(Property.ofValue(stateKey(triggerId)))
            .build();
    }

    private Trigger stubbedTrigger(String triggerId, String path, Map<String, List<DriveItem>> filesByPath) throws Exception {
        return stubbedTrigger(triggerId, DRIVE_ID, path, filesByPath);
    }

    private Trigger stubbedTrigger(String triggerId, String driveId, String path, Map<String, List<DriveItem>> filesByPath) throws Exception {
        Trigger trigger = spy(triggerFor(triggerId, driveId, path));
        doAnswer(invocation -> {
            String requestedPath = invocation.getArgument(3);
            DeltaGetResponse response = new DeltaGetResponse();
            response.setValue(new ArrayList<>(filesByPath.getOrDefault(requestedPath, List.of())));
            response.setOdataDeltaLink("https://delta-link" + requestedPath);
            return response;
        }).when(trigger).executeDeltaQuery(any(), any(), any(), any(), any());
        return trigger;
    }

    private static String stateKey(String triggerId) {
        return "oneshare-path-scope-" + triggerId;
    }

    private static List<String> deltaLinksPassedTo(Trigger trigger, int calls) throws Exception {
        ArgumentCaptor<String> deltaLink = ArgumentCaptor.forClass(String.class);
        verify(trigger, times(calls)).executeDeltaQuery(any(), any(), any(), any(), deltaLink.capture());
        return deltaLink.getAllValues();
    }

    private static DriveItem file(String id) {
        DriveItem item = new DriveItem();
        item.setId(id);
        item.setName(id + ".txt");
        item.setFile(new File());
        item.setETag("v1");
        item.setLastModifiedDateTime(OffsetDateTime.now());
        return item;
    }
}
