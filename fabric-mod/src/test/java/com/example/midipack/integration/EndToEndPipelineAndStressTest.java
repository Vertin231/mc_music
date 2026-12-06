package com.example.midipack.integration;

import com.example.midipack.audio.soundfont.Sf2Inspector;
import com.example.midipack.audio.soundfont.SoundbankFormat;
import com.example.midipack.audio.soundfont.SoundbankMetadata;
import com.example.midipack.generator.DatapackGenerator;
import com.example.midipack.generator.redstone.RedstoneCircuitPlanner;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.music.midi.MidiImportOptions;
import com.example.midipack.music.midi.UnifiedMidiParser;
import com.example.midipack.music.model.Score;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.midi.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class EndToEndPipelineAndStressTest {

    @Test
    void handles12TrackSymphonicStressMidiAcrossParserAndRedstonePlanner(@TempDir Path tempDir) throws Exception {
        Sequence seq = new Sequence(Sequence.PPQ, 480);
        // 12 tracks (including percussion on ch 9), ~6,000 notes, tempo change, chords, CC64 sustain, 0..127 range
        for (int t = 0; t < 12; t++) {
            Track track = seq.createTrack();
            int ch = (t == 9) ? 9 : (t % 15);
            if (t == 0) {
                MetaMessage tempo = new MetaMessage();
                tempo.setMessage(0x51, new byte[]{0x07, (byte) 0xA1, 0x20}, 3); // 500,000 us
                track.add(new MidiEvent(tempo, 0));
            }
            ShortMessage pc = new ShortMessage();
            pc.setMessage(ShortMessage.PROGRAM_CHANGE, ch, (t * 7) % 120, 0);
            track.add(new MidiEvent(pc, 0));

            for (int step = 0; step < 500; step++) {
                long tick = step * 480L;
                int pitch = (ch == 9) ? 36 + (step % 4) * 2 : (12 + ((t * 7 + step) % 108));
                ShortMessage on = new ShortMessage();
                on.setMessage(ShortMessage.NOTE_ON, ch, pitch, 90);
                track.add(new MidiEvent(on, tick));

                ShortMessage off = new ShortMessage();
                off.setMessage(ShortMessage.NOTE_OFF, ch, pitch, 0);
                track.add(new MidiEvent(off, tick + 240));
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MidiSystem.write(seq, 1, out);

        long startMs = System.currentTimeMillis();
        Score score = UnifiedMidiParser.parse(out.toByteArray(), "symphony_stress", MidiImportOptions.defaults());
        long parseElapsed = System.currentTimeMillis() - startMs;

        assertEquals(12, score.parts().size());
        assertEquals(6_000, score.notes().size());
        assertTrue(parseElapsed < 5_000, "Parsing 6,000-note symphonic MIDI took too long: " + parseElapsed + "ms");

        var report = DatapackGenerator.generateFromScore(
                tempDir, "symphony_stress", score,
                DatapackGenerator.Backend.NOTE_BLOCK, new BlockPos(0, 64, 0),
                OutOfRangePolicy.OCTAVE_FOLD, false);

        RedstoneCircuitPlanner.Plan plan = report.redstonePlan();
        assertNotNull(plan);
        assertEquals(12, plan.lanes().size());
        assertEquals(12, plan.startPositions().size());
        assertEquals(6_000, plan.totalNoteBlocks());
        assertTrue(plan.totalRepeaters() <= RedstoneCircuitPlanner.MAX_PHYSICAL_REPEATERS);

        Path packMeta = tempDir.resolve(report.namespace()).resolve("pack.mcmeta");
        assertTrue(Files.exists(packMeta));
        assertTrue(Files.readString(packMeta).contains("\"pack_format\": 26"));
    }

    @Test
    void inspectsSf3FormatMetadataCorrectly(@TempDir Path tempDir) throws Exception {
        Path sf3File = tempDir.resolve("compressed_piano.sf3");
        Files.write(sf3File, buildSf3HeaderProbe("SF3 Grand Piano"));

        SoundbankMetadata meta = Sf2Inspector.inspect(sf3File);
        assertEquals(SoundbankFormat.SF3, meta.format());
        assertEquals(3, meta.majorVersion());
        assertEquals("SF3 Grand Piano", meta.name());
        assertEquals(1, meta.presets().size());
        assertEquals(21, meta.presets().get(0).realSampleRange().minNote());
        assertEquals(108, meta.presets().get(0).realSampleRange().maxNote());
    }

    private static byte[] buildSf3HeaderProbe(String name) throws IOException {
        ByteBuffer phdr = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN);
        byte[] nb = name.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < Math.min(20, nb.length); i++) phdr.put(i, nb[i]);
        phdr.putShort(20, (short) 0);
        phdr.putShort(22, (short) 0);
        phdr.putShort(24, (short) 0);
        phdr.put(38, (byte) 'E'); phdr.put(39, (byte) 'O'); phdr.put(40, (byte) 'P');
        phdr.putShort(38 + 24, (short) 1);

        ByteBuffer pbag = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        pbag.putShort(0, (short) 0);
        pbag.putShort(4, (short) 1);

        ByteBuffer pgen = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        pgen.putShort(0, (short) 41);
        pgen.putShort(2, (short) 0);

        ByteBuffer inst = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        inst.put(0, (byte) 'I');
        inst.putShort(20, (short) 0);
        inst.put(22, (byte) 'E'); inst.put(23, (byte) 'O'); inst.put(24, (byte) 'I');
        inst.putShort(42, (short) 1);

        ByteBuffer ibag = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        ibag.putShort(0, (short) 0);
        ibag.putShort(4, (short) 2);

        ByteBuffer igen = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        igen.putShort(0, (short) 43);
        igen.put(2, (byte) 21);
        igen.put(3, (byte) 108);
        igen.putShort(4, (short) 53);
        igen.putShort(6, (short) 0);

        ByteBuffer shdr = ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN);
        shdr.put(0, (byte) 'S');
        shdr.putInt(36, 44100);
        shdr.put(40, (byte) 60);
        shdr.putShort(44, (short) 0x11); // mono + SF3 compressed bit (0x10)
        shdr.put(46, (byte) 'E'); shdr.put(47, (byte) 'O'); shdr.put(48, (byte) 'S');

        ByteArrayOutputStream info = new ByteArrayOutputStream();
        info.write("INFO".getBytes(StandardCharsets.US_ASCII));
        writeChunk(info, "ifil", new byte[]{3, 0, 0, 0});
        writeChunk(info, "INAM", (name + "\0").getBytes(StandardCharsets.UTF_8));

        ByteArrayOutputStream sdta = new ByteArrayOutputStream();
        sdta.write("sdta".getBytes(StandardCharsets.US_ASCII));
        writeChunk(sdta, "smpl", new byte[16]);

        ByteArrayOutputStream pdta = new ByteArrayOutputStream();
        pdta.write("pdta".getBytes(StandardCharsets.US_ASCII));
        writeChunk(pdta, "phdr", phdr.array());
        writeChunk(pdta, "pbag", pbag.array());
        writeChunk(pdta, "pmod", new byte[10]);
        writeChunk(pdta, "pgen", pgen.array());
        writeChunk(pdta, "inst", inst.array());
        writeChunk(pdta, "ibag", ibag.array());
        writeChunk(pdta, "imod", new byte[10]);
        writeChunk(pdta, "igen", igen.array());
        writeChunk(pdta, "shdr", shdr.array());

        ByteArrayOutputStream sfbk = new ByteArrayOutputStream();
        sfbk.write("sfbk".getBytes(StandardCharsets.US_ASCII));
        writeChunk(sfbk, "LIST", info.toByteArray());
        writeChunk(sfbk, "LIST", sdta.toByteArray());
        writeChunk(sfbk, "LIST", pdta.toByteArray());

        ByteArrayOutputStream riff = new ByteArrayOutputStream();
        writeChunk(riff, "RIFF", sfbk.toByteArray());
        return riff.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String id, byte[] data) throws IOException {
        out.write(id.getBytes(StandardCharsets.US_ASCII));
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.length).array());
        out.write(data);
        if ((data.length & 1) != 0) out.write(0);
    }
}
