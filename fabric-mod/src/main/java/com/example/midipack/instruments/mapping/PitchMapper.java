package com.example.midipack.instruments.mapping;

import com.example.midipack.music.model.MidiPitch;

import java.util.Objects;

/**
 * Independent pitch mapping engine supporting full 0..127 MIDI notes, transposition,
 * octave folding, clamping, strict validation, and out-of-range diagnostics.
 */
public final class PitchMapper {
    private PitchMapper() {}

    public static PitchMappingResult map(int midiNote, PitchRange targetRange, OutOfRangePolicy policy) {
        return map(midiNote, 0, targetRange, policy);
    }

    public static PitchMappingResult map(int midiNote, int transposeSemitones,
                                         PitchRange targetRange, OutOfRangePolicy policy) {
        MidiPitch.validate(midiNote);
        Objects.requireNonNull(targetRange, "targetRange");
        Objects.requireNonNull(policy, "policy");

        int transposed = midiNote + transposeSemitones;
        if (transposed < 0 || transposed > 127) {
            if (policy == OutOfRangePolicy.STRICT) {
                throw new IllegalArgumentException(
                        "Transposed MIDI pitch " + transposed + " is outside 0..127");
            }
            if (policy == OutOfRangePolicy.DROP) {
                return new PitchMappingResult(midiNote, -1, false, false, 0, false, true);
            }
            transposed = Math.max(0, Math.min(127, transposed));
        }

        if (targetRange.contains(transposed)) {
            return new PitchMappingResult(midiNote, transposed, true, false, 0, false, false);
        }

        return switch (policy) {
            case STRICT -> throw new IllegalArgumentException(
                    "MIDI pitch " + MidiPitch.name(transposed) + " (" + transposed
                            + ") is outside target range " + targetRange.describe());
            case DROP -> new PitchMappingResult(midiNote, -1, false, false, 0, false, true);
            case CLAMP -> {
                int clamped = Math.max(targetRange.minNote(), Math.min(targetRange.maxNote(), transposed));
                yield new PitchMappingResult(midiNote, clamped, false, false, 0, true, false);
            }
            case OCTAVE_FOLD -> {
                int pitch = transposed;
                int octaves = 0;
                while (pitch < targetRange.minNote() && pitch + 12 <= 127) {
                    pitch += 12;
                    octaves++;
                }
                while (pitch > targetRange.maxNote() && pitch - 12 >= 0) {
                    pitch -= 12;
                    octaves--;
                }
                if (!targetRange.contains(pitch)) {
                    // Range is narrower than one octave; fall back to clamping inside range.
                    int clamped = Math.max(targetRange.minNote(), Math.min(targetRange.maxNote(), pitch));
                    yield new PitchMappingResult(midiNote, clamped, false, octaves != 0, octaves, true, false);
                }
                yield new PitchMappingResult(midiNote, pitch, false, octaves != 0, octaves, false, false);
            }
        };
    }
}
