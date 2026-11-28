package dev.voicewarden.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfSystemProperty(named = SherpaAudioTaggerTest.MODEL_PROPERTY, matches = ".+")
class SherpaAudioTaggerTest {

    static final String MODEL_PROPERTY = "voicewarden.test.cedTiny";
    static final String SPEECH_PROPERTY = "voicewarden.test.speechWav";

    private static final int RATE = SpeechRecognizerEngine.SAMPLE_RATE;

    @TempDir
    static Path tmp;

    private static Path modelDir;
    private static float[] speech;
    private static SherpaAudioTagger tagger;

    @BeforeAll
    static void loadModel() throws IOException {
        new NativeLibraryLoader(tmp.resolve("native"), false, VerifiedDownloader.createDefault(),
                NativePlatform.current()).ensureLoaded();
        Path archive = Path.of(System.getProperty(MODEL_PROPERTY));
        ModelArtifact artifact = AudioTaggingSettings.Model.TINY.artifact();
        assertEquals(artifact.expectedSha256(), Sha256.of(archive),
                "the pinned CED-tiny archive hash must match the release file");
        Path modelsRoot = Files.createDirectories(tmp.resolve("models"));
        Files.copy(archive, modelsRoot.resolve(artifact.archiveFileName()));
        ModelDownloader downloader = new ModelDownloader(modelsRoot, false, VerifiedDownloader.createDefault());
        modelDir = downloader.ensure(artifact);
        speech = readMono16k(Path.of(System.getProperty(SPEECH_PROPERTY)));
        tagger = SherpaAudioTagger.open(modelDir, AudioTaggingSettings.Model.TINY);
    }

    @AfterAll
    static void closeTagger() {
        if (tagger != null) {
            tagger.close();
        }
    }

    @Test
    void everyDefaultSoundEffectTagExistsInTheAudioSetLabelsCsv() throws IOException {
        java.util.Set<String> csvLabels = Files.readAllLines(modelDir.resolve("class_labels_indices.csv")).stream()
                .skip(1)
                .map(line -> {
                    int firstQuote = line.indexOf('"');
                    int lastQuote = line.lastIndexOf('"');
                    return firstQuote >= 0 && lastQuote > firstQuote
                            ? line.substring(firstQuote + 1, lastQuote).trim().toLowerCase(java.util.Locale.ROOT)
                            : line.substring(line.lastIndexOf(',') + 1).trim().toLowerCase(java.util.Locale.ROOT);
                })
                .collect(java.util.stream.Collectors.toSet());
        for (String tag : dev.voicewarden.core.audio.MusicSpamConfig.SoundEffects.DEFAULT_TAGS) {
            assertTrue(csvLabels.contains(tag.trim().toLowerCase(java.util.Locale.ROOT)),
                    "Default sound effect tag not found in AudioSet class_labels_indices.csv: " + tag);
        }
    }

    @Test
    void speechScoresHighForSpeechAndLowForMusic() {
        float[] clip = Arrays.copyOfRange(speech, (int) (12.6 * RATE), (int) (17.6 * RATE));
        AudioTagger.Output out = tagger.tag(clip);
        assertFalse(out.topTags().isEmpty());
        assertTrue(out.speechScore() >= 0.5f, "expected speechScore >= 0.5, got " + out);
        assertTrue(out.musicScore() < out.speechScore(), "speech must outscore music: " + out);
    }

    @Test
    void rhythmicChordProgressionScoresAsMusic() {
        float[] song = synthMusic(5);
        AudioTagger.Output out = tagger.tag(song);
        assertFalse(out.topTags().isEmpty());
        assertTrue(out.musicScore() >= 0.45f, "expected musicScore >= 0.45, got " + out);
        assertTrue(out.musicScore() > out.speechScore(), "music must outscore speech: " + out);
    }

    @Test
    void fallbackReturnsNoneWhenDisabledOrUnavailable(@TempDir Path empty) {
        ModelDownloader offline = new ModelDownloader(empty, false, VerifiedDownloader.createDefault());
        assertSame(AudioTagger.NONE, VoiceWardenEngineMain.audioTagger(AudioTaggingSettings.DISABLED, offline, dir -> {
            throw new AssertionError("disabled tagger must not open a model");
        }));
        assertSame(AudioTagger.NONE, VoiceWardenEngineMain.audioTagger(AudioTaggingSettings.DEFAULTS, offline, dir -> {
            throw new AssertionError("missing model must not open a tagger");
        }));
    }

    @Test
    void closedTaggerRefusesWorkAndClosesTwiceSafely() {
        SherpaAudioTagger temporary = SherpaAudioTagger.open(modelDir, AudioTaggingSettings.Model.TINY);
        assertTrue(temporary.describe().contains("CED-TINY"));
        temporary.close();
        temporary.close();
        assertThrows(IllegalStateException.class, () -> temporary.tag(new float[RATE]));
    }

    private static float[] synthMusic(int seconds) {
        float[] out = new float[seconds * RATE];
        double[][] chords = {
            {261.63, 329.63, 392.00, 523.25},
            {220.00, 261.63, 329.63, 440.00},
            {174.61, 220.00, 261.63, 349.23},
            {196.00, 246.94, 293.66, 392.00}
        };
        double beatSec = 0.5;
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            int chordIdx = ((int) (t / 1.25)) % chords.length;
            double[] chord = chords[chordIdx];
            double beatPos = (t % beatSec) / beatSec;
            double pluck = Math.exp(-3.5 * beatPos);
            double pad = 0.0;
            for (double freq : chord) {
                pad += Math.sin(2.0 * Math.PI * freq * t) + 0.35 * Math.sin(4.0 * Math.PI * freq * t);
            }
            double bassFreq = chord[0] * 0.5;
            double bass = Math.sin(2.0 * Math.PI * bassFreq * t) * pluck;
            double kick = Math.sin(2.0 * Math.PI * (55.0 + 90.0 * Math.exp(-25.0 * beatPos)) * beatPos)
                    * Math.exp(-14.0 * beatPos);
            out[i] = (float) (0.14 * pad * (0.4 + 0.6 * pluck) + 0.25 * bass + 0.35 * kick);
        }
        return out;
    }

    private static float[] readMono16k(Path wav) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(wav)).order(ByteOrder.LITTLE_ENDIAN);
        bytes.position(12);
        while (bytes.remaining() >= 8) {
            int id = bytes.getInt();
            int size = bytes.getInt();
            if (id == 0x61746164) {
                float[] out = new float[size / 2];
                for (int i = 0; i < out.length; i++) {
                    out[i] = bytes.getShort() / 32768f;
                }
                return out;
            }
            bytes.position(bytes.position() + size + (size & 1));
        }
        throw new IOException("No data chunk in " + wav);
    }
}
