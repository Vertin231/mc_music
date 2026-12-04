package com.example.midipack.audio.soundfont;

import javax.sound.midi.*;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * {@link LoadedSoundbank} backed by an isolated Java Sound Gervill {@link Synthesizer} instance.
 * Supports SF2 natively and SF3 via {@link Sf2Inspector#decodeSf3ToSf2Bytes(byte[])}.
 */
public final class GervillLoadedSoundbank implements LoadedSoundbank {
    private final String id;
    private final SoundbankMetadata metadata;
    private final Synthesizer synth;
    private final Soundbank soundbank;
    private final MidiChannel[] channels;
    private final int[] channelVolumes = new int[16];
    private volatile double masterGain = 0.8;
    private volatile boolean open = true;

    private GervillLoadedSoundbank(String id, SoundbankMetadata metadata, Synthesizer synth, Soundbank soundbank) {
        this.id = id;
        this.metadata = metadata;
        this.synth = synth;
        this.soundbank = soundbank;
        this.channels = synth.getChannels();
        for (int i = 0; i < 16; i++) channelVolumes[i] = 100;
        applyMasterGain();
    }

    public static GervillLoadedSoundbank load(String id, Path path, SoundbankMetadata metadata)
            throws IOException, InvalidMidiDataException, MidiUnavailableException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(metadata, "metadata");

        Soundbank bank;
        if (metadata.format() == SoundbankFormat.SF3) {
            byte[] sf3Bytes = Files.readAllBytes(path);
            byte[] sf2Bytes = Sf2Inspector.decodeSf3ToSf2Bytes(sf3Bytes);
            bank = MidiSystem.getSoundbank(new ByteArrayInputStream(sf2Bytes));
        } else {
            try (var in = new BufferedInputStream(Files.newInputStream(path))) {
                bank = MidiSystem.getSoundbank(in);
            }
        }
        if (bank == null) {
            throw new InvalidMidiDataException("Java Sound rejected SoundFont: " + path.getFileName());
        }

        Synthesizer synth = MidiSystem.getSynthesizer();
        synth.open();
        try {
            if (!synth.loadAllInstruments(bank)) {
                throw new InvalidMidiDataException("Synthesizer failed to load instruments from " + path.getFileName());
            }
            return new GervillLoadedSoundbank(id, metadata, synth, bank);
        } catch (Throwable t) {
            try { synth.close(); } catch (Exception ignored) {}
            throw t;
        }
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public SoundbankMetadata metadata() {
        return metadata;
    }

    @Override
    public synchronized void selectPreset(int channel, int bankMsb, int bankLsb, int program) {
        if (!open) return;
        MidiChannel ch = channelAt(channel);
        if (ch == null) return;
        int bank = ((bankMsb & 0x7F) << 7) | (bankLsb & 0x7F);
        ch.controlChange(0, bankMsb & 0x7F);
        ch.controlChange(32, bankLsb & 0x7F);
        ch.programChange(bank, program & 0x7F);
    }

    @Override
    public synchronized void noteOn(int channel, int midiNote, int velocity) {
        if (!open) return;
        MidiChannel ch = channelAt(channel);
        if (ch != null) ch.noteOn(midiNote, velocity);
    }

    @Override
    public synchronized void noteOff(int channel, int midiNote) {
        if (!open) return;
        MidiChannel ch = channelAt(channel);
        if (ch != null) ch.noteOff(midiNote);
    }

    @Override
    public synchronized void controlChange(int channel, int controller, int value) {
        if (!open) return;
        MidiChannel ch = channelAt(channel);
        if (ch == null) return;
        if (controller == 7) {
            channelVolumes[channel & 0x0F] = value & 0x7F;
            ch.controlChange(7, scaledChannelVolume(value & 0x7F));
        } else {
            ch.controlChange(controller, value);
        }
    }

    @Override
    public synchronized void pitchBend(int channel, int value14Bit) {
        if (!open) return;
        MidiChannel ch = channelAt(channel);
        if (ch != null) ch.setPitchBend(value14Bit);
    }

    @Override
    public synchronized void setMasterVolume(double gain0To1) {
        this.masterGain = Math.max(0.0, Math.min(1.0, gain0To1));
        applyMasterGain();
    }

    @Override
    public synchronized void stopAll() {
        if (!open) return;
        for (MidiChannel ch : channels) {
            if (ch != null) {
                ch.controlChange(64, 0);
                ch.allNotesOff();
                ch.allSoundOff();
            }
        }
    }

    @Override
    public boolean isOpen() {
        return open && synth.isOpen();
    }

    @Override
    public synchronized void close() {
        if (!open) return;
        open = false;
        try {
            stopAll();
        } catch (Exception ignored) {}
        try {
            synth.unloadAllInstruments(soundbank);
        } catch (Exception ignored) {}
        try {
            synth.close();
        } catch (Exception ignored) {}
    }

    private MidiChannel channelAt(int channel) {
        int idx = Math.max(0, Math.min(15, channel));
        return idx < channels.length ? channels[idx] : null;
    }

    private int scaledChannelVolume(int cc7) {
        return Math.max(0, Math.min(127, (int) Math.round(cc7 * masterGain)));
    }

    private void applyMasterGain() {
        for (int i = 0; i < Math.min(16, channels.length); i++) {
            if (channels[i] != null) {
                channels[i].controlChange(7, scaledChannelVolume(channelVolumes[i]));
            }
        }
    }
}
