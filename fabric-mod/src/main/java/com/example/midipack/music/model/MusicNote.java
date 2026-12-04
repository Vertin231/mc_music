package com.example.midipack.music.model;

import com.example.midipack.music.timing.Rational;
import com.example.midipack.music.timing.TempoMap;

import java.util.Objects;

/**
 * Unified immutable note representation retaining exact rational musical time,
 * microsecond timestamps, key-release vs sustain-pedal-extended release, and expression metadata.
 */
public record MusicNote(
        long noteId,
        long startTick,
        long keyEndTick,
        long audibleEndTick,
        Rational startBeat,
        Rational keyDurationBeats,
        Rational audibleDurationBeats,
        Rational startMicros,
        Rational keyDurationMicros,
        Rational audibleDurationMicros,
        int trackIndex,
        int channel,
        int bankMsb,
        int bankLsb,
        int program,
        int midiNote,
        int velocity,
        int releaseVelocity,
        boolean percussion
) {
    public MusicNote {
        MidiPitch.validate(midiNote);
        Objects.requireNonNull(startBeat, "startBeat");
        Objects.requireNonNull(keyDurationBeats, "keyDurationBeats");
        Objects.requireNonNull(audibleDurationBeats, "audibleDurationBeats");
        Objects.requireNonNull(startMicros, "startMicros");
        Objects.requireNonNull(keyDurationMicros, "keyDurationMicros");
        Objects.requireNonNull(audibleDurationMicros, "audibleDurationMicros");
        if (startTick < 0 || keyEndTick < startTick || audibleEndTick < keyEndTick) {
            throw new IllegalArgumentException("Invalid tick bounds for MusicNote");
        }
        if (trackIndex < 0 || channel < 0 || channel > 15 || bankMsb < 0 || bankMsb > 127
                || bankLsb < 0 || bankLsb > 127 || program < 0 || program > 127
                || velocity < 1 || velocity > 127 || releaseVelocity < 0 || releaseVelocity > 127) {
            throw new IllegalArgumentException("Invalid MIDI note metadata");
        }
    }

    public PartId partId() {
        return new PartId(trackIndex, channel);
    }

    public boolean wasExtendedBySustain() {
        return audibleEndTick > keyEndTick;
    }

    public int startGameTick() {
        return TempoMap.microsToGameTick(startMicros);
    }

    public int audibleDurationGameTicks() {
        int endGameTick = TempoMap.microsToGameTick(startMicros.add(audibleDurationMicros));
        return Math.max(1, endGameTick - startGameTick());
    }
}
