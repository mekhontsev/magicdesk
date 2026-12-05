package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;

/** Shared HTTP transport; authentication and file publication belong to the caller. */
final class HttpGet {
    interface Connections { HttpURLConnection open(URI uri) throws IOException; }
    interface Reader<T> { T read(HttpURLConnection connection) throws IOException; }
    static final Connections SYSTEM = uri -> (HttpURLConnection) uri.toURL().openConnection();
    static final int MAX_REQUESTS = 8;

    private HttpGet() { }

    static void requireHttp(URI uri) throws IOException {
        if ((!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getPort() > 65535 || uri.getPort() == 0) {
            throw new IOException("Use an HTTP(S) URL without userinfo or fragments");
        }
    }

    private static URI redirect(URI current, HttpURLConnection connection) throws IOException {
        final String location = connection.getHeaderField("Location");
        if (location == null || location.isBlank()) throw new IOException("HTTP redirect has no Location");
        final URI next;
        try {
            // URI.resolve treats a query-only reference as relative to the parent directory.
            if (location.startsWith("?")) {
                String resource = current.toString();
                int query = resource.indexOf('?');
                next = URI.create((query < 0 ? resource : resource.substring(0, query)) + location);
            } else next = current.resolve(location);
        }
        catch (IllegalArgumentException error) { throw new IOException("Invalid HTTP redirect", error); }
        requireHttp(next);
        if ("https".equalsIgnoreCase(current.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
            throw new IOException("HTTP redirect cannot downgrade HTTPS");
        }
        return next;
    }

    static <T> T read(Connections connections, URI original, Reader<T> reader) throws IOException {
        URI uri = original;
        requireHttp(uri);
        for (int i = 0; i < MAX_REQUESTS; ++i) {
            final HttpURLConnection connection = connections.open(uri);
            try (Closeable release = () -> disconnect(connection)) {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                // EVENT_WAIT: socket connect/read; timeout fails the transfer, never implies completion.
                connection.setConnectTimeout(30_000);
                connection.setReadTimeout(60_000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "MagicDesk/1");
                final int status = connection.getResponseCode();
                switch (status) {
                    case 200, 204 -> { return reader.read(connection); }
                    case 301, 302, 303, 307, 308 -> uri = redirect(uri, connection);
                    default -> throw new IOException("HTTP " + status + " at " + uri.getHost());
                }
            }
        }
        throw new IOException("HTTP redirect limit exceeded");
    }

    private static void disconnect(HttpURLConnection connection) throws IOException {
        try { connection.disconnect(); }
        catch (RuntimeException error) { throw new IOException("Could not close HTTP connection", error); }
    }
}
