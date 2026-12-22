package io.kestra.plugin.microsoft365.characterization;

import com.microsoft.graph.core.requests.GraphClientFactory;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import io.kestra.plugin.microsoft365.GraphClient;

/** The only place the characterization tests depend on the client implementation. */
final class TestGraphClients {
    private TestGraphClients() {
    }

    static GraphClient create(String baseUrl) {
        return new GraphClient(new AnonymousAuthenticationProvider(), baseUrl, GraphClientFactory.create().build());
    }
}
