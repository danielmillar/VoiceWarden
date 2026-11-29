package dev.voicewarden.plugin.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateCheckerTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private volatile int status = 200;
    private volatile String body = "{\"tag_name\":\"v1.2.0\",\"name\":\"VoiceWarden 1.2.0\"}";
    private volatile String etag = "\"etag-1\"";
    private volatile byte[] jarBytes = new byte[0];
    private final AtomicInteger jarDownloads = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/latest", exchange -> {
            String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
            if (status == 200 && etag != null && etag.equals(ifNoneMatch)) {
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            if (etag != null && status == 200) {
                exchange.getResponseHeaders().add("ETag", etag);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/download/jar", exchange -> {
            jarDownloads.incrementAndGet();
            byte[] bytes = jarBytes;
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private UpdateChecker checker(String current) {
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/latest");
        return new UpdateChecker(uri, current, Duration.ofSeconds(2));
    }

    private static UpdateChecker.Result await(UpdateChecker checker) throws Exception {
        try (checker) {
            return checker.check().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void reportsANewerRelease() throws Exception {
        UpdateChecker.Result result = await(checker("1.0.0-SNAPSHOT"));
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status());
        assertEquals("1.2.0", result.latest());
    }

    @Test
    void reportsUpToDate() throws Exception {
        assertEquals(UpdateChecker.Status.UP_TO_DATE, await(checker("1.2.0")).status());
        assertEquals(UpdateChecker.Status.UP_TO_DATE, await(checker("1.3.0")).status());
    }

    @Test
    void httpErrorsAndUnreadableBodiesFailGracefully() throws Exception {
        status = 404;
        UpdateChecker.Result notFound = await(checker("1.0.0"));
        assertEquals(UpdateChecker.Status.FAILED, notFound.status());
        assertTrue(notFound.message().contains("404"));
        status = 200;
        body = "<html>rate limited</html>";
        assertEquals(UpdateChecker.Status.FAILED, await(checker("1.0.0")).status());
    }

    @Test
    void unreachableServerFailsGracefully() throws Exception {
        URI closed = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/latest");
        server.stop(0);
        try (UpdateChecker checker = new UpdateChecker(closed, "1.0.0", Duration.ofSeconds(1))) {
            UpdateChecker.Result result = checker.check().get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.Status.FAILED, result.status());
            assertTrue(!result.message().isBlank());
        }
    }

    @Test
    void versionsCompareNumericallyAndPreReleasesSortFirst() {
        assertTrue(UpdateChecker.compare("1.10.0", "1.9.0") > 0);
        assertTrue(UpdateChecker.compare("v1.0.0", "1.0.0-SNAPSHOT") > 0);
        assertEquals(0, UpdateChecker.compare("1.0", "1.0.0"));
        assertEquals(Optional.of("2.0.1"), UpdateChecker.parseVersion("2.0.1\n"));
        assertEquals(Optional.empty(), UpdateChecker.parseVersion("nope"));
        assertEquals("https://api.github.com/repos/danielmillar/VoiceWarden/releases/latest",
                UpdateChecker.DEFAULT_RELEASES_URI.toString());
    }

    @Test
    void etagCachesResultOn304NotModified() throws Exception {
        try (UpdateChecker checker = checker("1.0.0")) {
            UpdateChecker.Result first = checker.check().get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, first.status());
            assertEquals("1.2.0", first.latest());

            UpdateChecker.Result second = checker.check().get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, second.status());
            assertEquals("1.2.0", second.latest());
        }
    }

    @Test
    void stageUpdateDownloadsVerifiesReplacesOlderVoiceWardenJarAndSkipsRedownload() throws Exception {
        jarBytes = fakePluginJar("VoiceWarden", "2.0.0");
        String sha256 = sha256(jarBytes);
        String downloadUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/download/jar";
        body = """
                {
                  "tag_name": "v2.0.0",
                  "assets": [
                    {
                      "name": "VoiceWarden-2.0.0-sources.jar",
                      "browser_download_url": "%s"
                    },
                    {
                      "name": "VoiceWarden-2.0.0.jar",
                      "browser_download_url": "%s",
                      "digest": "sha256:%s"
                    }
                  ]
                }
                """.formatted(downloadUrl, downloadUrl, sha256);

        Path updateDir = tempDir.resolve("update");
        Files.createDirectories(updateDir);
        Path olderVoiceWarden = updateDir.resolve("VoiceWarden-1.9.0.jar");
        Files.write(olderVoiceWarden, fakePluginJar("VoiceWarden", "1.9.0"));
        Path otherPlugin = updateDir.resolve("OtherPlugin-1.0.0.jar");
        Files.write(otherPlugin, fakePluginJar("OtherPlugin", "1.0.0"));

        try (UpdateChecker checker = checker("1.1.0")) {
            UpdateChecker.StageResult staged = checker.stageUpdate(updateDir).get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.StageStatus.STAGED, staged.status());
            assertEquals("2.0.0", staged.latest());
            assertEquals("VoiceWarden-2.0.0.jar", staged.fileName());
            assertTrue(Files.isRegularFile(updateDir.resolve("VoiceWarden-2.0.0.jar")));
            assertFalse(Files.exists(olderVoiceWarden));
            assertTrue(Files.isRegularFile(otherPlugin));
            assertEquals(1, jarDownloads.get());

            UpdateChecker.StageResult second = checker.stageUpdate(updateDir).get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.StageStatus.ALREADY_STAGED, second.status());
            assertEquals(1, jarDownloads.get());
        }
    }

    @Test
    void stageUpdateRejectsBadHashAndInvalidPluginJar() throws Exception {
        jarBytes = fakePluginJar("VoiceWarden", "2.0.0");
        String downloadUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/download/jar";
        body = """
                {
                  "tag_name": "v2.0.0",
                  "assets": [
                    {
                      "name": "VoiceWarden-2.0.0.jar",
                      "browser_download_url": "%s",
                      "digest": "sha256:0000000000000000000000000000000000000000000000000000000000000000"
                    }
                  ]
                }
                """.formatted(downloadUrl);

        Path updateDir = tempDir.resolve("update-bad-hash");
        try (UpdateChecker checker = checker("1.1.0")) {
            UpdateChecker.StageResult badHash = checker.stageUpdate(updateDir).get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.StageStatus.FAILED, badHash.status());
            assertTrue(badHash.message().contains("SHA-256"));
            assertFalse(Files.exists(updateDir.resolve("VoiceWarden-2.0.0.jar")));
        }

        jarBytes = fakePluginJar("NotVoiceWarden", "2.0.0");
        body = """
                {
                  "tag_name": "v2.0.0",
                  "assets": [
                    {
                      "name": "VoiceWarden-2.0.0.jar",
                      "browser_download_url": "%s"
                    }
                  ]
                }
                """.formatted(downloadUrl);
        Path updateDir2 = tempDir.resolve("update-wrong-plugin");
        try (UpdateChecker checker = checker("1.1.0")) {
            UpdateChecker.StageResult wrongPlugin = checker.stageUpdate(updateDir2).get(5, TimeUnit.SECONDS);
            assertEquals(UpdateChecker.StageStatus.FAILED, wrongPlugin.status());
            assertTrue(wrongPlugin.message().contains("valid VoiceWarden"));
            assertFalse(Files.exists(updateDir2.resolve("VoiceWarden-2.0.0.jar")));
        }
    }

    private static byte[] fakePluginJar(String pluginName, String version) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(out)) {
            jar.putNextEntry(new JarEntry("paper-plugin.yml"));
            jar.write(("name: " + pluginName + "\nversion: " + version + "\n").getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        return out.toByteArray();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
