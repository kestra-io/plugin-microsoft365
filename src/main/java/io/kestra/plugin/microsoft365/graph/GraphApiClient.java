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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Raw Microsoft Graph client built on the request adapter of a {@link GraphServiceClient}.
 * <p>
 * Going through the SDK request adapter (instead of a plain HTTP client) gives every call the Graph SDK middleware:
 * bearer token acquisition and renewal through the Azure Identity credential (tokens are cached and refreshed before
 * expiry, so long paginations never fail on an expired token), and the retry handler that honours `Retry-After`.
 * Which statuses the retry handler resends is set by the {@link RetryMode}.
 */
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
        // the adapter base URL is "<host>/v1.0"; keep only the host so that both API versions can be targeted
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

    /**
     * Converts a path or an absolute Graph URL to the form expected inside a {@code $batch} request: relative to the
     * API version and starting with {@code /}.
     */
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

    /**
     * Strips the leading slashes and an explicit version segment matching {@code version}, and encodes the characters
     * that are not valid in a URL (e.g. the {@code #} of guest user principal names, {@code #EXT#}).
     */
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

    /**
     * @param readOnly whether the call only reads: it is then retried like a {@code GET} when Graph is unavailable
     *                 (HTTP 503 and 504), whatever its method
     */
    byte[] send(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, boolean readOnly) throws IOException {
        try (InputStream response = open(method, url, headers, body, action, readOnly)) {
            if (response == null) {
                return null;
            }
            var bytes = response.readAllBytes();
            return bytes.length == 0 ? null : bytes;
        }
    }

    /**
     * Sends a request and streams its response to a file, so that large contents (e.g. a file download) are never
     * held in memory.
     *
     * @return the number of bytes written, {@code 0} when the response has no content
     */
    long sendToFile(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, File file) throws IOException {
        try (InputStream response = open(method, url, headers, body, action, method == HttpMethod.GET)) {
            if (response == null) {
                return 0;
            }
            return Files.copy(response, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private InputStream open(HttpMethod method, String url, Map<String, String> headers, byte[] body, String action, boolean readOnly) {
        var request = new RequestInformation();
        request.httpMethod = method;
        try {
            request.setUri(URI.create(url));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid url '%s' (%s). A literal `%%` must be encoded as `%%25`, e.g. `50%%25 off.txt`."
                .formatted(url, e.getMessage()), e);
        }
        request.addRequestOptions(List.of(readOnly ? readOnlyRetryOption : retryOption));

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

    /**
     * Reads the next page of a collection with GET. Fails when the link leaves the Graph host (the token must never be
     * sent elsewhere) or when the page is not a collection, so that a broken page never ends the pagination silently.
     */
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

    /**
     * Parses a file as JSON only when it starts like a JSON object or array, so that a large binary content is never
     * read to find out that it is not JSON.
     */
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
