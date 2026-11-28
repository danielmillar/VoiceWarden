package dev.voicewarden.engine;

import com.k2fsa.sherpa.onnx.AudioEvent;
import com.k2fsa.sherpa.onnx.AudioTagging;
import com.k2fsa.sherpa.onnx.AudioTaggingConfig;
import com.k2fsa.sherpa.onnx.AudioTaggingModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import dev.voicewarden.core.ipc.IpcMessage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class SherpaAudioTagger implements AudioTagger {

    public static final int TOP_K = 10;

    private final AudioTaggingSettings.Model model;
    private final AudioTagging tagger;
    private boolean closed;

    private SherpaAudioTagger(AudioTaggingSettings.Model model, AudioTagging tagger) {
        this.model = model;
        this.tagger = tagger;
    }

    public static SherpaAudioTagger open(Path modelDir, AudioTaggingSettings.Model model) {
        Objects.requireNonNull(modelDir, "modelDir");
        Objects.requireNonNull(model, "model");
        if (!(ModelFiles.discover(ModelKind.AUDIO_TAGGING, modelDir) instanceof ModelFiles.AudioTagging files)) {
            throw new ModelLayoutException("Model directory " + modelDir + " does not hold an audio tagging model");
        }
        AudioTaggingModelConfig modelConfig = AudioTaggingModelConfig.builder()
                .setCED(files.model().toString())
                .setNumThreads(1)
                .setProvider("cpu")
                .setDebug(false)
                .build();
        AudioTaggingConfig config = AudioTaggingConfig.builder()
                .setModel(modelConfig)
                .setLabels(files.labels().toString())
                .setTopK(TOP_K)
                .build();
        return new SherpaAudioTagger(model, new AudioTagging(config));
    }

    @Override
    public Output tag(float[] samples) {
        if (samples == null || samples.length == 0) {
            return Output.EMPTY;
        }
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Audio tagger is closed");
            }
            OfflineStream stream = tagger.createStream();
            try {
                stream.acceptWaveform(samples, SpeechRecognizerEngine.SAMPLE_RATE);
                AudioEvent[] events = tagger.compute(stream, TOP_K);
                if (events == null || events.length == 0) {
                    return Output.EMPTY;
                }
                List<IpcMessage.AudioTag> tags = new ArrayList<>(events.length);
                for (AudioEvent event : events) {
                    if (event != null && event.getName() != null) {
                        tags.add(new IpcMessage.AudioTag(event.getName(), event.getProb()));
                    }
                }
                return Output.fromTags(tags);
            } finally {
                stream.release();
            }
        }
    }

    @Override
    public String describe() {
        return "CED-" + model.name() + " (" + model.artifact().id() + ")";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        tagger.release();
    }
}
