package io.kestra.plugin.microsoft365;

import com.microsoft.graph.core.requests.GraphClientFactory;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/** Sends every Graph client built by a task or trigger on this thread to a local server, without a token call. */
public final class GraphRedirect {
    private GraphRedirect() {
    }

    public static MockedStatic<ProxySupport> to(String serverUrl) {
        return Mockito.mockStatic(ProxySupport.class, invocation -> invocation.getMethod().getName().equals("graphClient")
            ? new GraphClient(new AnonymousAuthenticationProvider(), serverUrl + "/v1.0", GraphClientFactory.create().build())
            : invocation.callRealMethod());
    }
}
