package com.example.midipack.playback;

import com.example.midipack.audio.soundfont.LoadedSoundbank;
import com.example.midipack.audio.soundfont.PresetMetadata;
import com.example.midipack.audio.soundfont.SoundFontManager;
import com.example.midipack.audio.soundfont.SoundbankFormat;
import com.example.midipack.audio.soundfont.SoundbankMetadata;
import com.example.midipack.backends.playsound.ClientPlaysoundBackend;
import com.example.midipack.backends.soundfont.SoundFontPlaybackBackend;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.instruments.mapping.PitchRange;
import com.example.midipack.music.midi.MidiImportOptions;
import com.example.midipack.music.midi.UnifiedMidiParser;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.midi.*;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimelinePlaybackEngineTest {

    private static Score createTwoTrackScore() throws Exception {
        Sequence seq = new Sequence(Sequence.PPQ, 480);
        // 120 BPM => 1 tick = 500,000 / 480 us. 48 ticks = 50 ms.
        Track t0 = seq.createTrack();
        t0.add(msg(0, ShortMessage.PROGRAM_CHANGE, 0, 0, 0));
        t0.add(msg(0, ShortMessage.NOTE_ON, 0, 36, 100));   // C2 (outside vanilla NB range)
        t0.add(msg(48, ShortMessage.NOTE_OFF, 0, 36, 0));
        t0.add(msg(48, ShortMessage.NOTE_ON, 0, 60, 90));   // C4
        t0.add(msg(96, ShortMessage.NOTE_OFF, 0, 60, 0));

        Track t1 = seq.createTrack();
        t1.add(msg(0, ShortMessage.PROGRAM_CHANGE, 0, 40, 0)); // Shares ch 0 on track 1!
        t1.add(msg(0, ShortMessage.NOTE_ON, 0, 84, 110));  // C6 (outside vanilla NB range)
        t1.add(msg(96, ShortMessage.NOTE_OFF, 0, 84, 0));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MidiSystem.write(seq, 1, out);
        return UnifiedMidiParser.parse(out.toByteArray(), "two_track", MidiImportOptions.defaults());
    }

    private static MidiEvent msg(long tick, int cmd, int ch, int d1, int d2) throws Exception {
        ShortMessage sm = new ShortMessage();
        sm.setMessage(cmd, ch, d1, d2);
        return new MidiEvent(sm, tick);
    }

    @Test
    void engineDrivesPlaysoundBackendWithExplicitOutOfRangeCountsAndMuteSolo() throws Exception {
        Score score = createTwoTrackScore();
        List<String> played = Collections.synchronizedList(new ArrayList<>());
        ClientPlaysoundBackend backend = new ClientPlaysoundBackend((sound, vol, pitch) ->
                played.add(sound + "@" + String.format("%.2f", pitch)));

        TimelinePlaybackEngine engine = new TimelinePlaybackEngine(backend);
        try {
            RoutingTable routing = RoutingTable.forScore(score, null, OutOfRangePolicy.OCTAVE_FOLD);
            engine.load(score, routing);
            engine.play();

            long deadline = System.currentTimeMillis() + 3000;
            while (engine.state() != TimelinePlaybackEngine.State.FINISHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(TimelinePlaybackEngine.State.FINISHED, engine.state());
            assertEquals(3, engine.playedNoteCount());
            assertEquals(2, engine.outOfRangeCount()); // C2 and C6 folded into 54..78
            assertEquals(3, played.size());

            // Test solo on Track 1 only
            played.clear();
            routing.setRoute(routing.routeFor(new PartId(1, 0)).withSolo(true));
            engine.load(score, routing);
            engine.play();
            deadline = System.currentTimeMillis() + 3000;
            while (engine.state() != TimelinePlaybackEngine.State.FINISHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, engine.playedNoteCount());
            assertEquals(1, played.size());
        } finally {
            engine.dispose();
        }
    }

    @Test
    void soundFontBackendRetainsFullRangeAndSupportsPauseSeekStop(@TempDir Path tempDir) throws Exception {
        Score score = createTwoTrackScore();
        SoundFontManager manager = new SoundFontManager(tempDir);
        SoundFontPlaybackBackend sfBackend = new SoundFontPlaybackBackend(manager);
        TimelinePlaybackEngine engine = new TimelinePlaybackEngine(sfBackend);
        try {
            assertEquals(PitchRange.FULL_MIDI, sfBackend.capabilities().nativePitchRange());
            assertTrue(sfBackend.capabilities().supportsSustainPedal());
            assertTrue(sfBackend.capabilities().supportsPitchBend());

            RoutingTable routing = RoutingTable.forScore(score, null, OutOfRangePolicy.STRICT);
            engine.load(score, routing);
            engine.play();
            Thread.sleep(25);
            engine.pause();
            assertEquals(TimelinePlaybackEngine.State.PAUSED, engine.state());

            engine.seekMicros(score.totalDurationMicros().roundHalfUp() / 2);
            engine.resume();

            long deadline = System.currentTimeMillis() + 3000;
            while (engine.state() != TimelinePlaybackEngine.State.FINISHED && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(TimelinePlaybackEngine.State.FINISHED, engine.state());
            assertEquals(0, engine.outOfRangeCount());
            engine.stop();
            assertEquals(TimelinePlaybackEngine.State.IDLE, engine.state());
        } finally {
            engine.dispose();
            manager.dispose();
        }
    }
}
