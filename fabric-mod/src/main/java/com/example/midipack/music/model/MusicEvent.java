package com.example.midipack.music.model;

import com.example.midipack.music.timing.Rational;

/**
 * Unified chronological musical event sealed hierarchy.
 * All events carry exact MIDI tick, quarter-note beat, and microsecond timestamps.
 */
public sealed interface MusicEvent permits
        MusicEvent.TempoChange,
        MusicEvent.TimeSignatureChange,
        MusicEvent.ProgramChangeEvent,
        MusicEvent.ControlChangeEvent,
        MusicEvent.PitchBendEvent,
        MusicEvent.NoteOnEvent,
        MusicEvent.NoteOffEvent {

    long midiTick();

    Rational beat();

    Rational micros();

    int trackIndex();

    /** Ordering priority at the exact same MIDI tick: meta -> bank/program -> CC -> pitch bend -> note off -> note on. */
    int sameTickPriority();

    record TempoChange(
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int microsPerQuarter
    ) implements MusicEvent {
        public TempoChange {
            if (midiTick < 0 || microsPerQuarter <= 0) {
                throw new IllegalArgumentException("Invalid tempo change");
            }
        }

        public double bpm() {
            return 60_000_000.0 / microsPerQuarter;
        }

        @Override
        public int sameTickPriority() {
            return 0;
        }
    }

    record TimeSignatureChange(
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int numerator,
            int denominator,
            int clocksPerClick,
            int thirtySecondsPerQuarter
    ) implements MusicEvent {
        public TimeSignatureChange {
            if (midiTick < 0 || numerator <= 0 || denominator <= 0) {
                throw new IllegalArgumentException("Invalid time signature");
            }
        }

        @Override
        public int sameTickPriority() {
            return 1;
        }
    }

    record ProgramChangeEvent(
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int channel,
            int bankMsb,
            int bankLsb,
            int program
    ) implements MusicEvent {
        public ProgramChangeEvent {
            if (midiTick < 0 || channel < 0 || channel > 15 || bankMsb < 0 || bankMsb > 127
                    || bankLsb < 0 || bankLsb > 127 || program < 0 || program > 127) {
                throw new IllegalArgumentException("Invalid program change event");
            }
        }

        @Override
        public int sameTickPriority() {
            return 2;
        }
    }

    record ControlChangeEvent(
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int channel,
            int controller,
            int value
    ) implements MusicEvent {
        public static final int CC_BANK_SELECT_MSB = 0;
        public static final int CC_MODULATION = 1;
        public static final int CC_VOLUME = 7;
        public static final int CC_PAN = 10;
        public static final int CC_EXPRESSION = 11;
        public static final int CC_BANK_SELECT_LSB = 32;
        public static final int CC_SUSTAIN_PEDAL = 64;
        public static final int CC_REVERB_SEND = 91;
        public static final int CC_CHORUS_SEND = 93;
        public static final int CC_ALL_SOUND_OFF = 120;
        public static final int CC_RESET_ALL_CONTROLLERS = 121;
        public static final int CC_ALL_NOTES_OFF = 123;

        public ControlChangeEvent {
            if (midiTick < 0 || channel < 0 || channel > 15 || controller < 0 || controller > 127
                    || value < 0 || value > 127) {
                throw new IllegalArgumentException("Invalid control change event");
            }
        }

        public boolean isSustainPedal() {
            return controller == CC_SUSTAIN_PEDAL;
        }

        public boolean isSustainDown() {
            return controller == CC_SUSTAIN_PEDAL && value >= 64;
        }

        @Override
        public int sameTickPriority() {
            return (controller == CC_BANK_SELECT_MSB || controller == CC_BANK_SELECT_LSB) ? 1 : 3;
        }
    }

    record PitchBendEvent(
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int channel,
            int value14Bit
    ) implements MusicEvent {
        public static final int CENTER = 8192;

        public PitchBendEvent {
            if (midiTick < 0 || channel < 0 || channel > 15 || value14Bit < 0 || value14Bit > 16383) {
                throw new IllegalArgumentException("Invalid pitch bend event");
            }
        }

        /** Normalized bend in [-1.0, +1.0]. */
        public double normalized() {
            return value14Bit >= CENTER
                    ? (value14Bit - CENTER) / 8191.0
                    : (value14Bit - CENTER) / 8192.0;
        }

        @Override
        public int sameTickPriority() {
            return 4;
        }
    }

    record NoteOnEvent(
            long noteId,
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int channel,
            int bankMsb,
            int bankLsb,
            int program,
            int midiNote,
            int velocity,
            boolean percussion
    ) implements MusicEvent {
        public NoteOnEvent {
            MidiPitch.validate(midiNote);
            if (midiTick < 0 || channel < 0 || channel > 15 || velocity < 1 || velocity > 127) {
                throw new IllegalArgumentException("Invalid note-on event");
            }
        }

        @Override
        public int sameTickPriority() {
            return 6;
        }
    }

    record NoteOffEvent(
            long noteId,
            long midiTick,
            Rational beat,
            Rational micros,
            int trackIndex,
            int channel,
            int midiNote,
            int releaseVelocity,
            boolean causedByPedalRelease
    ) implements MusicEvent {
        public NoteOffEvent {
            MidiPitch.validate(midiNote);
            if (midiTick < 0 || channel < 0 || channel > 15 || releaseVelocity < 0 || releaseVelocity > 127) {
                throw new IllegalArgumentException("Invalid note-off event");
            }
        }

        @Override
        public int sameTickPriority() {
            return 5;
        }
    }
}
