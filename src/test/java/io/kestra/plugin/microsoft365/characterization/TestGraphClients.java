package io.kestra.plugin.microsoft365.characterization;

import com.microsoft.graph.serviceclient.GraphServiceClient;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;

/** The only place the characterization tests depend on the client implementation. */
final class TestGraphClients {
    private TestGraphClients() {
    }

    static GraphServiceClient create(String baseUrl) {
        var client = new GraphServiceClient(new AnonymousAuthenticationProvider());
        client.getRequestAdapter().setBaseUrl(baseUrl);
        return client;
    }
}
