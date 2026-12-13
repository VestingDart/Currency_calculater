package io.github.vestingdart.currencycalculator.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;

/**
 * Serves the dashboard (HTML, CSS, JavaScript, icons) from the {@code web/} folder on the classpath,
 * i.e. from inside the jar - or, for development, from a folder on disk ({@code --web-dir}).
 *
 * <ul>
 *   <li>Path traversal ({@code /../}) is rejected, and so are folders.</li>
 *   <li>Files from the jar are read once and kept in memory, with an ETag so browsers can
 *       revalidate cheaply. Files from a folder are read on every request, so edits show up
 *       after a reload.</li>
 *   <li>Text files are gzip-compressed when the browser supports it.</li>
 * </ul>
 */
final class StaticFileHandler implements HttpHandler {

    private static final String ROOT = "/web";
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("webp", "image/webp"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("md", "text/plain; charset=utf-8"),
            Map.entry("webmanifest", "application/manifest+json"));

    /** A file loaded from the classpath. {@code gzipped} is null for binary files or tiny files. */
    private record Resource(byte[] bytes, byte[] gzipped, String contentType, String etag) {
    }

    private final Map<String, Resource> cache = new ConcurrentHashMap<>();
    private final Path webDir;

    /** Serves the dashboard that is built into the jar. */
    StaticFileHandler() {
        this(null);
    }

    /** @param webDir folder to serve instead of the built-in files, or {@code null} */
    StaticFileHandler(Path webDir) {
        this.webDir = webDir == null ? null : webDir.toAbsolutePath().normalize();
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().set("Allow", "GET, HEAD"); // HTTP requires it for a 405
                HttpExchanges.sendError(exchange, 405, "Method not allowed");
                return;
            }
            Optional<String> path = resolve(exchange.getRequestURI());
            Optional<Resource> resource = path.flatMap(this::find);
            if (resource.isEmpty()) {
                HttpExchanges.sendError(exchange, 404, "Not found: " + exchange.getRequestURI().getPath());
                return;
            }
            serve(exchange, resource.get(), path.get().endsWith(".html"));
        }
    }

    private void serve(HttpExchange exchange, Resource resource, boolean isHtml) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", resource.contentType());
        headers.set("ETag", resource.etag());
        headers.set("Cache-Control", isHtml ? "no-cache" : "public, max-age=300, must-revalidate");
        headers.set("Vary", "Accept-Encoding");

        String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
        if (resource.etag().equals(ifNoneMatch)) {
            HttpExchanges.addSecurityHeaders(exchange);
            HttpExchanges.sendEmpty(exchange, 304);
            return;
        }
        String acceptEncoding = exchange.getRequestHeaders().getFirst("Accept-Encoding");
        if (resource.gzipped() != null && acceptEncoding != null && acceptEncoding.contains("gzip")) {
            headers.set("Content-Encoding", "gzip");
            HttpExchanges.send(exchange, 200, resource.gzipped());
        } else {
            HttpExchanges.send(exchange, 200, resource.bytes());
        }
    }

    /** Maps a request URI to a classpath path below {@code /web}, or empty if it is not allowed. */
    static Optional<String> resolve(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isEmpty() || path.equals("/")) {
            return Optional.of(ROOT + "/index.html");
        }
        if (path.contains("..") || path.contains("\\") || path.contains("//") || path.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        if (path.endsWith("/")) {
            path = path + "index.html";
        }
        return Optional.of(ROOT + path);
    }

    private Optional<Resource> find(String classpathPath) {
        if (webDir != null) {
            return loadFromFolder(classpathPath);
        }
        Resource cached = cache.get(classpathPath);
        if (cached != null) {
            return Optional.of(cached);
        }
        // Only files that exist are cached, so requests for random URLs cannot fill the memory.
        Optional<Resource> loaded = loadFromClasspath(classpathPath);
        loaded.ifPresent(resource -> cache.put(classpathPath, resource));
        return loaded;
    }

    private Optional<Resource> loadFromClasspath(String classpathPath) {
        URL url = StaticFileHandler.class.getResource(classpathPath);
        if (url == null || isDirectory(url)) {
            return Optional.empty();
        }
        try (InputStream in = url.openStream()) {
            return Optional.of(resource(classpathPath, in.readAllBytes()));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + classpathPath, e);
        }
    }

    /**
     * {@code true} if the URL points to a folder. A class loader "opens" folders, too - from a
     * directory on the class path (when started from an IDE or {@code target/classes}) as a list
     * of the file names, from a jar as an empty file - but neither is something to serve.
     */
    static boolean isDirectory(URL url) {
        try {
            return switch (url.getProtocol()) {
                case "file" -> Files.isDirectory(Path.of(url.toURI()));
                case "jar" -> url.openConnection() instanceof JarURLConnection jar
                        && jar.getJarEntry() != null && jar.getJarEntry().isDirectory();
                default -> false;
            };
        } catch (IOException | URISyntaxException e) {
            return false; // reading the file will report the problem
        }
    }

    private Optional<Resource> loadFromFolder(String classpathPath) {
        Path file = webDir.resolve(classpathPath.substring(ROOT.length() + 1)).normalize();
        if (!file.startsWith(webDir) || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(resource(classpathPath, Files.readAllBytes(file)));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
    }

    private static Resource resource(String path, byte[] bytes) {
        try {
            String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            String contentType = CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
            boolean compressible = contentType.startsWith("text/") || contentType.contains("json")
                    || contentType.contains("svg") || contentType.contains("manifest");
            byte[] gzipped = compressible && bytes.length > 1024 ? gzip(bytes) : null;
            CRC32 crc = new CRC32();
            crc.update(bytes);
            String etag = "\"" + Long.toHexString(crc.getValue()) + "-" + bytes.length + "\"";
            return new Resource(bytes, gzipped, contentType, etag);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not compress " + path, e);
        }
    }

    private static byte[] gzip(byte[] bytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(bytes.length / 3);
        try (GZIPOutputStream gzip = new GZIPOutputStream(buffer)) {
            gzip.write(bytes);
        }
        return buffer.toByteArray();
    }
}
