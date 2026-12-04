package com.example.midipack.music.model;

import java.util.Set;

/** Metadata for a raw SMF track. */
public record TrackInfo(
        int trackIndex,
        String name,
        Set<Integer> channels,
        int noteCount
) {
    public TrackInfo {
        if (trackIndex < 0) throw new IllegalArgumentException("trackIndex must be >= 0");
        name = name == null ? "" : name;
        channels = Set.copyOf(channels);
        if (noteCount < 0) throw new IllegalArgumentException("noteCount must be >= 0");
    }
}
