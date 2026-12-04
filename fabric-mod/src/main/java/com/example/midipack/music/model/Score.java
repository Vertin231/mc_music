package com.example.midipack.music.model;

import com.example.midipack.music.timing.Rational;
import com.example.midipack.music.timing.TempoMap;

import java.util.*;

/**
 * Unified immutable representation of an imported MIDI musical score.
 * Shared across all playback engines, datapack generators, and future UI visualizations.
 */
public record Score(
        String title,
        int ppq,
        int midiFormat,
        long totalMidiTicks,
        Rational totalBeats,
        Rational totalDurationMicros,
        TempoMap tempoMap,
        List<MusicEvent.TimeSignatureChange> timeSignatures,
        List<TrackInfo> tracks,
        List<Part> parts,
        List<MusicNote> notes,
        List<MusicEvent> timelineEvents,
        List<String> warnings
) {
    public Score {
        title = title == null ? "" : title;
        if (ppq <= 0) throw new IllegalArgumentException("ppq must be positive");
        Objects.requireNonNull(tempoMap, "tempoMap");
        timeSignatures = List.copyOf(timeSignatures);
        tracks = List.copyOf(tracks);
        parts = List.copyOf(parts);
        notes = List.copyOf(notes);
        timelineEvents = List.copyOf(timelineEvents);
        warnings = List.copyOf(warnings);
    }

    public Optional<Part> part(PartId id) {
        for (Part p : parts) {
            if (p.id().equals(id)) return Optional.of(p);
        }
        return Optional.empty();
    }

    /** Groups all simultaneous note attacks across the entire score by exact MIDI tick. */
    public NavigableMap<Long, List<MusicNote>> chordGroups() {
        NavigableMap<Long, List<MusicNote>> groups = new TreeMap<>();
        for (MusicNote note : notes) {
            groups.computeIfAbsent(note.startTick(), ignored -> new ArrayList<>()).add(note);
        }
        return groups;
    }

    public int minMidiNote() {
        return notes.stream().mapToInt(MusicNote::midiNote).min().orElse(-1);
    }

    public int maxMidiNote() {
        return notes.stream().mapToInt(MusicNote::midiNote).max().orElse(-1);
    }

    public double totalDurationSeconds() {
        return totalDurationMicros.toDouble() / 1_000_000.0;
    }
}
