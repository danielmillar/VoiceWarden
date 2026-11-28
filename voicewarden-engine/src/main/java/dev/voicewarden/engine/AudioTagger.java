package dev.voicewarden.engine;

import dev.voicewarden.core.ipc.IpcMessage;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public interface AudioTagger extends AutoCloseable {

    AudioTagger NONE = new AudioTagger() {
        @Override
        public Output tag(float[] samples) {
            return Output.EMPTY;
        }

        @Override
        public boolean isActive() {
            return false;
        }

        @Override
        public String describe() {
            return "off";
        }

        @Override
        public void close() {
        }
    };

    Set<String> MUSIC_LABELS = Set.of(
            "music",
            "song",
            "background music",
            "theme music",
            "soundtrack music",
            "video game music",
            "pop music",
            "hip hop music",
            "rock music",
            "electronic music",
            "dance music",
            "electronic dance music",
            "house music",
            "drum and bass",
            "electronica",
            "trance music",
            "classical music",
            "soul music",
            "folk music",
            "vocal music",
            "rapping",
            "musical instrument");

    Set<String> SPEECH_LABELS = Set.of(
            "speech",
            "male speech, man speaking",
            "female speech, woman speaking",
            "child speech, kid speaking",
            "conversation",
            "narration, monologue");

    record Output(float musicScore, float speechScore, List<IpcMessage.AudioTag> topTags) {
        public static final Output EMPTY = new Output(0f, 0f, List.of());

        public Output {
            topTags = topTags == null ? List.of() : List.copyOf(topTags);
        }

        public static Output fromTags(List<IpcMessage.AudioTag> tags) {
            if (tags == null || tags.isEmpty()) {
                return EMPTY;
            }
            float music = 0f;
            float speech = 0f;
            for (IpcMessage.AudioTag tag : tags) {
                String lower = tag.name().trim().toLowerCase(Locale.ROOT);
                if (MUSIC_LABELS.contains(lower) || lower.endsWith(" music")) {
                    music = Math.max(music, tag.score());
                }
                if (SPEECH_LABELS.contains(lower)) {
                    speech = Math.max(speech, tag.score());
                }
            }
            return new Output(music, speech, tags);
        }
    }

    Output tag(float[] samples);

    default boolean isActive() {
        return true;
    }

    String describe();

    @Override
    void close();
}
