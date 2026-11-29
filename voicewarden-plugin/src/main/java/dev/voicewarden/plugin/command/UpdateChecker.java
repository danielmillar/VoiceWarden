package dev.voicewarden.plugin.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

public class UpdateChecker implements AutoCloseable {

    public static final URI DEFAULT_RELEASES_URI = URI.create("https://api.github.com/repos/danielmillar/VoiceWarden/releases/latest");
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(60);
    public static final Duration PERIODIC_CHECK_INTERVAL = Duration.ofHours(6);
    public static final String USER_AGENT = "VoiceWarden-UpdateCheck";
    public static final String EXPECTED_PLUGIN_NAME = "VoiceWarden";

    private static final Pattern TAG_NAME = Pattern.compile("\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern VERSION = Pattern.compile("v?\\d+(?:\\.\\d+)*(?:[-+][0-9A-Za-z.-]+)?");
    private static final Pattern PLUGIN_NAME_LINE = Pattern.compile("(?m)^name\\s*:\\s*[\"']?([^\"'#\\r\\n]+)[\"']?\\s*(?:#.*)?$");
    private static final int MAX_ERROR_LENGTH = 120;

    public enum Status {
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        FAILED
    }

    public enum StageStatus {
        STAGED,
        ALREADY_STAGED,
        UP_TO_DATE,
        FAILED
    }

    public record ReleaseAsset(String fileName, URI downloadUri, String sha256) {

        public ReleaseAsset {
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(downloadUri, "downloadUri");
            sha256 = sha256 == null ? "" : sha256.strip().toLowerCase(Locale.ROOT);
        }
    }

    public record Result(Status status, String current, String latest, String message, @Nullable ReleaseAsset asset) {

        public Result(Status status, String current, String latest, String message) {
            this(status, current, latest, message, null);
        }

        public Result {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(current, "current");
            latest = latest == null ? "" : latest;
            message = message == null ? "" : message;
        }
    }

    public record StageResult(StageStatus status, String current, String latest, String fileName, String message) {

        public StageResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(current, "current");
            latest = latest == null ? "" : latest;
            fileName = fileName == null ? "" : fileName;
            message = message == null ? "" : message;
        }
    }

    private final URI releases;
    private final String currentVersion;
    private final Duration timeout;
    private final HttpClient http;
    private final AtomicReference<CompletableFuture<StageResult>> inFlightStage = new AtomicReference<>();
    private volatile @Nullable String cachedEtag;
    private volatile @Nullable Result cachedResult;

    public UpdateChecker(URI releases, String currentVersion, Duration timeout) {
        this.releases = Objects.requireNonNull(releases, "releases");
        this.currentVersion = Objects.requireNonNull(currentVersion, "currentVersion");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public String currentVersion() {
        return currentVersion;
    }

    public CompletableFuture<Result> check() {
        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(releases)
                    .timeout(timeout)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/vnd.github+json")
                    .GET();
            String etag = cachedEtag;
            if (etag != null && !etag.isBlank()) {
                builder.header("If-None-Match", etag);
            }
            request = builder.build();
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(failed("bad release URL " + releases));
        }
        try {
            return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(this::interpret)
                    .exceptionally(error -> failed(describe(error)));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(failed(describe(e)));
        }
    }

    public CompletableFuture<StageResult> stageUpdate(Path updateDir) {
        Objects.requireNonNull(updateDir, "updateDir");
        CompletableFuture<StageResult> existing = inFlightStage.get();
        if (existing != null) {
            return existing;
        }
        CompletableFuture<StageResult> created = new CompletableFuture<>();
        if (!inFlightStage.compareAndSet(null, created)) {
            CompletableFuture<StageResult> raced = inFlightStage.get();
            return raced != null ? raced : stageUpdate(updateDir);
        }
        check().thenCompose(result -> downloadAndStage(result, updateDir))
                .whenComplete((stageResult, error) -> {
                    inFlightStage.compareAndSet(created, null);
                    if (error != null) {
                        created.complete(stageFailed("", "", describe(error)));
                    } else {
                        created.complete(stageResult);
                    }
                });
        return created;
    }

