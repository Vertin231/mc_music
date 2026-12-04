package com.example.midipack.music.midi;

/**
 * Configuration limits and behavior options for importing MIDI files into a Score.
 */
public record MidiImportOptions(
        int maxNotes,
        long maxDurationMicros,
        boolean resolveSustainPedal,
        boolean ignoreEmptyTracks
) {
    public static final int DEFAULT_MAX_NOTES = 250_000;
    public static final long DEFAULT_MAX_DURATION_MICROS = 3L * 3600L * 1_000_000L; // 3 hours

    public static MidiImportOptions defaults() {
        return new MidiImportOptions(DEFAULT_MAX_NOTES, DEFAULT_MAX_DURATION_MICROS, true, true);
    }

    public static MidiImportOptions forDatapackCompatibility() {
        return new MidiImportOptions(25_000, 2_000_000L * 50_000L, true, true);
    }

    public MidiImportOptions {
        if (maxNotes <= 0) throw new IllegalArgumentException("maxNotes must be positive");
        if (maxDurationMicros <= 0) throw new IllegalArgumentException("maxDurationMicros must be positive");
    }
}
