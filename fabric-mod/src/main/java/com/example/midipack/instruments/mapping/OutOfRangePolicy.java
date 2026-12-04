package com.example.midipack.instruments.mapping;

/**
 * Strategy when a MIDI pitch falls outside a backend or instrument's supported range.
 */
public enum OutOfRangePolicy {
    /** Reject or mark out-of-range explicitly without altering pitch. */
    STRICT,
    /** Shift by multiples of 12 semitones to preserve pitch class inside the target range. */
    OCTAVE_FOLD,
    /** Clamp to the nearest boundary note of the target range. */
    CLAMP,
    /** Drop out-of-range notes silently (counting them in stats). */
    DROP
}
