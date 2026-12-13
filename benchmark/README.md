# Speech regression benchmark

Run from the repository root with Java 21 and FFmpeg on PATH. The first run downloads the selected pinned models under `build/benchmark/models`. Allow about 4 GB for all profiles. The default run uses English Accurate.

```sh
./gradlew :voicewarden-engine:benchmarkSpeech
./gradlew :voicewarden-engine:benchmarkSpeech -Pprofiles=ENGLISH_ACCURATE,MULTILANG,ENGLISH,MULTILANG_GLOBAL
```

Open `build/benchmark/summary.tsv` for totals and per-condition scores. Each selected profile also gets a TSV with its individual transcripts. Save those files before running another revision. Use an idle machine for timing comparisons.

## What the scores mean

The runner converts recordings to 48 kHz mono, pads the last 20 ms frame, applies the named variant, encodes 32 kbps Opus VOIP and replays it through a fresh default player session. Every profile receives the same final clips through Silero and the two-thread recogniser. It evaluates final recognition only. It excludes live partials, IPC, scheduling, tagging, escalation and server actions.

- Word error rate is 100 times total word edits divided by total reference words, ignoring case, punctuation and apostrophes. Split transcripts are joined in order. Fully dropped speech counts as deletions. Non-speech has its own count of nonempty transcripts.
- Dropped means the core session emitted no final audio. A retained clip with blank text may have been rejected by Silero or the recogniser.
- False hits and misses compare any primary rule match in a case to the independent expected label. Each cell shows errors divided by eligible cases. A zero denominator means no examples. Reference hits show what the bundled rules flag even with a perfect transcript. The verifier column records English's second pass on hits. No verdict or punishment is simulated.
- Latency is wall time per retained case across all its segments, including Silero, recognition, matching and optional verification. Percentiles use nearest rank and include first inference. A dropped case contributes no timing sample.

The sample is deliberately small. The positive cases are three versions of one isolated profanity recording. A personal name, a literal animal reference and water barriers are labelled clear even when their spellings appear in the wordlist. These are regression cases, not estimates of player behaviour or production error rates.

## Extending the corpus

Add licensed recordings under `audio/` and a tab-separated row to `references.tsv`. Use a unique filename, source category, verbatim transcript, comma-separated variants or `-`, and either `flag` or `clear`. Quiet divides gain by 12, noise adds seeded white noise at 10 dB SNR, echo adds a 140 ms reflection at 40% gain, and dropout zeroes 120 ms starting halfway through the recording. The runner also generates silence, hiss and a four-note chime.

## Recording credits

- The unmodified FLAC recordings and corresponding transcripts are from [LibriSpeech SLR12](https://www.openslr.org/12/) by Vassil Panayotov, Guoguo Chen, Daniel Povey and Sanjeev Khudanpur, under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The manifest identifies the test split and original utterance ID. Transcripts were lowercased.
- The unmodified US English pronunciations [sheet](https://commons.wikimedia.org/wiki/File:En-us-sheet.ogg) and [shit](https://commons.wikimedia.org/wiki/File:En-us-shit.ogg) are by Dvortygirl, under [CC BY-SA 2.5](https://creativecommons.org/licenses/by-sa/2.5/). Audio variants are generated in memory. Share adaptations of these recordings under the same licence.