    private CompletableFuture<StageResult> downloadAndStage(Result checkResult, Path updateDir) {
        if (checkResult.status() == Status.FAILED) {
            return CompletableFuture.completedFuture(stageFailed("", "", checkResult.message()));
        }
        if (checkResult.status() == Status.UP_TO_DATE) {
            return CompletableFuture.completedFuture(
                    new StageResult(StageStatus.UP_TO_DATE, currentVersion, checkResult.latest(), "", ""));
        }
        ReleaseAsset asset = checkResult.asset();
        if (asset == null) {
            return CompletableFuture.completedFuture(
                    stageFailed(checkResult.latest(), "", "the release does not include a plugin JAR asset"));
        }
        String safeFileName = sanitizeFileName(asset.fileName());
        if (safeFileName == null) {
            return CompletableFuture.completedFuture(
                    stageFailed(checkResult.latest(), "", "invalid release asset filename: " + asset.fileName()));
        }
        Path destination = updateDir.resolve(safeFileName);
        try {
            if (Files.isRegularFile(destination)
                    && isValidVoiceWardenJar(destination)
                    && matchesExpectedHash(destination, asset.sha256())) {
                return CompletableFuture.completedFuture(
                        new StageResult(StageStatus.ALREADY_STAGED, currentVersion, checkResult.latest(), safeFileName, ""));
            }
            Files.createDirectories(updateDir);
        } catch (IOException e) {
            return CompletableFuture.completedFuture(stageFailed(checkResult.latest(), safeFileName, describe(e)));
        }

        Path tempFile;
        try {
            tempFile = Files.createTempFile(updateDir, safeFileName, ".tmp");
        } catch (IOException e) {
            return CompletableFuture.completedFuture(stageFailed(checkResult.latest(), safeFileName, describe(e)));
        }

        HttpRequest downloadRequest = HttpRequest.newBuilder(asset.downloadUri())
                .timeout(DOWNLOAD_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/octet-stream")
                .GET()
                .build();
        return http.sendAsync(downloadRequest, HttpResponse.BodyHandlers.ofFile(tempFile))
                .thenApply(response -> finalizeDownload(response, tempFile, updateDir, destination, safeFileName,
                        checkResult.latest(), asset.sha256()))
                .exceptionally(error -> {
                    deleteQuietly(tempFile);
                    return stageFailed(checkResult.latest(), safeFileName, describe(error));
                });
    }

    private StageResult finalizeDownload(
            HttpResponse<Path> response,
            Path tempFile,
            Path updateDir,
            Path destination,
            String fileName,
            String latestVersion,
            String expectedSha256) {
        try {
            if (response.statusCode() != 200) {
                return stageFailed(latestVersion, fileName, "download failed with HTTP " + response.statusCode());
            }
            if (!matchesExpectedHash(tempFile, expectedSha256)) {
                return stageFailed(latestVersion, fileName, "downloaded JAR failed SHA-256 verification");
            }
            if (!isValidVoiceWardenJar(tempFile)) {
                return stageFailed(latestVersion, fileName, "downloaded file is not a valid VoiceWarden plugin JAR");
            }
            removeOlderStagedJars(updateDir, destination);
            moveAtomically(tempFile, destination);
            return new StageResult(StageStatus.STAGED, currentVersion, latestVersion, fileName, "");
        } catch (IOException e) {
            return stageFailed(latestVersion, fileName, describe(e));
        } finally {
            deleteQuietly(tempFile);
        }
    }

    Result interpret(HttpResponse<String> response) {
        if (response.statusCode() == 304) {
            Result previous = cachedResult;
            if (previous != null) {
                return previous;
            }
            return failed("release server returned 304 without a cached release");
        }
        if (response.statusCode() != 200) {
            return failed("the release server answered HTTP " + response.statusCode());
        }
        Optional<String> latest = parseVersion(response.body());
        if (latest.isEmpty()) {
            return failed("the release server did not name a version");
        }
        String version = latest.get();
        ReleaseAsset asset = parseAsset(response.body()).orElse(null);
        Result result = compare(version, currentVersion) > 0
                ? new Result(Status.UPDATE_AVAILABLE, currentVersion, version, "", asset)
                : new Result(Status.UP_TO_DATE, currentVersion, version, "", asset);
        response.headers().firstValue("ETag").ifPresent(etag -> cachedEtag = etag);
        cachedResult = result;
        return result;
    }

    public static Optional<String> parseVersion(String body) {
        if (body == null) {
            return Optional.empty();
        }
        Matcher tag = TAG_NAME.matcher(body);
        if (tag.find()) {
            return Optional.of(strip(tag.group(1)));
        }
        String trimmed = body.trim();
        return VERSION.matcher(trimmed).matches() ? Optional.of(strip(trimmed)) : Optional.empty();
    }

    public static Optional<ReleaseAsset> parseAsset(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(body);
        } catch (JsonParseException e) {
            return Optional.empty();
        }
        if (!parsed.isJsonObject()) {
            return Optional.empty();
        }
        JsonElement assetsElement = parsed.getAsJsonObject().get("assets");
        if (assetsElement == null || !assetsElement.isJsonArray()) {
            return Optional.empty();
        }
        JsonArray assets = assetsElement.getAsJsonArray();
        ReleaseAsset fallback = null;
        for (JsonElement element : assets) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject obj = element.getAsJsonObject();
            String name = stringField(obj, "name");
            String url = stringField(obj, "browser_download_url");
            if (name == null || url == null || !isPluginJarName(name)) {
                continue;
            }
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException e) {
                continue;
            }
            String sha256 = parseSha256Digest(stringField(obj, "digest"));
            ReleaseAsset candidate = new ReleaseAsset(name, uri, sha256);
            if (name.toLowerCase(Locale.ROOT).startsWith("voicewarden")) {
                return Optional.of(candidate);
            }
            if (fallback == null) {
                fallback = candidate;
            }
        }
        return Optional.ofNullable(fallback);
    }

    public static int compare(String left, String right) {
        List<Integer> a = numbers(left);
        List<Integer> b = numbers(right);
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            int x = i < a.size() ? a.get(i) : 0;
            int y = i < b.size() ? b.get(i) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        boolean leftPre = isPreRelease(left);
        boolean rightPre = isPreRelease(right);
        if (leftPre != rightPre) {
            return leftPre ? -1 : 1;
        }
        return 0;
    }

    @Override
    public void close() {
        http.shutdownNow();
    }

    private Result failed(String message) {
        return new Result(Status.FAILED, currentVersion, "", message);
    }

    private StageResult stageFailed(String latest, String fileName, String message) {
        return new StageResult(StageStatus.FAILED, currentVersion, latest, fileName, message);
    }

    private static boolean isPluginJarName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar")
                && !lower.endsWith("-sources.jar")
                && !lower.endsWith("-javadoc.jar")
                && !lower.endsWith("-api.jar");
    }

    private static @Nullable String sanitizeFileName(String raw) {
        String trimmed = raw.strip();
        if (trimmed.isEmpty() || trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")
                || !trimmed.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return null;
        }
        return trimmed;
    }

    private static @Nullable String stringField(JsonObject obj, String key) {
        JsonElement element = obj.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return null;
        }
        return element.getAsString();
    }

    private static String parseSha256Digest(@Nullable String digest) {
        if (digest == null || digest.isBlank()) {
            return "";
        }
        String trimmed = digest.strip().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("sha256:")) {
            return trimmed.substring("sha256:".length()).strip();
        }
        return "";
    }

    private static boolean matchesExpectedHash(Path file, String expectedSha256) throws IOException {
        if (expectedSha256 == null || expectedSha256.isBlank()) {
            return true;
        }
        return sha256Hex(file).equalsIgnoreCase(expectedSha256);
    }

    static String sha256Hex(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static boolean isValidVoiceWardenJar(Path file) {
        try (JarFile jar = new JarFile(file.toFile())) {
            JarEntry descriptor = jar.getJarEntry("paper-plugin.yml");
            if (descriptor == null) {
                descriptor = jar.getJarEntry("plugin.yml");
            }
            if (descriptor == null) {
                return false;
            }
            try (InputStream in = jar.getInputStream(descriptor)) {
                String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                Matcher matcher = PLUGIN_NAME_LINE.matcher(content);
                return matcher.find() && EXPECTED_PLUGIN_NAME.equals(matcher.group(1).strip());
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void removeOlderStagedJars(Path updateDir, Path keep) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(updateDir, "*.jar")) {
            for (Path candidate : stream) {
                if (!candidate.equals(keep) && Files.isRegularFile(candidate) && isValidVoiceWardenJar(candidate)) {
                    Files.deleteIfExists(candidate);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    private static String strip(String version) {
        String trimmed = version.trim();
        return trimmed.startsWith("v") || trimmed.startsWith("V") ? trimmed.substring(1) : trimmed;
    }

    private static boolean isPreRelease(String version) {
        return strip(version).contains("-");
    }

    private static List<Integer> numbers(String version) {
        String core = strip(version).split("[-+]", 2)[0];
        List<Integer> parts = new ArrayList<>();
        for (String part : core.split("\\.")) {
            try {
                parts.add(Integer.parseInt(part));
            } catch (NumberFormatException e) {
                parts.add(0);
            }
        }
        return parts;
    }

    private static String describe(Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof HttpTimeoutException) {
            return "the release server did not answer in time";
        }
        String message = cause.getMessage();
        String text = message == null || message.isBlank()
                ? cause.getClass().getSimpleName()
                : cause.getClass().getSimpleName() + ": " + message.replaceAll("\\s+", " ");
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }
}
