package com.example.midipack.music.midi;

import com.example.midipack.midi.MidiParser;
import com.example.midipack.midi.NoteEvent;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.MusicNote;
import com.example.midipack.music.model.Part;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;
import com.example.midipack.music.timing.Rational;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.midi.*;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UnifiedMidiParserTest {

    private static byte[] toSmfBytes(Sequence seq) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MidiSystem.write(seq, 1, out);
        return out.toByteArray();
    }

    private static MidiEvent metaTempo(long tick, int microsPerQuarter) throws Exception {
        MetaMessage meta = new MetaMessage();
        byte[] data = {
                (byte) ((microsPerQuarter >> 16) & 0xFF),
                (byte) ((microsPerQuarter >> 8) & 0xFF),
                (byte) (microsPerQuarter & 0xFF)
        };
        meta.setMessage(0x51, data, 3);
        return new MidiEvent(meta, tick);
    }

    private static MidiEvent metaTimeSig(long tick, int num, int denPow) throws Exception {
        MetaMessage meta = new MetaMessage();
        meta.setMessage(0x58, new byte[]{(byte) num, (byte) denPow, 24, 8}, 4);
        return new MidiEvent(meta, tick);
    }

    private static MidiEvent metaTrackName(long tick, String name) throws Exception {
        MetaMessage meta = new MetaMessage();
        byte[] bytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        meta.setMessage(0x03, bytes, bytes.length);
        return new MidiEvent(meta, tick);
    }

    private static MidiEvent shortMsg(long tick, int cmd, int ch, int d1, int d2) throws Exception {
        ShortMessage msg = new ShortMessage();
        msg.setMessage(cmd, ch, d1, d2);
        return new MidiEvent(msg, tick);
    }

    @Test
    void parsesMultiTrackChordsRepeatedNotesTempoAndTimeSignature() throws Exception {
        Sequence seq = new Sequence(Sequence.PPQ, 480);
        Track t0 = seq.createTrack();
        t0.add(metaTrackName(0, "Conductor & Piano"));
        t0.add(metaTempo(0, 500_000)); // 120 BPM
        t0.add(metaTimeSig(0, 3, 2)); // 3/4
        t0.add(metaTempo(960, 250_000)); // 240 BPM at beat 2
        t0.add(shortMsg(0, ShortMessage.PROGRAM_CHANGE, 0, 0, 0));
        // C major chord at tick 0 (C4, E4, G4) ending at tick 480
        t0.add(shortMsg(0, ShortMessage.NOTE_ON, 0, 60, 100));
        t0.add(shortMsg(0, ShortMessage.NOTE_ON, 0, 64, 95));
        t0.add(shortMsg(0, ShortMessage.NOTE_ON, 0, 67, 90));
        t0.add(shortMsg(480, ShortMessage.NOTE_OFF, 0, 60, 0));
        t0.add(shortMsg(480, ShortMessage.NOTE_OFF, 0, 64, 0));
        t0.add(shortMsg(480, ShortMessage.NOTE_OFF, 0, 67, 0));
        // Repeated C4 immediately at tick 480..960
        t0.add(shortMsg(480, ShortMessage.NOTE_ON, 0, 60, 80));
        t0.add(shortMsg(960, ShortMessage.NOTE_ON, 0, 60, 0)); // NoteOn vel=0 as NoteOff

        Track t1 = seq.createTrack();
        t1.add(metaTrackName(0, "Strings"));
        t1.add(shortMsg(0, ShortMessage.PROGRAM_CHANGE, 1, 40, 0)); // Violin
        t1.add(shortMsg(960, ShortMessage.NOTE_ON, 1, 84, 110)); // C6 (outside vanilla NB range)
        t1.add(shortMsg(1440, ShortMessage.NOTE_OFF, 1, 84, 0));

        Score score = UnifiedMidiParser.parse(toSmfBytes(seq), "test_multi", MidiImportOptions.defaults());

        assertEquals(480, score.ppq());
        assertEquals(2, score.parts().size());
        assertEquals(5, score.notes().size());
        assertEquals(3, score.chordGroups().get(0L).size());
        assertEquals(3, score.timeSignatures().get(0).numerator());
        assertEquals(4, score.timeSignatures().get(0).denominator());

        // Track 1 note starts at tick 960 (1,000,000 us) and lasts 480 ticks at 240 BPM (+250,000 us).
        Part strings = score.part(new PartId(1, 1)).orElseThrow();
        assertEquals("Strings", strings.trackName());
        assertEquals(40, strings.initialProgram());
        MusicNote highC = strings.notes().get(0);
        assertEquals(84, highC.midiNote());
        assertEquals(110, highC.velocity());
        assertEquals(Rational.of(1_000_000), highC.startMicros());
        assertEquals(Rational.of(250_000), highC.audibleDurationMicros());
    }

    @Test
    void preservesSustainPedalControlChangePitchBendBankProgramAndPercussion() throws Exception {
        Sequence seq = new Sequence(Sequence.PPQ, 960);
        Track pianoTrack = seq.createTrack();
        pianoTrack.add(shortMsg(0, ShortMessage.CONTROL_CHANGE, 0, 0, 2));   // Bank MSB 2
        pianoTrack.add(shortMsg(0, ShortMessage.CONTROL_CHANGE, 0, 32, 5));  // Bank LSB 5
        pianoTrack.add(shortMsg(0, ShortMessage.PROGRAM_CHANGE, 0, 1, 0));   // Bright Piano
        pianoTrack.add(shortMsg(0, ShortMessage.CONTROL_CHANGE, 0, 64, 127)); // Sustain down
        pianoTrack.add(shortMsg(0, ShortMessage.PITCH_BEND, 0, 0, 96));      // Bend up
        pianoTrack.add(shortMsg(0, ShortMessage.NOTE_ON, 0, 60, 77));
        pianoTrack.add(shortMsg(480, ShortMessage.NOTE_OFF, 0, 60, 64));     // Key released at 480
        pianoTrack.add(shortMsg(1920, ShortMessage.CONTROL_CHANGE, 0, 64, 0)); // Sustain up at 1920

        Track drumTrack = seq.createTrack();
        drumTrack.add(shortMsg(0, ShortMessage.NOTE_ON, 9, 36, 127)); // Bass drum on ch 10
        drumTrack.add(shortMsg(240, ShortMessage.NOTE_OFF, 9, 36, 0));

        Score score = UnifiedMidiParser.parse(toSmfBytes(seq), "expr", MidiImportOptions.defaults());
        Part piano = score.part(new PartId(0, 0)).orElseThrow();
        MusicNote sustained = piano.notes().get(0);

        assertEquals(2, sustained.bankMsb());
        assertEquals(5, sustained.bankLsb());
        assertEquals(1, sustained.program());
        assertEquals(77, sustained.velocity());
        assertEquals(64, sustained.releaseVelocity());
        assertEquals(480L, sustained.keyEndTick());
        assertEquals(1920L, sustained.audibleEndTick());
        assertTrue(sustained.wasExtendedBySustain());
        assertEquals(1, piano.pitchBends().size());
        assertTrue(piano.pitchBends().get(0).normalized() > 0.4);

        // Timeline still retains authentic key-off at 480 + CC64 events for SoundFont backend.
        long keyOffCount = score.timelineEvents().stream()
                .filter(e -> e instanceof MusicEvent.NoteOffEvent off && off.channel() == 0 && off.midiTick() == 480L)
                .count();
        assertEquals(1, keyOffCount);

        Part drums = score.part(new PartId(1, 9)).orElseThrow();
        assertTrue(drums.id().isPercussion());
        assertTrue(drums.notes().get(0).percussion());
        assertEquals(36, drums.notes().get(0).midiNote());
    }

    @Test
    void preservesFull0To127PitchRangeAndIsolatesTracksSharingChannel(@TempDir Path tempDir) throws Exception {
        int[] testPitches = {0, 12, 24, 36, 48, 60, 72, 84, 96, 108, 120, 127};
        Sequence seq = new Sequence(Sequence.PPQ, 480);

        Track t0 = seq.createTrack();
        Track t1 = seq.createTrack();
        // Both tracks share channel 0 and pitch 60 with overlapping durations.
        t0.add(shortMsg(0, ShortMessage.NOTE_ON, 0, 60, 100));
        t0.add(shortMsg(960, ShortMessage.NOTE_OFF, 0, 60, 0));
        t1.add(shortMsg(240, ShortMessage.NOTE_ON, 0, 60, 90));
        t1.add(shortMsg(480, ShortMessage.NOTE_OFF, 0, 60, 0));

        long cursor = 1000;
        for (int p : testPitches) {
            t0.add(shortMsg(cursor, ShortMessage.NOTE_ON, 1, p, 85));
            t0.add(shortMsg(cursor + 240, ShortMessage.NOTE_OFF, 1, p, 0));
            cursor += 240;
        }

        Path midFile = tempDir.resolve("full_range.mid");
        Files.write(midFile, toSmfBytes(seq));

        Score score = UnifiedMidiParser.parse(midFile);
        assertEquals(0, score.minMidiNote());
        assertEquals(127, score.maxMidiNote());

        Part p0 = score.part(new PartId(0, 0)).orElseThrow();
        Part p1 = score.part(new PartId(1, 0)).orElseThrow();
        assertEquals(960L, p0.notes().get(0).keyEndTick());
        assertEquals(240L, p1.notes().get(0).startTick());
        assertEquals(480L, p1.notes().get(0).keyEndTick());

        // Legacy MidiParser facade stays compatible for datapack generator.
        List<NoteEvent> legacy = MidiParser.parse(midFile.toFile());
        assertEquals(2 + testPitches.length, legacy.size());
    }

    @Test
    void rejectsSmpteTiming() throws Exception {
        Sequence smpte = new Sequence(Sequence.SMPTE_24, 40);
        smpte.createTrack().add(shortMsg(0, ShortMessage.NOTE_ON, 0, 60, 100));
        assertThrows(IllegalArgumentException.class, () ->
                UnifiedMidiParser.parseSequence(smpte, "smpte", 1, MidiImportOptions.defaults()));
    }
}
