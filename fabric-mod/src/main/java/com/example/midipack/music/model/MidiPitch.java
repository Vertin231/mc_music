package com.example.midipack.music.model;

/**
 * Utilities for standard MIDI note numbers (0..127), note names, octaves, and frequencies.
 */
public final class MidiPitch {
    public static final int MIN_NOTE = 0;
    public static final int MAX_NOTE = 127;
    public static final int VANILLA_NOTEBLOCK_MIN = 54; // F#3
    public static final int VANILLA_NOTEBLOCK_MAX = 78; // F#5

    private static final String[] NOTE_NAMES = {
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
    };

    private MidiPitch() {}

    public static void validate(int midiNote) {
        if (midiNote < MIN_NOTE || midiNote > MAX_NOTE) {
            throw new IllegalArgumentException("MIDI note must be in 0..127, got: " + midiNote);
        }
    }

    /** Returns SPN note name (MIDI 60 = C4). */
    public static String name(int midiNote) {
        validate(midiNote);
        int noteInOctave = midiNote % 12;
        int octave = (midiNote / 12) - 1;
        return NOTE_NAMES[noteInOctave] + octave;
    }

    public static int octave(int midiNote) {
        validate(midiNote);
        return (midiNote / 12) - 1;
    }

    public static double frequencyHz(int midiNote) {
        return frequencyHz(midiNote, 440.0);
    }

    public static double frequencyHz(int midiNote, double a4Hz) {
        validate(midiNote);
        if (!Double.isFinite(a4Hz) || a4Hz <= 0) {
            throw new IllegalArgumentException("a4Hz must be positive and finite");
        }
        return a4Hz * Math.pow(2.0, (midiNote - 69) / 12.0);
    }

    public static boolean isInVanillaNoteBlockRange(int midiNote) {
        return midiNote >= VANILLA_NOTEBLOCK_MIN && midiNote <= VANILLA_NOTEBLOCK_MAX;
    }
}
