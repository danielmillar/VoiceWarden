package dev.voicewarden.api.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.voicewarden.api.ConfirmationState;
import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.api.VoiceMuteRecord;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VoiceEventsTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void everyEventHasItsOwnStaticHandlerList() {
        VoiceMuteRecord record = new VoiceMuteRecord(
                PLAYER, "Alex", "spam", "Console", Instant.EPOCH, null, true, "lobby");
        VoiceFlagEvent flag = new VoiceFlagEvent(
                true, PLAYER, "Alex", "t", List.of(), FlagSeverity.MODERATE, ConfirmationState.CONFIRMED, true);

        assertSame(VoiceFlagEvent.getHandlerList(), flag.getHandlers());
        assertSame(VoiceMuteEvent.getHandlerList(), new VoiceMuteEvent(record, false).getHandlers());
        assertSame(VoiceUnmuteEvent.getHandlerList(), new VoiceUnmuteEvent(PLAYER, "A", "M", false).getHandlers());
        assertSame(VoiceStrikeEvent.getHandlerList(), new VoiceStrikeEvent(
                PLAYER, "A", FlagSeverity.MILD, 0, 1, VoiceAction.REPORT, "t", List.of()).getHandlers());
        assertEquals(4, List.of(
                VoiceFlagEvent.getHandlerList(), VoiceMuteEvent.getHandlerList(),
                VoiceUnmuteEvent.getHandlerList(), VoiceStrikeEvent.getHandlerList())
                .stream().distinct().count());
    }
}
