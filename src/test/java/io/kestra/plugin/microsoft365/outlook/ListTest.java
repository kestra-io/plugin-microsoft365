
package io.kestra.plugin.microsoft365.outlook;

import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.Message;
import io.kestra.plugin.microsoft365.graph.Page;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.microsoft365.outlook.utils.GraphMailUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Collections;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;

import io.kestra.core.junit.annotations.KestraTest;
import jakarta.inject.Inject;

@KestraTest
public class ListTest {

    @Mock
    private GraphClient graphClient;

    @Inject
    private RunContextFactory runContextFactory;

    private List list;

    @BeforeEach
    void setUp() {
        list = List.builder()
            .id("list-task-" + IdUtils.create())
            .type(List.class.getName())
            .tenantId(Property.ofValue("test"))
            .clientId(Property.ofValue("test"))
            .clientSecret(Property.ofValue("test"))
            .build();
    }

    @Test
    void run() throws Exception {
        List spy = Mockito.spy(list);
        Mockito.doReturn(graphClient).when(spy).createGraphClient(any());

        try (MockedStatic<GraphMailUtils> utilities = Mockito.mockStatic(GraphMailUtils.class)) {
            RunContext runContext = runContextFactory.of();

            var message = new Message("123", "Test Subject", null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
            var page = new Page<>(Collections.singletonList(message), null, null);

            utilities.when(() -> GraphMailUtils.fetchMessages(any(), any(), any(), any(), any(), any())).thenReturn(page);

            spy = List.builder()
                .id("list-task-" + IdUtils.create())
                .type(List.class.getName())
                .tenantId(Property.ofValue("test"))
                .clientId(Property.ofValue("test"))
                .clientSecret(Property.ofValue("test"))
                .fetchType(Property.ofValue(FetchType.FETCH))
                .build();

            List.Output output = spy.run(runContext);

            assertThat(output.getCount(), is(1));
            assertThat(output.getMessages().get(0).getId(), is("123"));
        }
    }
}
