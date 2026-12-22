package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.microsoft.graph.models.odataerrors.ODataError;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import com.microsoft.kiota.ApiException;
import com.microsoft.kiota.HttpMethod;
import com.microsoft.kiota.RequestAdapter;
import com.microsoft.kiota.RequestInformation;
import com.microsoft.kiota.http.middleware.options.HeadersInspectionOption;
import com.microsoft.kiota.http.middleware.options.RetryHandlerOption;
import com.microsoft.kiota.serialization.Parsable;
import com.microsoft.kiota.serialization.ParsableFactory;
import io.kestra.core.serializers.JacksonMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

// Goes through the SDK request adapter to get its token renewal and its retry handler, configured by the RetryMode
final class GraphApiClient {
    static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final HashMap<String, ParsableFactory<? extends Parsable>> ERROR_MAPPING = new HashMap<>(
        Map.of("XXX", ODataError::createFromDiscriminatorValue)
    );

    /** Characters that are not allowed as is in a URL path or query (RFC 3986), encoded in relative paths. */
    private static final Map<Character, String> UNSAFE_PATH_CHARACTERS = Map.ofEntries(
        Map.entry(' ', "%20"), Map.entry('#', "%23"), Map.entry('"', "%22"), Map.entry('<', "%3C"), Map.entry('>', "%3E"),
        Map.entry('{', "%7B"), Map.entry('}', "%7D"), Map.entry('|', "%7C"), Map.entry('\\', "%5C"), Map.entry('^', "%5E"),
        Map.entry('`', "%60")
    );

    private final RequestAdapter adapter;
    private final String root;
    private final RetryHandlerOption retryOption;
    private final RetryHandlerOption readOnlyRetryOption;

    GraphApiClient(GraphServiceClient client, RetryMode retryMode) {
        this.adapter = client.getRequestAdapter();
        // the adapter base URL is "<host>/v1.0": only the host is kept so that both API versions can be targeted
        this.root = stripTrailingSlash(adapter.getBaseUrl()).replaceAll("/(v1\\.0|beta)$", "");
        this.retryOption = new RetryHandlerOption(
            (delay, executionCount, request, response) -> retryMode.retries(response.code(), request.method()),
            RetryHandlerOption.DEFAULT_MAX_RETRIES,
            RetryHandlerOption.DEFAULT_DELAY
        );
        // for a call that only reads even though it is not a GET (a $batch made of GET requests)
        this.readOnlyRetryOption = new RetryHandlerOption(
            (delay, executionCount, request, response) -> retryMode.retries(response.code(), "GET"),
            RetryHandlerOption.DEFAULT_MAX_RETRIES,
            RetryHandlerOption.DEFAULT_DELAY
        );
    }

    String root() {
        return root;
    }

    /** Whether an absolute URL targets the Graph host: the access token must never be sent anywhere else. */
    boolean targetsGraph(String url) {
        return url.startsWith(root + "/");
    }

    String url(ApiVersion version, String path, Map<String, String> queryParameters) {
        String base;
        if (isAbsolute(path)) {
            if (!targetsGraph(path)) {
                throw new IllegalArgumentException("Absolute url '%s' must target %s".formatted(path, root));
            }
            base = path;
        } else {
            base = "%s/%s/%s".formatted(root, version.segment(), relativeToVersion(version, path));
        }
        if (queryParameters == null || queryParameters.isEmpty()) {
            return base;
        }
        var query = queryParameters.entrySet().stream()
            .map(e -> "%s=%s".formatted(encode(e.getKey()), encode(e.getValue())))
            .collect(Collectors.joining("&"));
        return base + (base.contains("?") ? "&" : "?") + query;
    }

    // Inside a $batch, urls are relative to the API version and start with a slash
    String batchRelativeUrl(ApiVersion version, String path) {
        if (!isAbsolute(path)) {
            return "/" + relativeToVersion(version, path);
        }
        if (!targetsGraph(path)) {
            throw new IllegalArgumentException("Batch request url '%s' must target %s".formatted(path, root));
        }
        // keep the version segment so that relativeToVersion checks it against the version of the batch
        return "/" + relativeToVersion(version, path.substring(root.length()));
    }

    // Strips the version segment and encodes the characters not valid in a URL (e.g. the # of #EXT# guest users)
    private static String relativeToVersion(ApiVersion version, String path) {
        var relative = stripLeadingSlash(path);
        for (var other : ApiVersion.values()) {
            var segment = other.segment();
            if (relative.equals(segment) || relative.startsWith(segment + "/") || relative.startsWith(segment + "?")) {
                if (other != version) {
                    throw new IllegalArgumentException("Url '%s' targets the `%s` API but `apiVersion` is `%s`: remove the version from the url or set `apiVersion: %s`"
                        .formatted(path, segment, version.name(), other.name()));
                }
                relative = stripLeadingSlash(relative.substring(segment.length()));
                break;
            }
        }
        return encodePath(relative);
    }

    static String encodePath(String path) {
        var result = new StringBuilder(path.length());
        for (var c : path.toCharArray()) {
            result.append(UNSAFE_PATH_CHARACTERS.getOrDefault(c, String.valueOf(c)));
        }
        return result.toString();
    }

    byte[] send(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action) throws IOException {
        return send(method, url, headers, body, action, method == HttpMethod.GET);
    }

    // A readOnly call is retried like a GET on HTTP 503 and 504, whatever its method
    byte[] send(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, boolean readOnly) throws IOException {
        try (InputStream response = open(method, url, headers, body, action, readOnly, null)) {
            if (response == null) {
                return null;
            }
            var bytes = response.readAllBytes();
            return bytes.length == 0 ? null : bytes;
        }
    }

