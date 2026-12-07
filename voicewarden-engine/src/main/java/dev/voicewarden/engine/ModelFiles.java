package dev.voicewarden.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public sealed interface ModelFiles {

    record Transducer(Path encoder, Path decoder, Path joiner, Path tokens) implements ModelFiles {
    }

    record MoonshineV1(Path preprocessor, Path encoder, Path uncachedDecoder, Path cachedDecoder, Path tokens)
            implements ModelFiles {
    }

    record MoonshineV2(Path encoder, Path mergedDecoder, Path tokens) implements ModelFiles {
    }

    record Whisper(Path encoder, Path decoder, Path tokens) implements ModelFiles {
    }

    record SileroVad(Path model) implements ModelFiles {
    }

    record AudioTagging(Path model, Path labels) implements ModelFiles {
    }

    static boolean isComplete(ModelKind kind, Path dir) {
        try {
            discover(kind, dir);
            return true;
        } catch (ModelLayoutException e) {
            return false;
        }
    }

    static ModelFiles discover(ModelKind kind, Path dir) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(dir, "dir");
        if (!Files.isDirectory(dir)) {
            throw new ModelLayoutException("Model directory " + dir + " does not exist");
        }
        List<Path> files;
        try (Stream<Path> entries = Files.list(dir)) {
            files = entries.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list model directory " + dir, e);
        }
        Discovery d = new Discovery(dir, kind, files);
        return switch (kind) {
            case ONLINE_TRANSDUCER, OFFLINE_TRANSDUCER -> new Transducer(
                    d.model("encoder", n -> n.contains("encoder")),
                    d.model("decoder", n -> n.contains("decoder")),
                    d.model("joiner", n -> n.contains("joiner")),
                    d.require("tokens.txt", n -> n.endsWith("tokens.txt")));
            case OFFLINE_WHISPER -> new Whisper(
                    d.model("encoder", n -> n.contains("encoder")),
                    d.model("decoder", n -> n.contains("decoder")),
                    d.require("tokens.txt", n -> n.endsWith("tokens.txt")));
            case OFFLINE_MOONSHINE -> d.optionalModel(n -> n.contains("decoder") && n.contains("merged"))
                    .<ModelFiles>map(merged -> new MoonshineV2(
                            d.model("encoder", n -> n.contains("encoder")), merged,
                            d.require("tokens.txt", n -> n.endsWith("tokens.txt"))))
                    .orElseGet(() -> new MoonshineV1(
                            d.model("preprocessor", n -> n.startsWith("preprocess")),
                            d.model("encoder", n -> n.startsWith("encode")),
                            d.model("uncached decoder", n -> n.startsWith("uncached_decode")),
                            d.model("cached decoder", n -> n.startsWith("cached_decode")),
                            d.require("tokens.txt", n -> n.endsWith("tokens.txt"))));
            case SILERO_VAD -> new SileroVad(d.model("Silero VAD", n -> n.contains("vad")));
            case AUDIO_TAGGING -> new AudioTagging(
                    d.model("audio tagging", n -> n.contains("model")),
                    d.require("class_labels_indices.csv", n -> n.endsWith(".csv") && n.contains("label")));
        };
    }

    record Discovery(Path dir, ModelKind kind, List<Path> files) {
        private static final Comparator<Path> PREFERENCE = Comparator
                .comparing((Path p) -> !lower(p).contains("int8"))
                .thenComparingInt(p -> lower(p).length())
                .thenComparing(Discovery::lower);

        private static String lower(Path path) {
            return path.getFileName().toString().toLowerCase(Locale.ROOT);
        }

        Optional<Path> optionalModel(Predicate<String> matcher) {
            return files.stream()
                    .filter(p -> {
                        String name = lower(p);
                        return (name.endsWith(".onnx") || name.endsWith(".ort")) && matcher.test(name);
                    })
                    .min(PREFERENCE);
        }

        Path model(String role, Predicate<String> matcher) {
            return optionalModel(matcher).orElseThrow(() -> missing(role + " model (.onnx or .ort)"));
        }

        Path require(String what, Predicate<String> matcher) {
            return files.stream().filter(p -> matcher.test(lower(p))).min(PREFERENCE)
                    .orElseThrow(() -> missing(what));
        }

        private ModelLayoutException missing(String what) {
            String present = files.isEmpty() ? "(empty)"
                    : files.stream().map(p -> p.getFileName().toString()).collect(Collectors.joining(", "));
            return new ModelLayoutException("Model directory " + dir + " has no " + what + " for a " + kind
                    + " model. Files present: " + present);
        }
    }
}
