package io.kestra.plugin.microsoft365.oneshare;

import com.devskiller.friendly_id.FriendlyId;
import com.google.common.collect.ImmutableMap;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.microsoft365.oneshare.models.ItemType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;


import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

@KestraTest
class ListTest extends AbstractOneShareTest {
    @Inject
    private OnesShareTestUtils testUtils;

    
    
    @Test
    void testListFilesTaskConfiguration() {
        // Lightweight configuration test
        List task = List.builder()
            .id("test-list")
            .type(List.class.getName())
            .driveId(Property.ofValue("test-drive"))
            .itemId(Property.ofValue("root"))
            .tenantId(Property.ofValue("mock-tenant"))
            .clientId(Property.ofValue("mock-client"))
            .clientSecret(Property.ofValue("mock-secret"))
            .build();
        
        assertThat(task, notNullValue());
        assertThat(task.getDriveId(), notNullValue());
        assertThat(task.getItemId(), notNullValue());
    }

    // ================== E2E Tests (requires credentials) ==================

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void run() throws Exception {
        String dir = FriendlyId.createFriendlyId();

        // Create parent folder
        Create createFolder = Create.builder()
            .id(CreateTest.class.getSimpleName())
            .type(Create.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .parentId(Property.ofValue("root:/Documents/TestListFiles"))
            .name(Property.ofValue(dir))
            .itemType(Property.ofValue(ItemType.FOLDER))
            .build();
        
        Create.Output folderOutput = createFolder.run(TestsUtils.mockRunContext(
            this.runContextFactory,
            createFolder,
            ImmutableMap.of(
                "tenantId", tenantId,
                "clientId", clientId,
                "clientSecret", clientSecret,
                "driveId", driveId
            )
        ));

        // Upload 5 files to test directory
        for (int i = 0; i < 5; i++) {
            String fileName = FriendlyId.createFriendlyId() + ".yml";
            testUtils.upload("Documents/TestListFiles/" + dir, fileName);
        }

        // List files in the folder
        List task = task()
            .itemId(Property.ofValue(folderOutput.getFile().getId()))
            .build();
        
        List.Output run = task.run(TestsUtils.mockRunContext(
            this.runContextFactory,
            task,
            ImmutableMap.of(
                "tenantId", tenantId,
                "clientId", clientId,
                "clientSecret", clientSecret,
                "driveId", driveId
            )
        ));
        
        assertThat(run.getFiles().size(), greaterThanOrEqualTo(5));

        // Test listing root folder
        List rootTask = task()
            .itemId(Property.ofValue("root"))
            .build();
        
        List.Output rootRun = rootTask.run(TestsUtils.mockRunContext(
            this.runContextFactory,
            rootTask,
            ImmutableMap.of(
                "tenantId", tenantId,
                "clientId", clientId,
                "clientSecret", clientSecret,
                "driveId", driveId
            )
        ));
        
        assertThat(rootRun.getFiles().size(), greaterThanOrEqualTo(1));
    }

    private static List.ListBuilder<?, ?> task() {
        return List.builder()
            .id(ListTest.class.getSimpleName())
            .type(List.class.getName())
            .tenantId(Property.ofValue("{{ inputs.tenantId }}"))
            .clientId(Property.ofValue("{{ inputs.clientId }}"))
            .clientSecret(Property.ofValue("{{ inputs.clientSecret }}"))
            .driveId(Property.ofValue("{{ inputs.driveId }}"));
    }
}