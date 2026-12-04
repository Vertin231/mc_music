package com.example.midipack.audio.soundfont;

import org.lwjgl.BufferUtils;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;

import javax.sound.sampled.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Pure-Java polyphonic sample synthesizer for SFZ banks (WAV and OGG Vorbis samples).
 * Renders 44.1 kHz stereo PCM with linear resampling, velocity scaling, CC64 sustain, and pitch bend.
 */
public final class SfzLoadedSoundbank implements LoadedSoundbank {
    private static final float OUTPUT_SAMPLE_RATE = 44_100.0f;
    private static final int BUFFER_FRAMES = 512;
    private static final int MAX_VOICES = 64;

    private record SampleBuffer(float[] monoSamples, float sampleRate) {}

    private static final class Voice {
        final int channel;
        final int midiNote;
        final SfzSoundbank.Region region;
        final SampleBuffer buffer;
        final float velocityGain;
        double position;
        double baseIncrement;
        boolean keyReleased;
        boolean releasing;
        float envelope = 1.0f;
        final float releaseStep;

        Voice(int channel, int midiNote, int velocity, SfzSoundbank.Region region, SampleBuffer buffer) {
            this.channel = channel;
            this.midiNote = midiNote;
            this.region = region;
            this.buffer = buffer;
            double dbGain = Math.pow(10.0, region.volumeDb() / 20.0);
            this.velocityGain = (float) ((velocity / 127.0) * dbGain);
            double semitones = (midiNote - region.pitchKeyCenter()) + (region.tuneCents() / 100.0);
            this.baseIncrement = (buffer.sampleRate() / OUTPUT_SAMPLE_RATE) * Math.pow(2.0, semitones / 12.0);
            this.releaseStep = (float) (1.0 / Math.max(1.0, region.releaseSeconds() * OUTPUT_SAMPLE_RATE));
        }
    }

    private final String id;
    private final SfzSoundbank sfz;
    private final Map<Path, SampleBuffer> sampleCache;
    private final List<Voice> voices = new CopyOnWriteArrayList<>();
    private final boolean[] sustainDown = new boolean[16];
    private final float[] channelVolume = new float[16];
    private final float[] channelExpression = new float[16];
    private final float[] channelPan = new float[16];
    private final double[] channelBendFactor = new double[16];
    private volatile double masterGain = 0.8;
    private volatile boolean open = true;
    private final SourceDataLine audioLine;
    private final Thread renderThread;

    private SfzLoadedSoundbank(String id, SfzSoundbank sfz, Map<Path, SampleBuffer> sampleCache, SourceDataLine audioLine) {
        this.id = id;
        this.sfz = sfz;
        this.sampleCache = sampleCache;
        this.audioLine = audioLine;
        Arrays.fill(channelVolume, 100.0f / 127.0f);
        Arrays.fill(channelExpression, 1.0f);
        Arrays.fill(channelPan, 0.5f);
        Arrays.fill(channelBendFactor, 1.0);

        if (audioLine != null) {
            this.renderThread = new Thread(this::renderLoop, "midipack-sfz-" + id);
            this.renderThread.setDaemon(true);
            this.renderThread.start();
        } else {
            this.renderThread = null;
        }
    }

    public static SfzLoadedSoundbank load(String id, Path sfzPath) throws IOException {
        SfzSoundbank sfz = SfzSoundbank.parse(sfzPath);
        Map<Path, SampleBuffer> cache = new HashMap<>();
        for (SfzSoundbank.Region r : sfz.regions()) {
            if (!cache.containsKey(r.samplePath())) {
                cache.put(r.samplePath(), loadSample(r.samplePath()));
            }
        }
        SourceDataLine line = openLineQuietly();
        return new SfzLoadedSoundbank(id, sfz, cache, line);
    }

