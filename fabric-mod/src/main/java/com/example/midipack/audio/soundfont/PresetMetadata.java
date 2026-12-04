package com.example.midipack.audio.soundfont;

import com.example.midipack.instruments.mapping.PitchRange;

/**
 * Metadata for a single instrument preset inside a SoundFont or SFZ bank.
 * Distinguishes real sampled key coverage from full playable transposed range.
 */
public record PresetMetadata(
        int bank,
        int program,
        String name,
        PitchRange realSampleRange,
        PitchRange playableRange,
        boolean hasVelocityLayers,
        int zoneCount
) implements Comparable<PresetMetadata> {
    public PresetMetadata {
        if (bank < 0 || bank > 128) throw new IllegalArgumentException("bank must be in 0..128");
        if (program < 0 || program > 127) throw new IllegalArgumentException("program must be in 0..127");
        name = (name == null || name.isBlank()) ? ("Preset " + program) : name.trim();
        if (realSampleRange == null) realSampleRange = PitchRange.FULL_MIDI;
        if (playableRange == null) playableRange = PitchRange.FULL_MIDI;
    }

    public boolean isPercussionBank() {
        return bank == 128;
    }

    public String formattedId() {
        return String.format("%03d:%03d", bank, program);
    }

    @Override
    public int compareTo(PresetMetadata other) {
        int byBank = Integer.compare(bank, other.bank);
        return byBank != 0 ? byBank : Integer.compare(program, other.program);
    }
}
