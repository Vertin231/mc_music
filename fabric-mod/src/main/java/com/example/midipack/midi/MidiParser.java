package com.example.midipack.midi;

import com.example.midipack.music.midi.MidiImportOptions;
import com.example.midipack.music.midi.UnifiedMidiParser;
import com.example.midipack.music.model.MusicNote;
import com.example.midipack.music.model.Score;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compatibility facade preserving {@link #parse(File)} for legacy datapack callers
 * while delegating MIDI parsing and exact timing resolution to {@link UnifiedMidiParser}.
 */
public final class MidiParser {
    private static final int MAX_NOTE_EVENTS = 25_000;
    private static final int MAX_GAME_TICK = 2_000_000;

    private MidiParser() {}

    public static List<NoteEvent> parse(File file) throws Exception {
        Score score = UnifiedMidiParser.parse(file.toPath(), MidiImportOptions.forDatapackCompatibility());
        return toLegacyEvents(score);
    }

    public static List<NoteEvent> toLegacyEvents(Score score) {
        List<NoteEvent> events = new ArrayList<>(score.notes().size());
        for (MusicNote note : score.notes()) {
            int startTick = note.startGameTick();
            if (startTick > MAX_GAME_TICK) {
                throw new IllegalArgumentException("MIDI 时长超过限制（约 27.7 小时）。");
            }
            int durationTicks = note.audibleDurationGameTicks();
            events.add(new NoteEvent(
                    startTick,
                    durationTicks,
                    note.trackIndex(),
                    note.channel(),
                    note.program(),
                    note.midiNote(),
                    note.velocity()
            ));
        }
        events.sort(Comparator.comparingInt(NoteEvent::mcTick)
                .thenComparingInt(NoteEvent::track)
                .thenComparingInt(NoteEvent::channel)
                .thenComparingInt(NoteEvent::midiNote));
        if (events.size() > MAX_NOTE_EVENTS) {
            throw new IllegalArgumentException("音符事件过多；最多支持 " + MAX_NOTE_EVENTS + " 个。");
        }
        return List.copyOf(events);
    }
}