    private static SourceDataLine openLineQuietly() {
        try {
            AudioFormat format = new AudioFormat(OUTPUT_SAMPLE_RATE, 16, 2, true, false);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) return null;
            SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);
            line.open(format, BUFFER_FRAMES * 4 * 4);
            line.start();
            return line;
        } catch (Exception e) {
            // Headless / CI environments without an audio device still allow state & metadata testing.
            return null;
        }
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public SoundbankMetadata metadata() {
        return sfz.metadata();
    }

    @Override
    public void selectPreset(int channel, int bankMsb, int bankLsb, int program) {
        // SFZ represents a single preset instrument; channel routing handled per Soundbank slot.
    }

    @Override
    public void noteOn(int channel, int midiNote, int velocity) {
        if (!open || velocity <= 0) return;
        int ch = channel & 0x0F;
        Optional<SfzSoundbank.Region> match = sfz.findRegion(midiNote, velocity);
        if (match.isEmpty()) return;
        SampleBuffer buf = sampleCache.get(match.get().samplePath());
        if (buf == null || buf.monoSamples().length == 0) return;
        if (voices.size() >= MAX_VOICES) {
            voices.remove(0);
        }
        voices.add(new Voice(ch, midiNote, velocity, match.get(), buf));
    }

    @Override
    public void noteOff(int channel, int midiNote) {
        if (!open) return;
        int ch = channel & 0x0F;
        for (Voice v : voices) {
            if (v.channel == ch && v.midiNote == midiNote && !v.keyReleased) {
                v.keyReleased = true;
                if (!sustainDown[ch]) {
                    v.releasing = true;
                }
            }
        }
    }

    @Override
    public void controlChange(int channel, int controller, int value) {
        if (!open) return;
        int ch = channel & 0x0F;
        int val = value & 0x7F;
        switch (controller) {
            case 7 -> channelVolume[ch] = val / 127.0f;
            case 10 -> channelPan[ch] = val / 127.0f;
            case 11 -> channelExpression[ch] = val / 127.0f;
            case 64 -> {
                boolean down = val >= 64;
                if (sustainDown[ch] && !down) {
                    for (Voice v : voices) {
                        if (v.channel == ch && v.keyReleased) v.releasing = true;
                    }
                }
                sustainDown[ch] = down;
            }
            case 120, 123 -> {
                sustainDown[ch] = false;
                voices.removeIf(v -> v.channel == ch);
            }
            default -> {}
        }
    }

    @Override
    public void pitchBend(int channel, int value14Bit) {
        if (!open) return;
        int ch = channel & 0x0F;
        double norm = (value14Bit - 8192) / 8192.0;
        channelBendFactor[ch] = Math.pow(2.0, (norm * 2.0) / 12.0);
    }

    @Override
    public void setMasterVolume(double gain0To1) {
        this.masterGain = Math.max(0.0, Math.min(1.0, gain0To1));
    }

    @Override
    public void stopAll() {
        Arrays.fill(sustainDown, false);
        voices.clear();
    }

    public int activeVoiceCount() {
        return voices.size();
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        open = false;
        stopAll();
        if (renderThread != null) renderThread.interrupt();
        if (audioLine != null) {
            try {
                audioLine.stop();
                audioLine.close();
            } catch (Exception ignored) {}
        }
    }

    private void renderLoop() {
        byte[] pcmBytes = new byte[BUFFER_FRAMES * 4];
        ByteBuffer outBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] left = new float[BUFFER_FRAMES];
        float[] right = new float[BUFFER_FRAMES];

        while (open) {
            Arrays.fill(left, 0.0f);
            Arrays.fill(right, 0.0f);

            List<Voice> finished = null;
            for (Voice v : voices) {
                float[] samples = v.buffer.monoSamples();
                double inc = v.baseIncrement * channelBendFactor[v.channel];
                float chGain = (float) (masterGain * channelVolume[v.channel] * channelExpression[v.channel] * v.velocityGain);
                float pan = channelPan[v.channel];
                float lGain = chGain * (1.0f - pan * 0.5f);
                float rGain = chGain * (0.5f + pan * 0.5f);

                boolean loopEnabled = "loop_continuous".equals(v.region.loopMode())
                        || ("loop_sustain".equals(v.region.loopMode()) && !v.keyReleased);
                long loopEnd = v.region.loopEnd() > v.region.loopStart()
                        ? Math.min(samples.length - 1L, v.region.loopEnd())
                        : samples.length - 1L;
                long loopStart = Math.min(loopEnd, v.region.loopStart());

                boolean alive = true;
                for (int i = 0; i < BUFFER_FRAMES; i++) {
                    int idx0 = (int) v.position;
                    if (idx0 >= samples.length - 1) {
                        if (loopEnabled && loopEnd > loopStart) {
                            v.position = loopStart + ((v.position - loopStart) % (loopEnd - loopStart));
                            idx0 = (int) v.position;
                        } else {
                            alive = false;
                            break;
                        }
                    }
                    double frac = v.position - idx0;
                    float sample = (float) (samples[idx0] * (1.0 - frac) + samples[idx0 + 1] * frac);
                    if (v.releasing) {
                        v.envelope -= v.releaseStep;
                        if (v.envelope <= 0.0f) {
                            alive = false;
                            break;
                        }
                    }
                    float val = sample * v.envelope;
                    left[i] += val * lGain;
                    right[i] += val * rGain;
                    v.position += inc;
                    if (loopEnabled && loopEnd > loopStart && v.position >= loopEnd) {
                        v.position = loopStart + ((v.position - loopStart) % (loopEnd - loopStart));
                    }
                }
                if (!alive) {
                    if (finished == null) finished = new ArrayList<>();
                    finished.add(v);
                }
            }
            if (finished != null) voices.removeAll(finished);

            outBuf.clear();
            for (int i = 0; i < BUFFER_FRAMES; i++) {
                short l = (short) Math.max(-32767, Math.min(32767, Math.round(Math.tanh(left[i]) * 32767.0)));
                short r = (short) Math.max(-32767, Math.min(32767, Math.round(Math.tanh(right[i]) * 32767.0)));
                outBuf.putShort(l);
                outBuf.putShort(r);
            }
            audioLine.write(pcmBytes, 0, pcmBytes.length);
        }
    }

    private static SampleBuffer loadSample(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("SFZ sample not found: " + path);
        }
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ogg")) {
            return loadOgg(path);
        }
        return loadWav(path);
    }

    private static SampleBuffer loadWav(Path path) throws IOException {
        try (AudioInputStream raw = AudioSystem.getAudioInputStream(path.toFile())) {
            AudioFormat base = raw.getFormat();
            AudioFormat target = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    base.getSampleRate(),
                    16,
                    base.getChannels(),
                    base.getChannels() * 2,
                    base.getSampleRate(),
                    false
            );
            try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(target, raw)) {
                byte[] bytes = pcmStream.readAllBytes();
                int channels = Math.max(1, target.getChannels());
                int frames = bytes.length / (2 * channels);
                float[] mono = new float[frames];
                ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                for (int f = 0; f < frames; f++) {
                    float sum = 0.0f;
                    for (int c = 0; c < channels; c++) {
                        sum += bb.getShort() / 32768.0f;
                    }
                    mono[f] = sum / channels;
                }
                return new SampleBuffer(mono, target.getSampleRate());
            }
        } catch (UnsupportedAudioFileException e) {
            throw new IOException("Unsupported audio sample format: " + path.getFileName(), e);
        }
    }

    private static SampleBuffer loadOgg(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        ByteBuffer buf = BufferUtils.createByteBuffer(bytes.length);
        buf.put(bytes).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer err = stack.mallocInt(1);
            long vorbis = STBVorbis.stb_vorbis_open_memory(buf, err, null);
            if (vorbis == 0L) throw new IOException("Failed to decode OGG sample: " + path.getFileName());
            try {
                STBVorbisInfo info = STBVorbisInfo.malloc(stack);
                STBVorbis.stb_vorbis_get_info(vorbis, info);
                int channels = Math.max(1, info.channels());
                int sampleRate = Math.max(8000, info.sample_rate());
                int totalFrames = Math.max(0, STBVorbis.stb_vorbis_stream_length_in_samples(vorbis));
                ShortBuffer pcm = BufferUtils.createShortBuffer(totalFrames * channels);
                int decoded = STBVorbis.stb_vorbis_get_samples_short_interleaved(vorbis, channels, pcm);
                float[] mono = new float[Math.max(0, decoded)];
                for (int f = 0; f < decoded; f++) {
                    float sum = 0.0f;
                    for (int c = 0; c < channels; c++) sum += pcm.get(f * channels + c) / 32768.0f;
                    mono[f] = sum / channels;
                }
                return new SampleBuffer(mono, (float) sampleRate);
            } finally {
                STBVorbis.stb_vorbis_close(vorbis);
            }
        }
    }
}
