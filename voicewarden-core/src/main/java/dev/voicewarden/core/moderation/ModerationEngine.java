package dev.voicewarden.core.moderation;

import dev.voicewarden.api.ConfirmationState;
import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

public final class ModerationEngine {

    private static final int LOCK_STRIPES = 64;

    private final ModerationSettings settings;
    private final MuteLadderSettings ladder;
    private final StrikeTracker tracker;
    private final CustomCommandPlanner commands;
    private final ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];

    public ModerationEngine(ModerationSettings settings, MuteLadderSettings ladder, StrikeTracker tracker, CustomCommandPlanner commands) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.ladder = Objects.requireNonNull(ladder, "ladder");
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.commands = Objects.requireNonNull(commands, "commands");
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    public static ModerationEngine create(
            ModerationSettings settings,
            MuteLadderSettings ladder,
            CustomCommandSettings commands,
            StrikePersistence persistence) {
        return new ModerationEngine(settings, ladder, new StrikeTracker(persistence, settings.window()),
                new CustomCommandPlanner(commands));
    }

    public ModerationSettings settings() {
        return settings;
    }

    public MuteLadderSettings ladder() {
        return ladder;
    }

    public StrikeTracker strikes() {
        return tracker;
    }

    public ModerationDecision evaluate(Detection detection, Instant now) {
        Optional<FlagSeverity> highest = detection.highestSeverity();
        if (highest.isEmpty()) {
            return ModerationDecision.ignored(detection);
        }
        FlagSeverity severity = highest.get();
        boolean confirmed = isConfirmed(detection.confirmation());
        UUID playerId = detection.playerId();
        CustomCommandPlanner.Session session = commands.captureSession(playerId);
        ReentrantLock lock = lockFor(playerId);
        lock.lock();
        try {
            StrikeTracker.Admission admission = tracker.admit(playerId, detection.utteranceId(), severity, confirmed, now);
            if (admission.kind() == StrikeTracker.AdmissionKind.DUPLICATE) {
                return ModerationDecision.duplicate(detection, severity, tracker.strikesInWindow(playerId, now));
            }
            if (!confirmed) {
                tracker.remember(playerId, detection.utteranceId(), UtteranceVerdict.unconfirmed(severity), now);
                return ModerationDecision.unconfirmed(detection, severity, tracker.strikesInWindow(playerId, now));
            }
            return act(detection, severity, admission, session, now);
        } finally {
            lock.unlock();
        }
    }

    public void clearSession(UUID playerId) {
        commands.clearSession(playerId);
    }

    public void pardon(UUID playerId) {
        ReentrantLock lock = lockFor(playerId);
        lock.lock();
        try {
            tracker.pardon(playerId);
        } finally {
            lock.unlock();
        }
    }

    private ModerationDecision act(
            Detection detection,
            FlagSeverity severity,
            StrikeTracker.Admission admission,
            CustomCommandPlanner.Session session,
            Instant now) {
        UUID playerId = detection.playerId();
        boolean escalation = admission.kind() == StrikeTracker.AdmissionKind.ESCALATION;
        boolean reportOnly = settings.isReportOnly(severity);
        boolean priorRecordedStrike = escalation
                && admission.prior().map(UtteranceVerdict::strikeRecorded).orElse(false);
        boolean recordStrike = !reportOnly && !priorRecordedStrike;
        List<String> words = detection.matchedWords();
        int strikes;
        if (escalation) {
            int existingStrikes = tracker.strikesInWindow(playerId, now);
            UtteranceVerdict prior = admission.prior().orElseThrow();
            Optional<VoiceAction> previous = prior.action();
            Optional<EscalationStep> candidateStep = settings.stepFor(severity, recordStrike ? existingStrikes + 1 : existingStrikes);
            if (!escalatesOver(prior, candidateStep)) {
                tracker.remember(playerId, detection.utteranceId(),
                        UtteranceVerdict.confirmed(severity, previous, prior.step(), prior.strikeRecorded()), now);
                return ModerationDecision.duplicate(detection, severity, existingStrikes);
            }
            strikes = recordStrike
                    ? tracker.recordStrike(playerId, detection.playerName(), severity, words, detection.transcript(), now)
                    : existingStrikes;
        } else {
            strikes = recordStrike
                    ? tracker.recordStrike(playerId, detection.playerName(), severity, words, detection.transcript(), now)
                    : tracker.strikesInWindow(playerId, now);
        }
        Optional<EscalationStep> step = settings.stepFor(severity, strikes);
        Optional<VoiceAction> action = step.map(EscalationStep::action);
        tracker.remember(playerId, detection.utteranceId(),
                UtteranceVerdict.confirmed(severity, action, step, priorRecordedStrike || recordStrike), now);

        ViolationCategory category = ViolationCategory.of(severity);
        CustomCommandPlan plan = commands.plan(
                session, detection.playerName(), words, detection.keywordTranscript(), detection.transcript(), action, !escalation);
        if (step.isPresent() && step.get().isCommand()) {
            String expanded = CustomCommandPlanner.interpolate(
                    step.get().commandTemplate().orElseThrow(),
                    detection.playerName(),
                    String.join(", ", words),
                    detection.transcript(),
                    "Voice moderation",
                    category.configKey());
            plan = plan.withExtraCommand(expanded);
        }
        boolean isMute = action.orElse(null) == VoiceAction.MUTE;
        Optional<Duration> muteDuration = Optional.empty();
        if (isMute) {
            EscalationStep muteStep = step.orElseThrow();
            if (muteStep.customDuration()) {
                muteDuration = muteStep.customMuteDuration();
            } else {
                String scopeCategory = ladder.scope() == MuteLadderSettings.Scope.CATEGORY ? category.configKey() : null;
                int priorMutes = tracker.mutesSince(playerId, ladder.ladderWindowStart(category, now), scopeCategory);
                muteDuration = ladder.resolveDuration(category, priorMutes);
            }
        }
        return new ModerationDecision(
                ModerationDecision.Outcome.ACTED,
                detection,
                Optional.of(severity),
                action,
                recordStrike,
                strikes,
                action.orElse(null) == VoiceAction.WARN && settings.autoWarnBuiltin() && builtinWarnAllowed(plan),
                isMute && settings.autoMuteBuiltin() && builtinMuteAllowed(plan),
                muteDuration,
                plan,
                true,
                false,
                true,
                false,
                isMute && detection.phase() == DetectionPhase.LIVE);
    }

    private boolean isConfirmed(ConfirmationState state) {
        return state != ConfirmationState.UNCONFIRMED || !settings.requireConfirmation();
    }

    private boolean builtinMuteAllowed(CustomCommandPlan plan) {
        CustomCommandSettings toggles = commands.settings();
        return !(plan.keywordCommandsRan() && !toggles.builtinOnKeywordCommand())
                && !(plan.muteCommandsRan() && !toggles.builtinOnMuteCommand());
    }

    private boolean builtinWarnAllowed(CustomCommandPlan plan) {
        CustomCommandSettings toggles = commands.settings();
        return !(plan.keywordCommandsRan() && !toggles.builtinOnKeywordCommand())
                && !(plan.profanityCommandsRan() && !toggles.builtinOnProfanityCommand());
    }

    private static boolean escalatesOver(UtteranceVerdict prior, Optional<EscalationStep> candidateStep) {
        Optional<VoiceAction> candidateAction = candidateStep.map(EscalationStep::action);
        int candidateRank = rank(candidateAction);
        int previousRank = rank(prior.action());
        if (candidateRank > previousRank) {
            return true;
        }
        if (candidateRank == previousRank
                && candidateAction.orElse(null) == VoiceAction.COMMAND
                && candidateStep.isPresent()) {
            Optional<String> previousCommand = prior.step().flatMap(EscalationStep::commandTemplate);
            Optional<String> candidateCommand = candidateStep.get().commandTemplate();
            return previousCommand.isEmpty() || !previousCommand.equals(candidateCommand);
        }
        return false;
    }

    private static int rank(Optional<VoiceAction> action) {
        return action.map(value -> switch (value) {
            case REPORT -> 1;
            case WARN -> 2;
            case COMMAND -> 3;
            case MUTE -> 4;
        }).orElse(0);
    }

    private ReentrantLock lockFor(UUID playerId) {
        return locks[Math.floorMod(playerId.hashCode(), LOCK_STRIPES)];
    }
}
