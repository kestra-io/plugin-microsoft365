package io.kestra.plugin.microsoft365;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.graph.core.requests.BaseGraphRequestAdapter;
import com.microsoft.kiota.ApiClientBuilder;
import com.microsoft.kiota.HttpMethod;
import com.microsoft.kiota.NativeResponseHandler;
import com.microsoft.kiota.RequestInformation;
import com.microsoft.kiota.authentication.AuthenticationProvider;
import com.microsoft.kiota.serialization.JsonParseNodeFactory;
import com.microsoft.kiota.serialization.JsonSerializationWriterFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.microsoft365.graph.Page;
import okhttp3.OkHttpClient;
import okhttp3.Response;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.HashMap;

/**
 * The few Microsoft Graph REST calls of this plugin, on top of the Graph request adapter, which keeps authentication
 * (bearer token restricted to the Graph hosts), retries and redirects.
 */
public class GraphClient {
    public static final String BASE_URL = "https://graph.microsoft.com/v1.0";

    // Graph dates keep their own offset instead of being moved to the JVM time zone
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson().copy()
        .disable(DeserializationFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE);

    static {
        registerSerializers();
    }

    private final BaseGraphRequestAdapter adapter;

    public GraphClient(AuthenticationProvider authenticationProvider, OkHttpClient httpClient) {
        this(authenticationProvider, BASE_URL, httpClient);
    }

    public GraphClient(AuthenticationProvider authenticationProvider, String baseUrl, OkHttpClient httpClient) {
        this.adapter = new BaseGraphRequestAdapter(authenticationProvider, baseUrl, httpClient);
    }

    // LargeFileUploadTask reads its responses through the Kiota registry, which is empty without the generated SDK
    static void registerSerializers() {
        ApiClientBuilder.registerDefaultSerializer(JsonSerializationWriterFactory::new);
        ApiClientBuilder.registerDefaultDeserializer(JsonParseNodeFactory::new);
    }

    /**
     * Builds a request for a path relative to the Graph base URL. Each {@code {}} is replaced by the next id, encoded
     * as a single path segment; a trailing {@code {?name,...}} declares the query parameters.
     */
    public RequestInformation request(HttpMethod method, String path, String... ids) {
        var template = new StringBuilder("{+baseurl}");
        var parameters = new HashMap<String, Object>();
        parameters.put("baseurl", adapter.getBaseUrl());
        var parts = path.split("\\{}", -1);
        template.append(parts[0]);
        for (var i = 0; i < ids.length; i++) {
            template.append("{id").append(i).append('}').append(parts[i + 1]);
            parameters.put("id" + i, ids[i]);
        }
        return new RequestInformation(method, template.toString(), parameters);
    }

    /** A GET on an absolute {@code @odata.nextLink} or {@code @odata.deltaLink}. */
    public RequestInformation link(String url) {
        var request = new RequestInformation();
        request.httpMethod = HttpMethod.GET;
        request.setUri(URI.create(url));
        return request;
    }

    public static RequestInformation withBody(RequestInformation request, Object body) {
        try {
            request.setStreamContent(new ByteArrayInputStream(MAPPER.writeValueAsBytes(body)), "application/json");
            return request;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Returns {@code null} when Graph answers without a body. */
    public <T> T send(RequestInformation request, Class<T> type) {
        return read(request, MAPPER.constructType(type));
    }

    public <T> Page<T> page(RequestInformation request, Class<T> itemType) {
        return read(request, MAPPER.getTypeFactory().constructParametricType(Page.class, itemType));
    }

    private <T> T read(RequestInformation request, JavaType type) {
        try (var response = execute(request, "application/json")) {
            var body = response.body();
            // Parsed from the stream: attachment pages are large. The length header can be absent, so peek for content
            return body == null || body.source().exhausted() ? null : MAPPER.readValue(body.byteStream(), type);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The response body, to be closed by the caller, or {@code null} on a 204. */
    public InputStream stream(RequestInformation request) {
        var response = execute(request, "application/octet-stream, application/json");
        if (response.code() == 204 || response.body() == null) {
            response.close();
            return null;
        }
        return response.body().byteStream();
    }

    /** For calls whose response body is not read. */
    public void execute(RequestInformation request) {
        execute(request, "application/json").close();
    }

    private Response execute(RequestInformation request, String accept) {
        request.headers.tryAdd("Accept", accept);
        // Takes the raw response, so an error body that is not JSON cannot replace the HTTP status with a parsing failure
        var handler = new NativeResponseHandler();
        request.setResponseHandler(handler);
        adapter.sendPrimitive(request, null, InputStream.class);
        var response = (Response) handler.getValue();
        if (response.isSuccessful()) {
            return response;
        }
        try (response) {
            throw GraphApiException.of(response, MAPPER);
        }
    }
}
