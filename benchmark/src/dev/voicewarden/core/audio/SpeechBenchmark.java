package dev.voicewarden.core.audio;

import dev.voicewarden.core.wordlist.RuleMatcher;
import dev.voicewarden.core.wordlist.RulesParser;
import dev.voicewarden.core.wordlist.WordlistConfig;
import dev.voicewarden.core.wordlist.WordlistParser;
import dev.voicewarden.engine.AudioTagger;
import dev.voicewarden.engine.DoubleCheckEvaluator;
import dev.voicewarden.engine.EngineProfile;
import dev.voicewarden.engine.ModelDownloader;
import dev.voicewarden.engine.SherpaOnnxSpeechEngine;
import dev.voicewarden.engine.SileroVadGate;
import dev.voicewarden.engine.SileroVadSettings;
import dev.voicewarden.engine.VerifiedDownloader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class SpeechBenchmark {
    private static final Path OUTPUT = Path.of("build/benchmark");
    private static final UUID PLAYER = new UUID(0, 1);
    private static final int FRAME = AudioFormat.OPUS_FRAME_20MS_48K;
    private static final WordlistConfig WORDS = WordlistConfig.defaults();
    private static final RuleMatcher RULES = RuleMatcher.compile(
            WordlistParser.parseDefault(WORDS), WORDS, RulesParser.parseDefault());

    private record Sample(String id, String condition, String reference, boolean expected, int durationMs, List<FinalUtterance> clips) {}

    private SpeechBenchmark() {}

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUTPUT);
        var models = new ModelDownloader(OUTPUT.resolve("models"), true, VerifiedDownloader.createDefault());
        var samples = samples();
        List<String> summary = new ArrayList<>();
        summary.add("profile\tcondition\tcases\twords\terrors\twer_pct\tdropped\tnonspeech_text\tfalse_hits\tmisses\tp50_ms\tp95_ms");
        for (String name : args[0].split(",")) {
            EngineProfile profile = EngineProfile.parse(name);
            var primary = models.ensure(profile.primary());
            var verifier = profile.verifier().isPresent() ? models.ensure(profile.verifier().get()) : null;
            var gate = SileroVadGate.open(models.ensure(SileroVadGate.ARTIFACT), SileroVadSettings.DEFAULTS);
            try (var engine = SherpaOnnxSpeechEngine.create(profile, primary, verifier, 2,
                    new DoubleCheckEvaluator(), gate, AudioTagger.NONE)) {
                Map<String, SpeechScore> scores = new LinkedHashMap<>();
                scores.put("all", new SpeechScore());
                List<String> rows = new ArrayList<>();
                rows.add("id\tcondition\tinput_ms\tretained_ms\tsegments\treference\ttranscript\texpected\treference_hits\tprimary_hits\tverifier\tprocessing_ms");
                for (Sample sample : samples) {
                    rows.add(run(engine, sample, scores));
                }
                scores.forEach((condition, score) -> summary.add(profile + "\t" + condition + "\t" + score.summary()));
                Path file = OUTPUT.resolve(profile.name() + ".tsv");
                Files.write(file, rows);
                System.out.println("Wrote " + file);
            }
        }
        Files.write(OUTPUT.resolve("summary.tsv"), summary);
        summary.forEach(System.out::println);
    }

    private static String run(SherpaOnnxSpeechEngine engine, Sample sample, Map<String, SpeechScore> scores) {
        var transcript = new StringJoiner(" ");
        var verifier = new StringJoiner(" ");
        var hits = new TreeSet<String>();
        long retained = 0;
        long start = System.nanoTime();
        for (var clip : sample.clips()) {
            retained += clip.durationMs();
            String text = engine.transcribeFinal(PLAYER, clip.utteranceId(), clip.pcm16k(), false).text();
            transcript.add(text);
            var matches = RULES.match(text);
            hits.addAll(matches.matchedWords());
            if (matches.hasMatches() && engine.hasDoubleCheckVerifier()) {
                verifier.add(engine.verifyUtterance(PLAYER, clip.utteranceId(), text, clip.pcm16k()).verifierText());
            }
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        for (String key : List.of("all", sample.condition())) {
            scores.computeIfAbsent(key, ignored -> new SpeechScore()).add(sample.reference(), clean(transcript),
                    sample.expected(), !hits.isEmpty(), sample.clips().size(), ms);
        }
        return String.join("\t", sample.id(), sample.condition(), Integer.toString(sample.durationMs()),
                Long.toString(retained), Integer.toString(sample.clips().size()), sample.reference(),
                clean(transcript), sample.expected() ? "flag" : "clear", String.join("|", new TreeSet<>(RULES.match(sample.reference()).matchedWords())),
                String.join("|", hits), clean(verifier), Long.toString(ms));
    }

    private static String clean(StringJoiner text) {
        return text.toString().replaceAll("\\s+", " ").strip();
    }

    private static List<Sample> samples() throws Exception {
        List<Sample> samples = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("benchmark/references.tsv")).stream().skip(1).toList()) {
            String[] fields = line.split("\t");
            String id = fields[0];
            boolean expected = switch (fields[4]) {
                case "flag" -> true;
                case "clear" -> false;
                default -> throw new IllegalArgumentException(line);
            };
            short[] original = read(id);
            samples.add(replay(id, fields[1], fields[2], expected, original));
            for (String condition : fields[3].split(",")) {
                if (!condition.equals("-")) {
                    samples.add(replay(id, condition, fields[2], expected, change(original, condition)));
                }
            }
        }
        samples.add(replay("silence", "non-speech", "", false, new short[48000]));
        samples.add(replay("chime", "non-speech", "", false, chime()));
        samples.add(replay("hiss", "non-speech", "", false, change(new short[96000], "hiss")));
        return samples;
    }

    private static Sample replay(String id, String condition, String reference, boolean expected, short[] pcm) {
        var sink = new TestSignals.RecordingSink();
        try (var session = new PlayerAudioSession(PLAYER, AudioConfig.defaults(), new ConcentusOpusAudioDecoder(), sink)) {
            for (byte[] packet : TestSignals.encodeOpus(pcm)) {
                session.processOpus(packet, 0, packet.length);
            }
        }
        return new Sample(id, condition, reference, expected, pcm.length / 48, sink.finals);
    }

    private static short[] read(String id) throws Exception {
        Path file = Files.createTempFile(OUTPUT, "speech-", ".pcm");
        try {
            var process = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-i",
                    Path.of("benchmark/audio").resolve(id).toString(), "-ar", "48000", "-ac", "1",
                    "-f", "s16le", file.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Timed out decoding " + id);
            }
            if (process.exitValue() != 0 || Files.size(file) == 0) {
                throw new IOException("Cannot decode " + id);
            }
            var data = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
            short[] samples = new short[Math.ceilDiv(data.remaining(), FRAME) * FRAME];
            data.get(samples, 0, data.remaining());
            return samples;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static short[] change(short[] pcm, String condition) {
        short[] result = new short[pcm.length];
        var random = new Random(42);
        double rms = TestSignals.rms(pcm, 0, pcm.length);
        for (int i = 0; i < pcm.length; i++) {
            double value = switch (condition) {
                case "quiet" -> pcm[i] / 12.0;
                case "noise" -> pcm[i] + random.nextGaussian() * rms / Math.sqrt(10);
                case "hiss" -> random.nextGaussian() * 360;
                case "echo" -> pcm[i] + (i >= 6720 ? 0.4 * pcm[i - 6720] : 0);
                case "dropout" -> i >= pcm.length / 2 && i < pcm.length / 2 + 5760 ? 0 : pcm[i];
                default -> throw new IllegalArgumentException(condition);
            };
            result[i] = (short) Math.clamp(Math.round(value), Short.MIN_VALUE, Short.MAX_VALUE);
        }
        return result;
    }

    private static short[] chime() {
        int note = 180 * 48;
        int[] hz = {440, 660, 880, 550};
        short[] result = new short[note * hz.length];
        for (int i = 0; i < result.length; i++) {
            int t = i % note;
            double window = 0.5 - 0.5 * Math.cos(2 * Math.PI * t / (note - 1));
            result[i] = (short) Math.round(6000 * window * Math.sin(2 * Math.PI * hz[i / note] * t / 48000));
        }
        return result;
    }
}
