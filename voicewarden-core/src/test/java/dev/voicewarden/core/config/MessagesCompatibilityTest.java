package dev.voicewarden.core.config;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MessagesCompatibilityTest {

    private static final List<String> RELEASED_KEYS = List.of(
            "prefixes.prefix",
            "prefixes.hold-up",
            "prefixes.oops",
            "warn_message",
            "appeal_message",
            "mic_spam.warning",
            "soundboard_spam.warning",
            "music_spam.warning",
            "sound_effect_spam.warning",
            "privacy-join-msg",
            "privacy-msg",
            "consent.gui.title",
            "consent.gui.accept_name",
            "consent.gui.accept_lore",
            "consent.gui.rules_name",
            "consent.gui.rules_lore",
            "consent.gui.deny_name",
            "consent.gui.deny_lore",
            "consent.bedrock.title",
            "consent.bedrock.content",
            "consent.bedrock.accept_button",
            "consent.bedrock.rules_button",
            "consent.bedrock.deny_button",
            "consent.accepted",
            "consent.denied",
            "consent.voice_disabled",
            "consent.kick_message",
            "consent.status",
            "consent.rules_updated",
            "mute.muted",
            "mute.muted_permanent",
            "mute.unmuted",
            "mute.pardoned",
            "mute.attempt_while_muted",
            "mute.indicator",
            "mute.indicator_permanent",
            "mute.expired",
            "mute.staff_muted",
            "mute.staff_unmuted",
            "mute.staff_pardoned",
            "mute.already_muted",
            "mute.not_muted",
            "alerts.flagged",
            "alerts.flagged_report",
            "alerts.flagged_unconfirmed",
            "alerts.muted",
            "alerts.mic_spam",
            "alerts.soundboard_spam",
            "alerts.music_spam",
            "alerts.sound_effect_spam",
            "report.submitted",
            "report.cooldown",
            "report.too_many",
            "report.no_transcript",
            "report.self_report",
            "report.disabled",
            "report.save_failed",
            "report.staff_alert",
            "report.gui_title",
            "report.gui_preset_name",
            "report.book.title",
            "report.book.author",
            "report.book.header",
            "report.book.line",
            "report.book.flagged_line",
            "report.book.nearby_line",
            "report.book.empty",
            "report.inbox.header",
            "report.inbox.entry",
            "report.inbox.empty",
            "report.inbox.reviewed",
            "commands.no_permission",
            "commands.player_only",
            "commands.player_not_found",
            "commands.invalid_duration",
            "commands.invalid_number",
            "commands.unknown_subcommand",
            "commands.usage",
            "commands.reloaded",
            "commands.reload_failed",
            "commands.help");

    @Test
    void releasedMessageKeysAreNeverRenamedOrRemoved() {
        Set<String> currentPaths = Arrays.stream(MessageKey.values())
                .map(MessageKey::path)
                .collect(Collectors.toSet());
        List<String> missing = RELEASED_KEYS.stream()
                .filter(path -> !currentPaths.contains(path))
                .toList();
        assertTrue(
                missing.isEmpty(),
                "Released message keys were renamed or removed: " + missing
                        + ". Operators' existing messages.yml files depend on these paths. "
                        + "Keep the existing key (or add a migration) instead of renaming or deleting it.");
    }
}
