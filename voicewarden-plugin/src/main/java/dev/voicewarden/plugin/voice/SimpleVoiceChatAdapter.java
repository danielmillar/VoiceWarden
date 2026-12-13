package dev.voicewarden.plugin.voice;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.LocationalSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;
import de.maxhenkel.voicechat.api.events.StaticSoundPacketEvent;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Server;
import org.jetbrains.annotations.Nullable;

public final class SimpleVoiceChatAdapter implements VoiceBackendAdapter, VoicechatPlugin {

    public static final String PLUGIN_NAME = "voicechat";
    public static final String PLUGIN_ID = "voicewarden";
    private static final int PRIORITY = 100;

    private record WhisperSample(long sequenceNumber, boolean whispering) {
    }

    private final Server server;
    private final VoicePacketPolicy policy;
    private final VoiceAudioSink sink;
    private final Map<UUID, WhisperSample> recentMutedWhispers = new ConcurrentHashMap<>();
    private volatile boolean active;
    private volatile boolean desiredActive;
    private volatile boolean registeredWithVoicechat;
    private volatile boolean eventsRegistered;
    private volatile boolean serverLoaded;
    private volatile boolean startupCheckCompleted;
    private volatile boolean restartRequired;
    private volatile @Nullable Runnable onHookReady;

    SimpleVoiceChatAdapter(Server server, VoicePacketPolicy policy, VoiceAudioSink sink) {
        this.server = server;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    static VoiceBackendAdapter create(Server server, VoicePacketPolicy policy, VoiceAudioSink sink) {
        return new SimpleVoiceChatAdapter(server, policy, sink);
    }

    @Override
    public String name() {
        return "Simple Voice Chat";
    }

    @Override
    public synchronized void register() {
        if (registeredWithVoicechat) {
            if (startupCheckCompleted && !eventsRegistered) {
                desiredActive = true;
                active = false;
                restartRequired = true;
                return;
            }
            desiredActive = true;
            restartRequired = false;
            active = true;
            return;
        }
        if (serverLoaded) {
            desiredActive = false;
            active = false;
            restartRequired = true;
            return;
        }
        BukkitVoicechatService service = server.getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            desiredActive = false;
            active = false;
            throw new IllegalStateException("Simple Voice Chat is enabled but did not provide BukkitVoicechatService");
        }
        service.registerPlugin(this);
        registeredWithVoicechat = true;
        desiredActive = true;
        restartRequired = false;
        active = true;
    }

    @Override
    public synchronized void unregister() {
        desiredActive = false;
        active = false;
        restartRequired = false;
        recentMutedWhispers.clear();
    }

    @Override
    public boolean isHooked() {
        return active && (!startupCheckCompleted || eventsRegistered);
    }

    @Override
    public boolean requiresRestartToHook() {
        return restartRequired;
    }

    @Override
    public boolean canActivateWithoutRestart() {
        if (eventsRegistered) {
            return true;
        }
        if (!registeredWithVoicechat) {
            return !serverLoaded;
        }
        return !startupCheckCompleted;
    }

    @Override
    public synchronized void onServerLoad() {
        serverLoaded = true;
    }

    @Override
    public synchronized void verifyStartupHook() {
        startupCheckCompleted = true;
        if (registeredWithVoicechat && !eventsRegistered) {
            active = false;
            restartRequired = true;
        }
    }

    @Override
    public void onHookReady(Runnable callback) {
        this.onHookReady = callback;
    }

    boolean isActive() {
        return active;
    }

