package dev.voicewarden.core.storage;

import dev.voicewarden.api.VoiceMuteRecord;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public final class InMemoryFallbackStore implements StorageProvider {

    private record StoredMute(VoiceMuteRecord record, String category) {
    }

    private final String serverId;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<StoredMute> mutes = new ArrayList<>();
    private final List<StrikeRecord> strikes = new ArrayList<>();
    private final List<VoiceReportRecord> reports = new ArrayList<>();
    private final AtomicLong strikeIds = new AtomicLong();
    private final AtomicLong reportIds = new AtomicLong();

    public InMemoryFallbackStore(String serverId) {
        this.serverId = Objects.requireNonNull(serverId, "serverId");
    }

    private <T> T locked(Supplier<T> work) {
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    private void locked(Runnable work) {
        lock.lock();
        try {
            work.run();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void saveMute(VoiceMuteRecord mute, String category) {
        Objects.requireNonNull(mute, "mute");
        locked(() -> mutes.add(new StoredMute(mute, category == null || category.isBlank() ? null : category)));
    }

    @Override
    public boolean saveAutomaticMuteIfStronger(VoiceMuteRecord mute, String category, Instant now) {
        Objects.requireNonNull(mute, "mute");
        Objects.requireNonNull(now, "now");
        return locked(() -> {
            VoiceMuteRecord existing = findStrongestActiveLocked(mute.playerId(), now);
            if (existing != null && supersedesAutomatic(existing, mute.expiresAt(), now)) {
                return false;
            }
            for (int i = 0; i < mutes.size(); i++) {
                StoredMute entry = mutes.get(i);
                if (entry.record().playerId().equals(mute.playerId()) && entry.record().active()) {
                    mutes.set(i, new StoredMute(entry.record().withActive(false), entry.category()));
                }
            }
            mutes.add(new StoredMute(mute, category == null || category.isBlank() ? null : category));
            return true;
        });
    }

    @Override
    public int deactivateActiveMutes(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return locked(() -> {
            int changed = 0;
            for (int i = 0; i < mutes.size(); i++) {
                StoredMute entry = mutes.get(i);
                if (entry.record().playerId().equals(playerId) && entry.record().active()) {
                    mutes.set(i, new StoredMute(entry.record().withActive(false), entry.category()));
                    changed++;
                }
            }
            return changed;
        });
    }

    @Override
    public int deactivateExpiredMutes(UUID playerId, Instant now) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(now, "now");
        return locked(() -> {
            int changed = 0;
            for (int i = 0; i < mutes.size(); i++) {
                StoredMute entry = mutes.get(i);
                VoiceMuteRecord record = entry.record();
                if (record.playerId().equals(playerId) && record.active() && record.isExpired(now)) {
                    mutes.set(i, new StoredMute(record.withActive(false), entry.category()));
                    changed++;
                }
            }
            return changed;
        });
    }

    @Override
    public Optional<VoiceMuteRecord> findActiveMute(UUID playerId, Instant now) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(now, "now");
        return locked(() -> Optional.ofNullable(findStrongestActiveLocked(playerId, now)));
    }

    private VoiceMuteRecord findStrongestActiveLocked(UUID playerId, Instant now) {
        VoiceMuteRecord best = null;
        for (int i = mutes.size() - 1; i >= 0; i--) {
            VoiceMuteRecord mute = mutes.get(i).record();
            if (!mute.playerId().equals(playerId) || !mute.isEffectivelyActive(now)) {
                continue;
            }
            if (best == null || isStrictlyStronger(mute, best)) {
                best = mute;
            }
        }
        return best;
    }

    private static boolean isStrictlyStronger(VoiceMuteRecord candidate, VoiceMuteRecord current) {
        if (candidate.isPermanent()) {
            return !current.isPermanent();
        }
        if (current.isPermanent()) {
            return false;
        }
        return candidate.expiresAt().isAfter(current.expiresAt());
    }

    private static boolean supersedesAutomatic(VoiceMuteRecord existing, Instant candidateExpiresAt, Instant now) {
        if (!existing.isEffectivelyActive(now)) {
            return false;
        }
        if (existing.isPermanent()) {
            return true;
        }
        if (candidateExpiresAt == null) {
            return false;
        }
        return !existing.expiresAt().isBefore(candidateExpiresAt);
    }

    @Override
    public List<VoiceMuteRecord> findAllActiveMutes(Instant now) {
        Objects.requireNonNull(now, "now");
        return locked(() -> {
            List<VoiceMuteRecord> active = new ArrayList<>();
            for (int i = mutes.size() - 1; i >= 0; i--) {
                VoiceMuteRecord mute = mutes.get(i).record();
                if (mute.isEffectivelyActive(now)) {
                    active.add(mute);
                }
            }
            return active;
        });
    }

    @Override
    public List<VoiceMuteRecord> findMuteHistory(UUID playerId, int limit) {
        Objects.requireNonNull(playerId, "playerId");
        return locked(() -> {
            List<VoiceMuteRecord> history = new ArrayList<>();
            for (int i = mutes.size() - 1; i >= 0 && history.size() < limit; i--) {
                VoiceMuteRecord mute = mutes.get(i).record();
                if (mute.playerId().equals(playerId)) {
                    history.add(mute);
                }
            }
            history.sort(Comparator.comparing(VoiceMuteRecord::createdAt).reversed());
            return history;
        });
    }

    @Override
    public int countMutesInWindow(UUID playerId, Instant since, boolean networkWide, String category) {
        return countMutes(playerId, since, networkWide, category, false);
    }

    @Override
    public int countAutomaticMutesInWindow(UUID playerId, Instant since, boolean networkWide, String category) {
        return countMutes(playerId, since, networkWide, category, true);
    }

    private int countMutes(UUID playerId, Instant since, boolean networkWide, String category, boolean automaticOnly) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(since, "since");
        boolean filterCategory = category != null && !category.isBlank();
        return locked(() -> (int) mutes.stream()
                .filter(entry -> entry.record().playerId().equals(playerId))
                .filter(entry -> !entry.record().createdAt().isBefore(since))
                .filter(entry -> networkWide || entry.record().serverId().equals(serverId))
                .filter(entry -> filterCategory ? category.equals(entry.category()) : (!automaticOnly || entry.category() != null))
                .count());
    }

    @Override
    public StrikeRecord recordStrike(StrikeRecord strike) {
        Objects.requireNonNull(strike, "strike");
        StrikeRecord saved = strike.withId(strikeIds.incrementAndGet());
        locked(() -> strikes.add(saved));
        return saved;
    }

    @Override
    public int countActiveStrikes(UUID playerId, Instant since, boolean networkWide) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(since, "since");
        return locked(() -> (int) strikes.stream()
                .filter(strike -> strike.playerId().equals(playerId))
                .filter(strike -> !strike.pardoned())
                .filter(strike -> !strike.createdAt().isBefore(since))
                .filter(strike -> networkWide || strike.serverId().equals(serverId))
                .count());
    }

    @Override
    public int pardonStrikes(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return locked(() -> {
            int changed = 0;
            for (int i = 0; i < strikes.size(); i++) {
                StrikeRecord strike = strikes.get(i);
                if (strike.playerId().equals(playerId) && !strike.pardoned()) {
                    strikes.set(i, strike.withPardoned(true));
                    changed++;
                }
            }
            return changed;
        });
    }

    @Override
    public VoiceReportRecord saveReport(VoiceReportRecord report) {
        Objects.requireNonNull(report, "report");
        VoiceReportRecord saved = report.withId(-reportIds.incrementAndGet());
        locked(() -> reports.add(saved));
        return saved;
    }

    @Override
    public List<VoiceReportRecord> findReports(boolean unreviewedOnly, int limit) {
        return locked(() -> {
            List<VoiceReportRecord> found = new ArrayList<>();
            for (int i = reports.size() - 1; i >= 0 && found.size() < limit; i--) {
                VoiceReportRecord report = reports.get(i);
                if (!unreviewedOnly || !report.reviewed()) {
                    found.add(report);
                }
            }
            return found;
        });
    }

    @Override
    public Optional<VoiceReportRecord> findReportById(long id) {
        return locked(() -> reports.stream().filter(report -> report.id() == id).findFirst());
    }

    @Override
    public boolean markReportReviewed(long id, String reviewer, Instant reviewedAt) {
        Objects.requireNonNull(reviewer, "reviewer");
        Objects.requireNonNull(reviewedAt, "reviewedAt");
        return locked(() -> {
            for (int i = 0; i < reports.size(); i++) {
                VoiceReportRecord report = reports.get(i);
                if (report.id() == id && !report.reviewed()) {
                    reports.set(i, report.markedReviewed(reviewer, reviewedAt));
                    return true;
                }
            }
            return false;
        });
    }

    @Override
    public int countOpenReportsByReporter(UUID reporterId) {
        Objects.requireNonNull(reporterId, "reporterId");
        return locked(() -> (int) reports.stream()
                .filter(report -> report.reporterId().equals(reporterId) && !report.reviewed())
                .count());
    }

    public int pruneBefore(Instant cutoff) {
        return pruneBefore(cutoff, cutoff);
    }

    public int pruneBefore(Instant cutoff, Instant now) {
        Objects.requireNonNull(cutoff, "cutoff");
        Objects.requireNonNull(now, "now");
        return locked(() -> {
            int before = mutes.size() + strikes.size() + reports.size();
            mutes.removeIf(mute -> mute.record().createdAt().isBefore(cutoff) && !mute.record().isEffectivelyActive(now));
            strikes.removeIf(strike -> strike.createdAt().isBefore(cutoff));
            reports.removeIf(report -> report.createdAt().isBefore(cutoff));
            return before - mutes.size() - strikes.size() - reports.size();
        });
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public void close() {
        locked(() -> {
            mutes.clear();
            strikes.clear();
            reports.clear();
        });
    }
}
