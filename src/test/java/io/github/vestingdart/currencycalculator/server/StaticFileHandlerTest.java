package io.github.vestingdart.currencycalculator.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

import static io.github.vestingdart.currencycalculator.server.TestServer.header;
import static io.github.vestingdart.currencycalculator.server.TestServer.json;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The dashboard files. The real dashboard may or may not be on the class path while the tests run,
 * so these tests use their own files in {@code src/test/resources/web/test-only/}.
 */
class StaticFileHandlerTest {

    private static final String SAMPLE = "/test-only/sample.txt";
    private static final String LARGE_CSS = "/test-only/large.css";

    private TestServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = TestServer.start();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    // ---------------------------------------------------------------- which file a URL means

    @ParameterizedTest
    @CsvSource({
            "/,                   /web/index.html",
            "/app.js,             /web/app.js",
            "/css/,               /web/css/index.html",
            "/icons/flags/de.svg, /web/icons/flags/de.svg"})
    void mapsUrlsToFilesBelowTheWebFolder(String path, String file) {
        assertThat(StaticFileHandler.resolve(URI.create("http://localhost" + path))).hasValue(file);
    }

    @Test
    void anEmptyPathIsTheStartPage() {
        assertThat(StaticFileHandler.resolve(URI.create("http://localhost"))).hasValue("/web/index.html");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/../app.properties", "/css/../../catalog/assets.json", "/%2e%2e/app.properties",
            "/css%5C..%5Capp.properties", "/css//app.css", "/app.js%00.png"})
    void rejectsPathsThatCouldLeaveTheWebFolder(String path) {
        assertThat(StaticFileHandler.resolve(URI.create("http://localhost" + path))).isEmpty();
    }

    // ---------------------------------------------------------------- serving files

    @Test
    void servesAFileWithItsTypeAnEtagAndCacheHeaders() throws IOException {
        byte[] file = resource("/web/test-only/sample.txt");

        HttpResponse<byte[]> response = server.getBytes(SAMPLE);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(file);
        assertThat(header(response, "Content-Type")).isEqualTo("text/plain; charset=utf-8");
        assertThat(header(response, "ETag")).matches("\"[0-9a-f]+-" + file.length + "\""); // checksum and length
        assertThat(header(response, "Cache-Control")).isEqualTo("public, max-age=300, must-revalidate");
        assertThat(header(response, "Vary")).isEqualTo("Accept-Encoding");
        assertThat(header(response, "X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(header(response, "Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(header(response, "X-Frame-Options")).isEqualTo("SAMEORIGIN");
    }

    @ParameterizedTest
    @CsvSource({
            "/test-only/page.html,  text/html; charset=utf-8,        no-cache",
            "/test-only/large.css,  text/css; charset=utf-8,         'public, max-age=300, must-revalidate'",
            "/test-only/data.json,  application/json; charset=utf-8, 'public, max-age=300, must-revalidate'",
            "/test-only/sample.txt, text/plain; charset=utf-8,       'public, max-age=300, must-revalidate'",
            "/test-only/blob.bin,   application/octet-stream,        'public, max-age=300, must-revalidate'"})
    void setsTheContentTypeFromTheExtension(String path, String contentType, String cacheControl) {
        HttpResponse<String> response = server.get(path);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(header(response, "Content-Type")).isEqualTo(contentType);
        // pages are checked on every visit, so a new version of the app shows up at once
        assertThat(header(response, "Cache-Control")).isEqualTo(cacheControl);
    }

    @Test
    void answers304WhenTheBrowserHasTheFileAlready() {
        String etag = header(server.get(SAMPLE), "ETag");

        HttpResponse<String> notModified = server.get(SAMPLE, "If-None-Match", etag);

        assertThat(notModified.statusCode()).isEqualTo(304);
        assertThat(notModified.body()).isEmpty();
        assertThat(header(notModified, "ETag")).isEqualTo(etag);
        assertThat(header(notModified, "X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(server.get(SAMPLE, "If-None-Match", "\"0-0\"").statusCode()).isEqualTo(200);
    }

    @Test
    void compressesTextFilesWhenTheBrowserAcceptsGzip() throws IOException {
        byte[] file = resource("/web/test-only/large.css");

        HttpResponse<byte[]> gzipped = server.getBytes(LARGE_CSS, "Accept-Encoding", "gzip, deflate, br");

        assertThat(header(gzipped, "Content-Encoding")).isEqualTo("gzip");
        assertThat(gzipped.body().length).isLessThan(file.length);
        assertThat(gunzip(gzipped.body())).isEqualTo(file);

        HttpResponse<byte[]> plain = server.getBytes(LARGE_CSS);
        assertThat(plain.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(plain.body()).isEqualTo(file);
    }

    @Test
    void doesNotCompressSmallOrBinaryFiles() {
        assertThat(server.get(SAMPLE, "Accept-Encoding", "gzip").headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(server.get("/test-only/blob.bin", "Accept-Encoding", "gzip").headers()
                .firstValue("Content-Encoding")).isEmpty();
    }

    @Test
    void headGetsTheHeadersWithoutTheFile() {
        HttpResponse<String> head = server.send("HEAD", SAMPLE, null);

        assertThat(head.statusCode()).isEqualTo(200);
        assertThat(head.body()).isEmpty();
        assertThat(header(head, "Content-Type")).isEqualTo("text/plain; charset=utf-8");
        assertThat(head.headers().firstValue("ETag")).isPresent();
    }

    @Test
    void onlyGetAndHeadAreAllowed() {
        HttpResponse<String> post = server.send("POST", SAMPLE, "x");

        assertThat(post.statusCode()).isEqualTo(405);
        assertThat(header(post, "Allow")).isEqualTo("GET, HEAD"); // a 405 must say what is allowed
        assertThat(json(post).path("error").asText()).isEqualTo("Method not allowed");
    }

    @Test
    void unknownFilesAre404WithAJsonMessage() {
        HttpResponse<String> missing = server.get("/test-only/missing.js");

        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(json(missing).path("error").asText()).isEqualTo("Not found: /test-only/missing.js");
    }

    @Test
    void doesNotListTheFilesOfAFolder() {
        // Started from target/classes or an IDE, the class path has real folders - and a class
        // loader "opens" a folder as a list of its file names.
        HttpResponse<String> folder = server.get("/test-only");

        assertThat(folder.statusCode()).isEqualTo(404);
        assertThat(folder.body()).doesNotContain("sample.txt");
        assertThat(server.get("/test-only/").statusCode()).isEqualTo(404); // it has no index.html
    }

    // ---------------------------------------------------------------- requests a browser would not send

    @ParameterizedTest
    @ValueSource(strings = {
            "/test-only/../test-only/sample.txt",
            "/test-only/%2e%2e/test-only/sample.txt",
            "/test-only//sample.txt",
            "/test-only%5Csample.txt",
            "/test-only/sample.txt%00"})
    void refusesSuspiciousPaths(String requestTarget) {
        assertThat(server.rawStatus(requestTarget)).isEqualTo(404);
    }

    @Test
    void aRawBackslashDoesNotEvenReachTheHandler() {
        assertThat(server.rawStatus("/test-only\\sample.txt")).isEqualTo(400); // refused by the JDK's server
    }

    // ---------------------------------------------------------------- folders, on disk and in jars

    @Test
    void knowsFoldersFromFiles(@TempDir Path folder) throws IOException {
        Path file = Files.writeString(folder.resolve("file.txt"), "x");

        assertThat(StaticFileHandler.isDirectory(folder.toUri().toURL())).isTrue();
        assertThat(StaticFileHandler.isDirectory(file.toUri().toURL())).isFalse();
        assertThat(StaticFileHandler.isDirectory(URI.create("http://localhost/x").toURL())).isFalse();
    }

    @Test
    void knowsFoldersFromFilesInsideAJar() {
        // JUnit's own jar is a handy example: org/junit/jupiter/api/ is a folder, Test.class a file
        URL folder = Test.class.getResource("/org/junit/jupiter/api");
        URL file = Test.class.getResource("Test.class");

        assertThat(folder).isNotNull();
        assertThat(folder.getProtocol()).isEqualTo("jar");
        assertThat(StaticFileHandler.isDirectory(folder)).isTrue();
        assertThat(StaticFileHandler.isDirectory(file)).isFalse();
    }

    // ---------------------------------------------------------------- --web-dir

    @Test
    void servesTheDashboardFromAFolderAndShowsEditsAtOnce(@TempDir Path webDir) throws IOException {
        Files.writeString(webDir.resolve("index.html"), "<h1>Development</h1>");
        Files.createDirectories(webDir.resolve("js"));
        Files.writeString(webDir.resolve("js/app.js"), "console.log(1);");

        try (TestServer development = TestServer.withWebDir(webDir)) {
            HttpResponse<String> start = development.get("/");
            assertThat(start.statusCode()).isEqualTo(200);
            assertThat(start.body()).isEqualTo("<h1>Development</h1>");
            assertThat(header(start, "Content-Type")).isEqualTo("text/html; charset=utf-8");

            HttpResponse<String> before = development.get("/js/app.js");
            Files.writeString(webDir.resolve("js/app.js"), "console.log(2);");
            HttpResponse<String> after = development.get("/js/app.js");

            assertThat(after.body()).isEqualTo("console.log(2);"); // read again for every request
            assertThat(header(after, "ETag")).isNotEqualTo(header(before, "ETag"));

            assertThat(development.get("/js").statusCode()).isEqualTo(404);  // a folder
            assertThat(development.get("/js/").statusCode()).isEqualTo(404); // without index.html
            assertThat(development.get("/missing.css").statusCode()).isEqualTo(404);
            assertThat(development.get(SAMPLE).statusCode()).isEqualTo(404); // only the folder, not the class path
            assertThat(development.rawStatus("/../" + webDir.getFileName() + "/index.html")).isEqualTo(404);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = StaticFileHandlerTest.class.getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return in.readAllBytes();
        }
    }

    private static byte[] gunzip(byte[] bytes) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return in.readAllBytes();
        }
    }
}
