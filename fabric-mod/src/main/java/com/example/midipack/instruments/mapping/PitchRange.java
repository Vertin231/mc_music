package com.example.midipack.instruments.mapping;

import com.example.midipack.music.model.MidiPitch;

/**
 * Inclusive MIDI note range [minNote, maxNote] within 0..127.
 */
public record PitchRange(int minNote, int maxNote) {
    public static final PitchRange FULL_MIDI = new PitchRange(0, 127);
    public static final PitchRange VANILLA_NOTEBLOCK = new PitchRange(MidiPitch.VANILLA_NOTEBLOCK_MIN, MidiPitch.VANILLA_NOTEBLOCK_MAX);

    public PitchRange {
        MidiPitch.validate(minNote);
        MidiPitch.validate(maxNote);
        if (minNote > maxNote) {
            throw new IllegalArgumentException("minNote (" + minNote + ") must be <= maxNote (" + maxNote + ")");
        }
    }

    public boolean contains(int midiNote) {
        return midiNote >= minNote && midiNote <= maxNote;
    }

    public int semitoneSpan() {
        return maxNote - minNote + 1;
    }

    public String describe() {
        return MidiPitch.name(minNote) + " (" + minNote + ") .. " + MidiPitch.name(maxNote) + " (" + maxNote + ")";
    }
}
