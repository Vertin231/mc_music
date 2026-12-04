package com.example.midipack.music.model;

/**
 * Identifies a musical part by its source MIDI track index and MIDI channel (0..15).
 * Keeps Track and Channel distinct while providing deterministic ordering.
 */
public record PartId(int trackIndex, int channel) implements Comparable<PartId> {
    public PartId {
        if (trackIndex < 0) throw new IllegalArgumentException("trackIndex must be >= 0");
        if (channel < 0 || channel > 15) throw new IllegalArgumentException("channel must be in 0..15");
    }

    public boolean isPercussion() {
        return channel == 9;
    }

    @Override
    public int compareTo(PartId other) {
        int byTrack = Integer.compare(trackIndex, other.trackIndex);
        return byTrack != 0 ? byTrack : Integer.compare(channel, other.channel);
    }

    @Override
    public String toString() {
        return "Track " + trackIndex + " / Ch " + (channel + 1) + (isPercussion() ? " (Drums)" : "");
    }
}
