package dev.voicewarden.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.core.config.EngineConfig;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class EngineProfileTest {

    @Test
    void pluginProfilesAgreeWithEngineProfilesOnWhichHaveAVerifier() {
        assertEquals(EngineProfile.values().length, EngineConfig.Profile.values().length);
        for (EngineProfile profile : EngineProfile.values()) {
            EngineConfig.Profile plugin = EngineConfig.Profile.valueOf(profile.name());
            assertEquals(profile.verifier().isPresent(), plugin.hasDoubleCheckVerifier(),
                    profile + ": EngineConfig.Profile.hasDoubleCheckVerifier must match EngineProfile.verifier(),"
                            + " or the plugin requests verification the engine cannot run and every hit is unconfirmed");
            assertEquals(profile.defaultDoubleCheck(), plugin.defaultDoubleCheck(), profile.name());
            assertEquals(profile.streaming(), plugin.supportsStreaming(), profile.name());
        }
    }

    @Test
    void archiveNamesMatchIdsAndHashesAreWellFormed() {
        for (EngineProfile profile : EngineProfile.values()) {
            ModelArtifact primary = profile.primary();
            assertEquals(primary.id() + ".tar.bz2", primary.archiveFileName());
            assertEquals(Path.of("/m", primary.id()), primary.directoryIn(Path.of("/m")));
            primary.pinnedSha256().ifPresent(sha -> assertTrue(Sha256.isValidHex(sha)));
        }
    }

    @Test
    void parsesNamesLeniently() {
        assertEquals(EngineProfile.ENGLISH, EngineProfile.parse("english"));
        assertEquals(EngineProfile.ENGLISH_ACCURATE, EngineProfile.parse("english-accurate"));
        assertEquals(EngineProfile.MULTILANG_GLOBAL, EngineProfile.parse(" Multilang_Global "));
        assertEquals(EngineProfile.DEFAULT, EngineProfile.parse(""));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> EngineProfile.parse("klingon"));
        assertTrue(e.getMessage().contains("ENGLISH_ACCURATE"), e.getMessage());
    }

    @Test
    void artifactRejectsPathTraversalAndBadHashes() {
        assertThrows(IllegalArgumentException.class,
                () -> ModelArtifact.sherpaRelease("../evil", null, ModelKind.OFFLINE_WHISPER, ""));
        assertThrows(IllegalArgumentException.class,
                () -> ModelArtifact.sherpaReleaseFile("vad", "../x.onnx", null, ModelKind.SILERO_VAD));
        assertThrows(IllegalArgumentException.class,
                () -> ModelArtifact.sherpaRelease("model", "abc", ModelKind.OFFLINE_WHISPER, ""));
    }
}
