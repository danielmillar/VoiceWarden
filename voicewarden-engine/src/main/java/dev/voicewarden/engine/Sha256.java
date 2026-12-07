package dev.voicewarden.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

final class Sha256 {

    static final String SIDECAR_SUFFIX = ".sha256";
    private static final int HEX_LENGTH = 64;

    private Sha256() {
    }

    static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }

    static boolean isValidHex(String value) {
        return value != null && value.length() == HEX_LENGTH && value.chars().allMatch(HexFormat::isHexDigit);
    }

    static String hex(MessageDigest digest) {
        return HexFormat.of().formatHex(digest.digest());
    }

    static String of(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return hex(digest);
    }

    static Path sidecarFor(Path archive) {
        return archive.resolveSibling(archive.getFileName() + SIDECAR_SUFFIX);
    }

    static Optional<String> readSidecar(Path sidecar) throws IOException {
        if (!Files.isRegularFile(sidecar)) {
            return Optional.empty();
        }
        String content = Files.readString(sidecar).trim();
        String first = content.isEmpty() ? "" : content.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!isValidHex(first)) {
            throw new IOException("Checksum file " + sidecar + " must start with a 64 character SHA-256 hex digest");
        }
        return Optional.of(first);
    }

    static Optional<String> expected(String pinned, Path archive) throws IOException {
        return pinned != null ? Optional.of(pinned) : readSidecar(sidecarFor(archive));
    }

    static void verify(String expected, String actual, Path file) throws IOException {
        if (!expected.equalsIgnoreCase(actual)) {
            throw new ChecksumMismatchException("SHA-256 mismatch for " + file + ": expected " + expected + " but got "
                    + actual + ". The file is corrupt or was tampered with; delete it and download it again.");
        }
    }

    static final class ChecksumMismatchException extends IOException {
        private static final long serialVersionUID = 1L;

        ChecksumMismatchException(String message) {
            super(message);
        }
    }
}
