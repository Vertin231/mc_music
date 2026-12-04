package com.example.midipack.instruments.mapping;

/**
 * Outcome of mapping a source MIDI note (0..127) onto a target {@link PitchRange}.
 */
public record PitchMappingResult(
        int sourceMidiNote,
        int mappedMidiNote,
        boolean inNativeRange,
        boolean octaveShifted,
        int octaveShiftCount,
        boolean clamped,
        boolean dropped
) {
    public boolean isPlayable() {
        return !dropped;
    }
}
