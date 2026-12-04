package com.example.midipack.music.model;

import java.util.*;

/**
 * Musical part representing a distinct (Track, Channel) voice/instrument stream.
 */
public record Part(
        PartId id,
        String trackName,
        int initialBankMsb,
        int initialBankLsb,
        int initialProgram,
        List<MusicNote> notes,
        List<MusicEvent.ProgramChangeEvent> programChanges,
        List<MusicEvent.ControlChangeEvent> controlChanges,
        List<MusicEvent.PitchBendEvent> pitchBends
) {
    public Part {
        Objects.requireNonNull(id, "id");
        trackName = trackName == null ? "" : trackName;
        notes = List.copyOf(notes);
        programChanges = List.copyOf(programChanges);
        controlChanges = List.copyOf(controlChanges);
        pitchBends = List.copyOf(pitchBends);
    }

    public int minMidiNote() {
        return notes.stream().mapToInt(MusicNote::midiNote).min().orElse(-1);
    }

    public int maxMidiNote() {
        return notes.stream().mapToInt(MusicNote::midiNote).max().orElse(-1);
    }

    /** Groups simultaneous note attacks in this part by exact MIDI tick. */
    public NavigableMap<Long, List<MusicNote>> chordGroups() {
        NavigableMap<Long, List<MusicNote>> groups = new TreeMap<>();
        for (MusicNote note : notes) {
            groups.computeIfAbsent(note.startTick(), ignored -> new ArrayList<>()).add(note);
        }
        return groups;
    }
}