    // Number of bytes written to the file (0 without content) and headers of the response, e.g. the Location of a 202
    record FileResponse(long size, Map<String, List<String>> headers) {
    }

    // Streams the response to a file so that a large content is never held in memory
    FileResponse sendToFile(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, File file) throws IOException {
        var inspection = new HeadersInspectionOption(false, true);
        try (InputStream response = open(method, url, headers, body, action, method == HttpMethod.GET, inspection)) {
            var size = response == null ? 0 : Files.copy(response, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new FileResponse(size, responseHeaders(inspection));
        }
    }

    private static Map<String, List<String>> responseHeaders(HeadersInspectionOption inspection) {
        // lower-case names, as sent over HTTP/2, so that an expression reads them the same way whatever the protocol
        var headers = new TreeMap<String, List<String>>();
        inspection.getResponseHeaders().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
        return headers;
    }

    private InputStream open(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, boolean readOnly,
                             HeadersInspectionOption inspection) {
        var request = new RequestInformation();
        request.httpMethod = method;
        try {
            request.setUri(URI.create(url));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid url '%s' (%s). A literal `%%` must be encoded as `%%25`, e.g. `50%%25 off.txt`."
                .formatted(url, e.getMessage()), e);
        }
        request.addRequestOptions(List.of(readOnly ? readOnlyRetryOption : retryOption));
        if (inspection != null) {
            request.addRequestOptions(List.of(inspection));
        }

        var hasAccept = false;
        var hasContentType = false;
        if (headers != null) {
            for (var header : headers.entrySet()) {
                request.headers.add(header.getKey(), header.getValue());
                hasAccept |= "accept".equalsIgnoreCase(header.getKey());
                hasContentType |= "content-type".equalsIgnoreCase(header.getKey());
            }
        }
        if (!hasAccept) {
            request.headers.add("Accept", "application/json");
        }
        if (body != null) {
            request.content = new ByteArrayInputStream(body);
            if (!hasContentType) {
                request.headers.add("Content-Type", "application/json");
            }
        }

        try {
            return adapter.sendPrimitive(request, ERROR_MAPPING, InputStream.class);
        } catch (ApiException e) {
            throw GraphRequestException.of(e, action);
        } catch (GraphRequestException e) {
            throw e;
        } catch (RuntimeException e) {
            throw GraphRequestException.unreachable(e, action);
        }
    }

    // Fails when the link leaves the Graph host or the page is not a collection, so that a broken page never ends the pagination silently
    static Map<String, Object> nextPage(GraphApiClient api, String nextLink, Map<String, String> headers, String action) throws IOException {
        if (!api.targetsGraph(nextLink)) {
            throw new IllegalStateException("Next page link '%s' does not target %s".formatted(nextLink, api.root()));
        }
        var raw = api.send(HttpMethod.GET, nextLink, headers, null, action);
        if (!(parseJson(raw).orElse(null) instanceof Map<?, ?> page) || !(page.get("value") instanceof List<?>)) {
            throw new IllegalStateException("Could not %s: the response is not a collection page (no `value` array)".formatted(action));
        }
        @SuppressWarnings("unchecked")
        var typed = (Map<String, Object>) page;
        return typed;
    }

    static byte[] toJsonBytes(Object body) throws IOException {
        if (body == null) {
            return null;
        }
        if (body instanceof String s) {
            return s.isBlank() ? null : s.getBytes(StandardCharsets.UTF_8);
        }
        return JacksonMapper.ofJson().writeValueAsBytes(body);
    }

    static Optional<Object> parseJson(byte[] body) {
        if (body == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(JSON_READER.readValue(body));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    // fails on content after the first JSON value (e.g. a JSON-lines file), which is then kept as a file, not truncated
    private static final ObjectReader JSON_READER = JacksonMapper.ofJson().readerFor(Object.class)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    // Only parses a file that starts like JSON, so that a large binary is never read for nothing
    static Optional<Object> parseJsonFile(File file) throws IOException {
        try (var in = Files.newInputStream(file.toPath())) {
            int c;
            do {
                c = in.read();
            } while (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0xEF || c == 0xBB || c == 0xBF);
            if (c != '{' && c != '[') {
                return Optional.empty();
            }
        }
        try {
            return Optional.ofNullable(JSON_READER.readValue(file));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    static Optional<String> header(Map<String, ?> headers, String name) {
        if (headers == null) {
            return Optional.empty();
        }
        return headers.entrySet().stream()
            .filter(h -> name.equalsIgnoreCase(h.getKey()))
            .map(Map.Entry::getValue)
            .map(GraphApiClient::firstValue)
            .filter(v -> v != null && !v.isBlank())
            .findFirst();
    }

    private static String firstValue(Object value) {
        if (value instanceof Set<?> set) {
            return set.isEmpty() ? null : String.valueOf(set.iterator().next());
        }
        if (value instanceof Iterable<?> iterable) {
            var it = iterable.iterator();
            return it.hasNext() ? String.valueOf(it.next()) : null;
        }
        return value == null ? null : String.valueOf(value);
    }

    private static boolean isAbsolute(String path) {
        return path.startsWith("https://") || path.startsWith("http://");
    }

    private static String encode(String value) {
        // OData expressions must keep spaces as %20 ('+' is a literal plus sign for Graph)
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String stripLeadingSlash(String path) {
        var result = path;
        while (result.startsWith("/")) {
            result = result.substring(1);
        }
        return result;
    }

    private static String stripTrailingSlash(String url) {
        var result = url;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
