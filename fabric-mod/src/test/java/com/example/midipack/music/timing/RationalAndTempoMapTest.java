package com.example.midipack.music.timing;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RationalAndTempoMapTest {

    @Test
    void rationalArithmeticAndExactPpq() {
        Rational third = Rational.of(1, 3);
        Rational sixth = Rational.of(1, 6);
        assertEquals(Rational.of(1, 2), third.add(sixth));
        assertEquals(320L, third.toExactUnits(960));
        assertThrows(ArithmeticException.class, () -> Rational.of(1, 7).toExactUnits(960));
        assertEquals(1L, Rational.of(1, 2).roundHalfUp());
        assertEquals(2L, Rational.of(3, 2).roundHalfUp());
        assertEquals(-1L, Rational.of(-1, 2).roundHalfUp());
    }

    @Test
    void tempoMapComputesExactMicrosecondsAcrossTempoChanges() {
        // PPQ = 480.
        // Beat 0..2 at 120 BPM (500,000 us/beat) -> 1,000,000 us.
        // At tick 960 (beat 2): tempo changes to 60 BPM (1,000,000 us/beat).
        // Beat 2..3 (tick 960..1440) -> +1,000,000 us = 2,000,000 us total.
        TempoMap map = TempoMap.fromRawPoints(480, List.of(
                new TempoMap.RawTempoPoint(0, 0, 500_000),
                new TempoMap.RawTempoPoint(960, 0, 1_000_000)
        ));

        assertEquals(Rational.ZERO, map.microsAtTick(0));
        assertEquals(Rational.of(500_000), map.microsAtTick(480));
        assertEquals(Rational.of(1_000_000), map.microsAtTick(960));
        assertEquals(Rational.of(2_000_000), map.microsAtTick(1440));
        assertEquals(20, map.tickToGameTick(960));
        assertEquals(40, map.tickToGameTick(1440));
    }

    @Test
    void tempoMapHasZeroCumulativeDriftWithTripletPpq() {
        // PPQ = 480, 140 BPM => microsPerQuarter = 428,571 (non-terminating decimal in seconds per tick)
        int tempo = 428_571;
        TempoMap map = TempoMap.fromRawPoints(480, List.of(
                new TempoMap.RawTempoPoint(0, 0, tempo)
        ));
        // 4800 ticks = exactly 10 quarter notes -> exactly 10 * 428,571 us.
        assertEquals(Rational.of(4_285_710), map.microsAtTick(4800));
    }
}
