package com.example.midipack.playback;

import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.music.model.PartId;

import java.util.Objects;

/**
 * Per-part (Track + Channel) instrument, soundfont, pitch-policy, and mix routing settings.
 */
public record PartRouting(
        PartId partId,
        String soundbankId,
        int targetBank,
        int targetProgram,
        OutOfRangePolicy outOfRangePolicy,
        int transposeSemitones,
        boolean muted,
        boolean solo
) {
    public PartRouting {
        Objects.requireNonNull(partId, "partId");
        Objects.requireNonNull(outOfRangePolicy, "outOfRangePolicy");
        if (targetBank < -1 || targetBank > 128) throw new IllegalArgumentException("targetBank must be -1 or 0..128");
        if (targetProgram < -1 || targetProgram > 127) throw new IllegalArgumentException("targetProgram must be -1 or 0..127");
    }

    public static PartRouting defaultFor(PartId partId, String defaultSoundbankId, OutOfRangePolicy policy) {
        return new PartRouting(partId, defaultSoundbankId, -1, -1, policy, 0, false, false);
    }

    public PartRouting withSoundbank(String newSoundbankId, int newBank, int newProgram) {
        return new PartRouting(partId, newSoundbankId, newBank, newProgram, outOfRangePolicy, transposeSemitones, muted, solo);
    }

    public PartRouting withPolicy(OutOfRangePolicy policy) {
        return new PartRouting(partId, soundbankId, targetBank, targetProgram, policy, transposeSemitones, muted, solo);
    }

    public PartRouting withMuted(boolean newMuted) {
        return new PartRouting(partId, soundbankId, targetBank, targetProgram, outOfRangePolicy, transposeSemitones, newMuted, solo);
    }

    public PartRouting withSolo(boolean newSolo) {
        return new PartRouting(partId, soundbankId, targetBank, targetProgram, outOfRangePolicy, transposeSemitones, muted, newSolo);
    }

    public PartRouting withTranspose(int semitones) {
        return new PartRouting(partId, soundbankId, targetBank, targetProgram, outOfRangePolicy, semitones, muted, solo);
    }
}
