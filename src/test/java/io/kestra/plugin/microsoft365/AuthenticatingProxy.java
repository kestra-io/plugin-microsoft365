package io.kestra.plugin.microsoft365;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal in-process HTTP proxy that answers 407 until it receives the right Basic {@code Proxy-Authorization},
 * then forwards absolute-form requests and CONNECT tunnels to the real target.
 */
public class AuthenticatingProxy implements AutoCloseable {
    private final ServerSocket server;
    private final String expectedAuthorization;
    private final ExecutorService pool = Executors.newCachedThreadPool(runnable -> {
        var thread = new Thread(runnable, "authenticating-proxy");
        thread.setDaemon(true);
        return thread;
    });

    private final List<String> authenticatedRequests = new CopyOnWriteArrayList<>();
    private final List<String> attemptedRequests = new CopyOnWriteArrayList<>();
    private final AtomicInteger rejected = new AtomicInteger();
    private final AtomicInteger openTunnels = new AtomicInteger();
    private final boolean refuseTunnels;

    public AuthenticatingProxy(String username, String password) throws IOException {
        this(username, password, false);
    }

    /** With {@code refuseTunnels}, authenticated CONNECTs are recorded then answered 403 instead of reaching the target. */
    public AuthenticatingProxy(String username, String password, boolean refuseTunnels) throws IOException {
        this.refuseTunnels = refuseTunnels;
        this.expectedAuthorization = "Basic " + Base64.getEncoder()
            .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        pool.submit(this::acceptLoop);
    }

    public int port() {
        return server.getLocalPort();
    }

    /** "METHOD target" of every request that carried the right credentials. */
    public List<String> authenticatedRequests() {
        return authenticatedRequests;
    }

    /** "METHOD target" of every request, whether or not it carried the right credentials. */
    public List<String> attemptedRequests() {
        return attemptedRequests;
    }

    public int openTunnelCount() {
        return openTunnels.get();
    }

    public int rejectedCount() {
        return rejected.get();
    }

    @Override
    public void close() throws IOException {
        server.close();
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                var client = server.accept();
                pool.submit(() -> handle(client));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            var in = new BufferedInputStream(client.getInputStream());
            var out = client.getOutputStream();

            while (true) {
                var requestLine = readLine(in);
                if (requestLine == null || requestLine.isEmpty()) {
                    return;
                }

                var headerLines = new ArrayList<String>();
                String authorization = null;
                var contentLength = 0;
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    var lower = line.toLowerCase();
                    if (lower.startsWith("proxy-authorization:")) {
                        authorization = line.substring(line.indexOf(':') + 1).trim();
                    } else if (!lower.startsWith("proxy-connection:") && !lower.startsWith("connection:") && !lower.startsWith("upgrade:")) {
                        headerLines.add(line);
                    }
                    if (lower.startsWith("content-length:")) {
                        contentLength = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    }
                }
                var body = in.readNBytes(contentLength);

                attemptedRequests.add(requestLine.substring(0, requestLine.lastIndexOf(' ')));
                if (!expectedAuthorization.equals(authorization)) {
                    rejected.incrementAndGet();
                    out.write(("HTTP/1.1 407 Proxy Authentication Required\r\n"
                        + "Proxy-Authenticate: Basic realm=\"test\"\r\n"
                        + "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    continue;
                }

                var parts = requestLine.split(" ");
                authenticatedRequests.add(parts[0] + " " + parts[1]);

                if ("CONNECT".equals(parts[0]) && refuseTunnels) {
                    out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    return;
                }
                if ("CONNECT".equals(parts[0])) {
                    tunnel(parts[1], in, out, client);
                } else {
                    forward(parts[0], URI.create(parts[1]), headerLines, body, out);
                }
                return;
            }
        } catch (IOException ignored) {
            // the client hung up
        }
    }

    private void forward(String method, URI target, List<String> headerLines, byte[] body, OutputStream out) throws IOException {
        var port = target.getPort() == -1 ? 80 : target.getPort();
        try (var upstream = new Socket(InetAddress.getLoopbackAddress(), port)) {
            var path = target.getRawPath().isEmpty() ? "/" : target.getRawPath();
            var request = new StringBuilder(method + " " + path
                + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery()) + " HTTP/1.1\r\n");
            headerLines.forEach(header -> request.append(header).append("\r\n"));
            request.append("Connection: close\r\n\r\n");

            var upstreamOut = upstream.getOutputStream();
            upstreamOut.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            upstreamOut.write(body);
            upstreamOut.flush();
            upstream.getInputStream().transferTo(out);
            out.flush();
        }
    }

    private void tunnel(String hostAndPort, InputStream in, OutputStream out, Socket client) throws IOException {
        var separator = hostAndPort.lastIndexOf(':');
        try (var upstream = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(hostAndPort.substring(separator + 1)))) {
            openTunnels.incrementAndGet();
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            var pump = pool.submit(() -> {
                try {
                    upstream.getInputStream().transferTo(out);
                } catch (IOException ignored) {
                    // tunnel closed
                } finally {
                    try {
                        client.shutdownOutput();
                    } catch (IOException ignored) {
                        // already closed
                    }
                }
            });
            try {
                in.transferTo(upstream.getOutputStream());
                upstream.shutdownOutput();
                pump.get();
            } catch (IOException | InterruptedException | ExecutionException ignored) {
                // tunnel closed
            } finally {
                openTunnels.decrementAndGet();
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        var buffer = new ByteArrayOutputStream();
        int read;
        while ((read = in.read()) != -1) {
            if (read == '\n') {
                var bytes = buffer.toByteArray();
                var length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            buffer.write(read);
        }
        return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.ISO_8859_1);
    }
}
