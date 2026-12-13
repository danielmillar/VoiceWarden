package dev.voicewarden.core.storage;

import dev.voicewarden.api.VoiceMuteRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StorageProvider extends AutoCloseable {

    default void saveMute(VoiceMuteRecord mute) {
        saveMute(mute, null);
    }

    void saveMute(VoiceMuteRecord mute, String category);

    boolean saveAutomaticMuteIfStronger(VoiceMuteRecord mute, String category, Instant now);

    int deactivateActiveMutes(UUID playerId);

    int deactivateExpiredMutes(UUID playerId, Instant now);

    Optional<VoiceMuteRecord> findActiveMute(UUID playerId, Instant now);

    List<VoiceMuteRecord> findAllActiveMutes(Instant now);

    List<VoiceMuteRecord> findMuteHistory(UUID playerId, int limit);

    default int countMutesInWindow(UUID playerId, Instant since, boolean networkWide) {
        return countMutesInWindow(playerId, since, networkWide, null);
    }

    int countMutesInWindow(UUID playerId, Instant since, boolean networkWide, String category);

    int countAutomaticMutesInWindow(UUID playerId, Instant since, boolean networkWide, String category);

    StrikeRecord recordStrike(StrikeRecord strike);

    int countActiveStrikes(UUID playerId, Instant since, boolean networkWide);

    int pardonStrikes(UUID playerId);

    default PardonResult pardonPlayer(UUID playerId) {
        return new PardonResult(pardonStrikes(playerId), deactivateActiveMutes(playerId));
    }

    VoiceReportRecord saveReport(VoiceReportRecord report);

    List<VoiceReportRecord> findReports(boolean unreviewedOnly, int limit);

    Optional<VoiceReportRecord> findReportById(long id);

    boolean markReportReviewed(long id, String reviewer, Instant reviewedAt);

    int countOpenReportsByReporter(UUID reporterId);

    boolean isAvailable();

    @Override
    void close();
}
