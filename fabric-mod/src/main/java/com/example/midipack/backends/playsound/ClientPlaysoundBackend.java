package com.example.midipack.backends.playsound;

import com.example.midipack.instruments.mapping.GmInstrumentCatalog;
import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.instruments.mapping.PitchRange;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.Score;
import com.example.midipack.playback.BackendCapabilities;
import com.example.midipack.playback.BackendType;
import com.example.midipack.playback.PartRouting;
import com.example.midipack.playback.PlaybackBackend;
import com.example.midipack.playback.RoutingTable;

import java.util.Objects;

/**
 * Live local client Playsound backend using Minecraft's note-block sound palette.
 * Uses a functional {@link SoundSink} so it works in Minecraft client and headless unit tests.
 */
public final class ClientPlaysoundBackend implements PlaybackBackend {
    @FunctionalInterface
    public interface SoundSink {
        void play(String soundId, float volume, float pitch);
    }

    private static final BackendCapabilities CAPABILITIES = new BackendCapabilities(
            true,
            true,
            true,
            false,
            false,
            true,
            false,
            PitchRange.VANILLA_NOTEBLOCK,
            64
    );

    private final SoundSink sink;
    private final int[] channelPrograms = new int[16];
    private final float[] channelVolumes = new float[16];

    public ClientPlaysoundBackend(SoundSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
        for (int i = 0; i < 16; i++) channelVolumes[i] = 1.0f;
    }

    @Override
    public BackendType type() {
        return BackendType.PLAYSOUND;
    }

    @Override
    public BackendCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public void initialize() {
        for (int i = 0; i < 16; i++) {
            channelPrograms[i] = 0;
            channelVolumes[i] = 1.0f;
        }
    }

    @Override
    public void prepareScore(Score score, RoutingTable routing) {
        initialize();
        for (var part : score.parts()) {
            channelPrograms[part.id().channel()] = part.initialProgram();
        }
    }

    @Override
    public void noteOn(MusicEvent.NoteOnEvent event, PitchMappingResult pitch, PartRouting route) {
        int ch = event.channel();
        int prog = route.targetProgram() >= 0 ? route.targetProgram() : channelPrograms[ch];
        String nbInst = GmInstrumentCatalog.toVanillaNoteBlockInstrument(ch, prog, pitch.mappedMidiNote());
        String soundId = GmInstrumentCatalog.toVanillaSoundEvent(nbInst);
        float vol = Math.max(0.05f, (event.velocity() / 127.0f) * channelVolumes[ch]);
        float mcPitch = (float) Math.pow(2.0, (pitch.mappedMidiNote() - 66) / 12.0);
        sink.play(soundId, vol, mcPitch);
    }

    @Override
    public void noteOff(MusicEvent.NoteOffEvent event, PartRouting route) {
        // Minecraft vanilla playsound events are one-shot and do not support true note-off envelopes.
    }

    @Override
    public void controlChange(MusicEvent.ControlChangeEvent event, PartRouting route) {
        if (event.controller() == MusicEvent.ControlChangeEvent.CC_VOLUME) {
            channelVolumes[event.channel()] = event.value() / 127.0f;
        }
    }

    @Override
    public void programChange(MusicEvent.ProgramChangeEvent event, PartRouting route) {
        channelPrograms[event.channel()] = event.program();
    }

    @Override
    public void pitchBend(MusicEvent.PitchBendEvent event, PartRouting route) {
        // Not supported by discrete playsound attack events.
    }

    @Override
    public void stopAll() {
        // One-shot playsound sink requires no stateful stop unless client calls stopSounds.
    }

    @Override
    public void dispose() {
        stopAll();
    }
}
