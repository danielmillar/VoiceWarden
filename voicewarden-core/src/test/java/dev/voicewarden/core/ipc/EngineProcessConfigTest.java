package dev.voicewarden.core.ipc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EngineProcessConfigTest {

    private static final IpcEndpoint ENDPOINT = new IpcEndpoint.Tcp(41_234);
    private static final EngineLaunchTarget MAIN = new EngineLaunchTarget.MainClass("cp", "Main");

    @Test
    void buildsNicedJarCommandWithEngineArgs() {
        EngineProcessConfig config = new EngineProcessConfig(
                Path.of("/jdk/bin/java"), new EngineLaunchTarget.Jar(Path.of("/opt/vw/engine.jar")),
                List.of("-Xmx1g"), ENDPOINT, "MULTILANG", Path.of("/srv/models"), 3, List.of(),
                null, true, 12, null, EngineProcessConfig.Supervision.DEFAULTS);

        assertEquals(List.of(
                        "/usr/bin/nice", "-n", "12",
                        "/jdk/bin/java", "-Xmx1g", "-jar", "/opt/vw/engine.jar",
                        "--ipc-port", "41234",
                        "--profile", "MULTILANG",
                        "--models-dir", "/srv/models",
                        "--threads", "3"),
                config.command(Optional.of(Path.of("/usr/bin/nice"))));
        assertEquals("/jdk/bin/java", config.command(Optional.empty()).get(0));
    }

    @Test
    void commandNeverCarriesTheToken() {
        IpcAuthToken token = IpcAuthToken.generate();
        EngineProcessConfig config = EngineProcessConfig.defaults(MAIN, ENDPOINT);
        EngineProcessSupervisor supervisor = new EngineProcessSupervisor(
                config, token, EngineResultListener.NONE, EngineSupervisorListener.NONE, EngineLogSink.slf4j());
        for (String arg : supervisor.command()) {
            assertFalse(arg.contains(token.toHex()), arg);
        }
        assertEquals("VOICEWARDEN_IPC_TOKEN", IpcAuthToken.ENV_VAR);
    }

    @Test
    void skipsNiceWhenPriorityLoweringIsOff() {
        EngineProcessConfig d = EngineProcessConfig.defaults(MAIN, ENDPOINT);
        EngineProcessConfig config = new EngineProcessConfig(d.javaExecutable(), d.launchTarget(), d.jvmArgs(),
                d.endpoint(), d.profile(), d.modelsDir(), d.threads(), d.extraEngineArgs(), d.workingDirectory(),
                false, d.niceLevel(), d.niceExecutable(), d.supervision());
        assertTrue(config.resolveNice().isEmpty());
    }

    @Test
    void ignoresMissingConfiguredNiceBinary() {
        EngineProcessConfig d = EngineProcessConfig.defaults(MAIN, ENDPOINT);
        EngineProcessConfig config = new EngineProcessConfig(d.javaExecutable(), d.launchTarget(), d.jvmArgs(),
                d.endpoint(), d.profile(), d.modelsDir(), d.threads(), d.extraEngineArgs(), d.workingDirectory(),
                true, d.niceLevel(), Path.of("/definitely/not/nice"), d.supervision());
        assertTrue(config.resolveNice().isEmpty());
    }

    @Test
    void validatesSettings() {
        EngineProcessConfig d = EngineProcessConfig.defaults(MAIN, ENDPOINT);
        assertThrows(IllegalArgumentException.class, () -> new EngineProcessConfig(d.javaExecutable(), MAIN, d.jvmArgs(),
                ENDPOINT, d.profile(), d.modelsDir(), 0, List.of(), null, true, 10, null, d.supervision()));
        assertThrows(IllegalArgumentException.class, () -> new EngineProcessConfig(d.javaExecutable(), MAIN, d.jvmArgs(),
                ENDPOINT, d.profile(), d.modelsDir(), 1, List.of(), null, true, 20, null, d.supervision()));
        assertThrows(IllegalArgumentException.class, () -> new EngineProcessConfig.Supervision(
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ZERO, 3,
                Duration.ofSeconds(1), Duration.ofSeconds(2), 1, Duration.ofMinutes(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> EngineProcessConfig.defaults(MAIN, new IpcEndpoint.Tcp(0)));
    }
}
