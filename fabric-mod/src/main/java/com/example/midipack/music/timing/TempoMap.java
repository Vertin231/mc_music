package com.example.midipack.music.timing;

import java.util.*;

/**
 * Piecewise-linear exact rational mapping between MIDI PPQ ticks, quarter-note beats,
 * real microseconds, and 20 Hz Minecraft game ticks.
 */
public final class TempoMap {
    public static final int DEFAULT_MICROS_PER_QUARTER = 500_000; // 120 BPM
    public static final int BRIDGE_PPQ = 960;
    public static final int MINECRAFT_TPS = 20;
    public static final long MICROS_PER_GAME_TICK = 50_000L;

    public record Segment(
            long startTick,
            Rational startBeat,
            Rational startMicros,
            int microsPerQuarter
    ) {
        public double bpm() {
            return 60_000_000.0 / microsPerQuarter;
        }
    }

    public record RawTempoPoint(long midiTick, int trackIndex, int microsPerQuarter) {}

    private final int ppq;
    private final List<Segment> segments;

    private TempoMap(int ppq, List<Segment> segments) {
        this.ppq = ppq;
        this.segments = List.copyOf(segments);
    }

    public static TempoMap fromRawPoints(int ppq, List<RawTempoPoint> rawPoints) {
        if (ppq <= 0) throw new IllegalArgumentException("ppq must be positive");
        List<RawTempoPoint> sorted = new ArrayList<>(rawPoints);
        sorted.sort(Comparator.comparingLong(RawTempoPoint::midiTick).thenComparingInt(RawTempoPoint::trackIndex));

        // Collapse multiple tempo events at the exact same tick (latest wins per SMF convention).
        TreeMap<Long, Integer> byTick = new TreeMap<>();
        for (RawTempoPoint point : sorted) {
            if (point.midiTick() < 0 || point.microsPerQuarter() <= 0) {
                throw new IllegalArgumentException("Invalid tempo point: " + point);
            }
            byTick.put(point.midiTick(), point.microsPerQuarter());
        }

        List<Segment> segs = new ArrayList<>();
        long currentTick = 0;
        Rational currentMicros = Rational.ZERO;
        int currentTempo = byTick.getOrDefault(0L, DEFAULT_MICROS_PER_QUARTER);
        segs.add(new Segment(0L, Rational.ZERO, Rational.ZERO, currentTempo));

        for (Map.Entry<Long, Integer> entry : byTick.entrySet()) {
            long tick = entry.getKey();
            if (tick == 0L) continue;
            long deltaTicks = tick - currentTick;
            Rational deltaMicros = Rational.of(deltaTicks, ppq).mul(currentTempo);
            currentMicros = currentMicros.add(deltaMicros);
            currentTick = tick;
            currentTempo = entry.getValue();
            segs.add(new Segment(tick, Rational.of(tick, ppq), currentMicros, currentTempo));
        }

        return new TempoMap(ppq, segs);
    }

    public int ppq() {
        return ppq;
    }

    public List<Segment> segments() {
        return segments;
    }

    public Rational beatAtTick(long midiTick) {
        if (midiTick < 0) throw new IllegalArgumentException("midiTick must be non-negative");
        return Rational.of(midiTick, ppq);
    }

    public Segment segmentAtTick(long midiTick) {
        if (midiTick < 0) throw new IllegalArgumentException("midiTick must be non-negative");
        int lo = 0;
        int hi = segments.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long segTick = segments.get(mid).startTick();
            if (segTick <= midiTick) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return segments.get(Math.max(0, hi));
    }

    public Rational microsAtTick(long midiTick) {
        Segment seg = segmentAtTick(midiTick);
        long deltaTicks = midiTick - seg.startTick();
        if (deltaTicks == 0) return seg.startMicros();
        return seg.startMicros().add(Rational.of(deltaTicks, ppq).mul(seg.microsPerQuarter()));
    }

    public Rational microsAtBeat(Rational beat) {
        if (beat.signum() < 0) throw new IllegalArgumentException("beat must be non-negative");
        Segment seg = segments.get(0);
        for (int i = segments.size() - 1; i >= 0; i--) {
            if (segments.get(i).startBeat().compareTo(beat) <= 0) {
                seg = segments.get(i);
                break;
            }
        }
        Rational deltaBeats = beat.sub(seg.startBeat());
        return seg.startMicros().add(deltaBeats.mul(seg.microsPerQuarter()));
    }

    /** Converts exact microseconds to nearest 20 Hz Minecraft game tick (rounded once at boundary). */
    public static int microsToGameTick(Rational micros) {
        long tick = micros.div(MICROS_PER_GAME_TICK).roundHalfUp();
        if (tick < 0 || tick > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Game tick out of range: " + tick);
        }
        return (int) tick;
    }

    public int tickToGameTick(long midiTick) {
        return microsToGameTick(microsAtTick(midiTick));
    }
}