    @Override
    public String getPluginId() {
        return PLUGIN_ID;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophone, PRIORITY);
        registration.registerEvent(PlayerDisconnectedEvent.class, this::onDisconnect, PRIORITY);
        registration.registerEvent(JoinGroupEvent.class, this::onJoinGroup, PRIORITY);
        registration.registerEvent(LeaveGroupEvent.class, this::onLeaveGroup, PRIORITY);
        registration.registerEvent(EntitySoundPacketEvent.class, this::onSound, PRIORITY);
        registration.registerEvent(LocationalSoundPacketEvent.class, this::onSound, PRIORITY);
        registration.registerEvent(StaticSoundPacketEvent.class, this::onSound, PRIORITY);
        synchronized (this) {
            eventsRegistered = true;
            restartRequired = false;
            if (desiredActive) {
                active = true;
            }
        }
        Runnable callback = onHookReady;
        if (callback != null) {
            callback.run();
        }
    }

    void onMicrophone(MicrophonePacketEvent event) {
        if (!active) {
            return;
        }
        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null || sender.getPlayer() == null) {
            return;
        }
        UUID playerId = sender.getPlayer().getUuid();
        MicrophonePacket packet = event.getPacket();
        Group group = sender.isInGroup() ? sender.getGroup() : null;
        String groupName = group == null ? null : group.getName();
        boolean openGroup = group != null && group.getType() == Group.Type.OPEN;
        switch (policy.microphone(playerId, groupName, openGroup, packet.isWhispering())) {
            case BLOCK -> {
                event.cancel();
                policy.gate().onMutedSpeakAttempt(playerId);
            }
            case BLOCK_NO_CONSENT -> {
                event.cancel();
                policy.gate().onUnconsentedSpeakAttempt(playerId);
            }
            case MONITOR -> {
                recordMutedWhisper(playerId, packet);
                sink.voiceGroup(playerId, group == null ? null : group.getId());
                byte[] opus = packet.getOpusEncodedData();
                if (opus == null || opus.length == 0) {
                    sink.speakingStopped(playerId);
                } else {
                    sink.submitOpus(playerId, opus, 0, opus.length);
                }
            }
            case PASS -> recordMutedWhisper(playerId, packet);
        }
    }

    void onDisconnect(PlayerDisconnectedEvent event) {
        recentMutedWhispers.remove(event.getPlayerUuid());
        if (!active) {
            return;
        }
        sink.playerLeft(event.getPlayerUuid());
    }

    void onJoinGroup(JoinGroupEvent event) {
        if (!active) {
            return;
        }
        VoicechatConnection connection = event.getConnection();
        if (connection == null || connection.getPlayer() == null) {
            return;
        }
        Group group = event.getGroup();
        sink.voiceGroup(connection.getPlayer().getUuid(), group == null ? null : group.getId());
    }

    void onLeaveGroup(LeaveGroupEvent event) {
        if (!active) {
            return;
        }
        VoicechatConnection connection = event.getConnection();
        if (connection == null || connection.getPlayer() == null) {
            return;
        }
        sink.voiceGroup(connection.getPlayer().getUuid(), null);
    }

    void onSound(SoundPacketEvent<?> event) {
        if (!active) {
            return;
        }
        VoicechatConnection receiver = event.getReceiverConnection();
        if (receiver != null && receiver.getPlayer() != null
                && policy.blocksListening(receiver.getPlayer().getUuid())) {
            event.cancel();
            return;
        }
        if (!isProximityDelivery(event)) {
            return;
        }
        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null || sender.getPlayer() == null) {
            return;
        }
        UUID senderId = sender.getPlayer().getUuid();
        boolean whispering = isWhisperingDelivery(senderId, event);
        if (policy.blocksProximitySend(senderId, whispering)) {
            event.cancel();
        }
    }

    private void recordMutedWhisper(UUID playerId, MicrophonePacket packet) {
        if (!policy.gate().isMuted(playerId)) {
            if (!recentMutedWhispers.isEmpty()) {
                recentMutedWhispers.remove(playerId);
            }
            return;
        }
        Long sequenceNumber = sequenceNumberOf(packet);
        if (sequenceNumber != null) {
            recentMutedWhispers.put(playerId, new WhisperSample(sequenceNumber, packet.isWhispering()));
        }
    }

    private boolean isWhisperingDelivery(UUID senderId, SoundPacketEvent<?> event) {
        if (event.getPacket() instanceof EntitySoundPacket entityPacket) {
            return entityPacket.isWhispering();
        }
        if (SoundPacketEvent.SOURCE_SPECTATOR.equals(event.getSource())
                && event.getPacket() instanceof SoundPacket soundPacket) {
            WhisperSample sample = recentMutedWhispers.get(senderId);
            if (sample != null && sample.sequenceNumber() == soundPacket.getSequenceNumber()) {
                return sample.whispering();
            }
        }
        return false;
    }

    @Nullable
    private static Long sequenceNumberOf(MicrophonePacket packet) {
        StaticSoundPacket.Builder<?> builder = packet.staticSoundPacketBuilder();
        if (builder == null) {
            return null;
        }
        StaticSoundPacket built = builder.build();
        return built == null ? null : built.getSequenceNumber();
    }

    private static boolean isProximityDelivery(SoundPacketEvent<?> event) {
        String source = event.getSource();
        if (SoundPacketEvent.SOURCE_PLUGIN.equals(source) || SoundPacketEvent.SOURCE_GROUP.equals(source)) {
            return false;
        }
        if (event instanceof StaticSoundPacketEvent) {
            return SoundPacketEvent.SOURCE_SPECTATOR.equals(source);
        }
        return event instanceof EntitySoundPacketEvent || event instanceof LocationalSoundPacketEvent;
    }
}
