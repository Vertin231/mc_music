package com.example.midipack.audio.soundfont;

import com.example.midipack.instruments.mapping.PitchRange;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.midi.MidiUnavailableException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SoundFontInfrastructureTest {

    @Test
    void inspectsAndLoadsMultipleSf2BanksSimultaneously(@TempDir Path tempDir) throws Exception {
        Path pianoDir = Files.createDirectories(tempDir.resolve("piano"));
        Path stringsDir = Files.createDirectories(tempDir.resolve("strings"));
        Path pianoSf2 = pianoDir.resolve("concert_piano.sf2");
        Path stringsSf2 = stringsDir.resolve("solo_violin.sf2");
        Path corruptSf2 = tempDir.resolve("broken.sf2");

        Files.write(pianoSf2, buildMinimalSf2("Concert Piano", "Test Author", "CC0", 0, 0, 36, 84));
        Files.write(stringsSf2, buildMinimalSf2("Solo Violin", "Test Author", "MIT", 0, 40, 55, 100));
        Files.writeString(corruptSf2, "NOT_A_RIFF_SF2");

        SoundFontManager manager = new SoundFontManager(tempDir);
        try {
            List<SoundFontManager.CatalogEntry> entries = manager.scan();
            assertEquals(3, entries.size());

            SoundFontManager.CatalogEntry pianoEntry = manager.getCatalogEntry("piano/concert_piano.sf2").orElseThrow();
            assertEquals(SoundbankFormat.SF2, pianoEntry.format());
            assertEquals(SoundFontManager.LoadState.DISCOVERED, pianoEntry.state());
            assertEquals("Concert Piano", pianoEntry.displayName());
            PresetMetadata pianoPreset = pianoEntry.metadata().presets().get(0);
            assertEquals(new PitchRange(36, 84), pianoPreset.realSampleRange());
            assertEquals(PitchRange.FULL_MIDI, pianoPreset.playableRange());
            assertTrue(pianoPreset.hasVelocityLayers());

            SoundFontManager.CatalogEntry brokenEntry = manager.getCatalogEntry("broken.sf2").orElseThrow();
            assertEquals(SoundFontManager.LoadState.ERROR, brokenEntry.state());
            assertNotNull(brokenEntry.errorMessage());

            // Load BOTH soundfonts concurrently without bank/program collision
            LoadedSoundbank loadedPiano;
            LoadedSoundbank loadedStrings;
            try {
                loadedPiano = manager.loadAsync("piano/concert_piano.sf2").get();
                loadedStrings = manager.loadAsync("strings/solo_violin.sf2").get();
            } catch (Exception e) {
                Throwable cause = e;
                while (cause != null) {
                    if (cause instanceof MidiUnavailableException) {
                        Assumptions.assumeTrue(false,
                                "Skipping live Gervill synth check: no audio device in headless environment (" + cause.getMessage() + ")");
                        return;
                    }
                    cause = cause.getCause();
                }
                throw e;
            }
            assertTrue(loadedPiano.isOpen());
            assertTrue(loadedStrings.isOpen());
            assertEquals(2, manager.listLoaded().size());

            // Exercise polyphony across wide pitch range 0..127, sustain, pitch bend, and stopAll
            loadedPiano.selectPreset(0, 0, 0, 0);
            loadedStrings.selectPreset(0, 0, 0, 40);
            loadedPiano.controlChange(0, 64, 127);
            for (int pitch : new int[]{12, 36, 60, 64, 67, 84, 108, 120}) {
                loadedPiano.noteOn(0, pitch, 100);
            }
            loadedStrings.noteOn(0, 72, 95);
            loadedStrings.pitchBend(0, 10000);
            loadedPiano.controlChange(0, 64, 0);
            manager.stopAllNotes();

            // Switching / unloading
            manager.unload("piano/concert_piano.sf2");
            assertFalse(loadedPiano.isOpen());
            assertTrue(loadedStrings.isOpen());
        } finally {
            manager.dispose();
        }
    }

    @Test
    void parsesAndLoadsSfzWithWavSamples(@TempDir Path tempDir) throws Exception {
        Path samplesDir = Files.createDirectories(tempDir.resolve("samples"));
        Path wavPath = samplesDir.resolve("c4.wav");
        Files.write(wavPath, buildMonoSineWav(44100, 4410, 261.63));

        Path sfzPath = tempDir.resolve("sine_piano.sfz");
        Files.writeString(sfzPath, """
                // Minimal SFZ test instrument
                <control>
                default_path=samples/
                <global>
                ampeg_release=0.2
                <group>
                loop_mode=no_loop
                <region>
                sample=c4.wav
                lokey=c2
                hikey=c7
                pitch_keycenter=c4
                lovel=1
                hivel=127
                """);

        SfzSoundbank parsed = SfzSoundbank.parse(sfzPath);
        assertEquals(1, parsed.regions().size());
        assertEquals(36, parsed.regions().get(0).loKey()); // C2
        assertEquals(96, parsed.regions().get(0).hiKey()); // C7
        assertEquals(60, parsed.regions().get(0).pitchKeyCenter()); // C4

        SoundFontManager manager = new SoundFontManager(tempDir);
        try {
            manager.scan();
            LoadedSoundbank sfzBank = manager.loadBlocking("sine_piano.sfz");
            assertTrue(sfzBank.isOpen());
            assertEquals(SoundbankFormat.SFZ, sfzBank.metadata().format());
            sfzBank.controlChange(0, 64, 127);
            sfzBank.noteOn(0, 60, 100);
            sfzBank.noteOn(0, 72, 80);
            sfzBank.noteOff(0, 60);
            sfzBank.controlChange(0, 64, 0);
            sfzBank.stopAll();
        } finally {
            manager.dispose();
        }
    }

    private static byte[] buildMonoSineWav(int sampleRate, int frameCount, double freqHz) throws IOException {
        int dataBytes = frameCount * 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + dataBytes);
        ByteBuffer hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        hdr.putInt(36 + dataBytes);
        hdr.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        hdr.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        hdr.putInt(16);
        hdr.putShort((short) 1); // PCM
        hdr.putShort((short) 1); // mono
        hdr.putInt(sampleRate);
        hdr.putInt(sampleRate * 2);
        hdr.putShort((short) 2);
        hdr.putShort((short) 16);
        hdr.put("data".getBytes(StandardCharsets.US_ASCII));
        hdr.putInt(dataBytes);
        out.write(hdr.array());

        ByteBuffer pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frameCount; i++) {
            short s = (short) (Math.sin(2.0 * Math.PI * freqHz * i / sampleRate) * 12000.0);
            pcm.putShort(s);
        }
        out.write(pcm.array());
        return out.toByteArray();
    }

    /** Constructs a spec-compliant SF2 2.01 byte array loadable by Gervill and Sf2Inspector. */
    private static byte[] buildMinimalSf2(String bankName, String author, String copyright,
                                          int bank, int program, int loKey, int hiKey) throws IOException {
        int sampleFrames = 4410;
        byte[] smpl = new byte[(sampleFrames + 46) * 2];
        ByteBuffer smplBuf = ByteBuffer.wrap(smpl).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < sampleFrames; i++) {
            smplBuf.putShort((short) (Math.sin(2.0 * Math.PI * 261.63 * i / 44100.0) * 16000.0));
        }

        // phdr: 2 records (preset + EOP) * 38 bytes
        ByteBuffer phdr = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN);
        putFixedStr(phdr, 0, 20, bankName);
        phdr.putShort(20, (short) program);
        phdr.putShort(22, (short) bank);
        phdr.putShort(24, (short) 0);
        putFixedStr(phdr, 38, 20, "EOP");
        phdr.putShort(38 + 24, (short) 1);

        // pbag: 2 records * 4 bytes
        ByteBuffer pbag = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        pbag.putShort(0, (short) 0);
        pbag.putShort(4, (short) 1);

        // pmod: 1 terminal record * 10 bytes
        byte[] pmod = new byte[10];

        // pgen: 2 records (instrument=0 + terminal) * 4 bytes
        ByteBuffer pgen = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        pgen.putShort(0, (short) 41); // instrument
        pgen.putShort(2, (short) 0);

        // inst: 2 records * 22 bytes
        ByteBuffer inst = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        putFixedStr(inst, 0, 20, "Inst0");
        inst.putShort(20, (short) 0);
        putFixedStr(inst, 22, 20, "EOI");
        inst.putShort(22 + 20, (short) 1);

        // ibag: 2 records * 4 bytes
        ByteBuffer ibag = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        ibag.putShort(0, (short) 0);
        ibag.putShort(4, (short) 3);

        // imod: 1 terminal record * 10 bytes
        byte[] imod = new byte[10];

        // igen: keyRange(43), velRange(44, 1..127), sampleID(53), terminal = 4 * 4 bytes
        ByteBuffer igen = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        igen.putShort(0, (short) 43);
        igen.put(2, (byte) loKey);
        igen.put(3, (byte) hiKey);
        igen.putShort(4, (short) 44);
        igen.put(6, (byte) 1);
        igen.put(7, (byte) 127);
        igen.putShort(8, (short) 53);
        igen.putShort(10, (short) 0);

        // shdr: 2 records * 46 bytes
        ByteBuffer shdr = ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN);
        putFixedStr(shdr, 0, 20, "SineC4");
        shdr.putInt(20, 0);
        shdr.putInt(24, sampleFrames);
        shdr.putInt(28, 100);
        shdr.putInt(32, 4000);
        shdr.putInt(36, 44100);
        shdr.put(40, (byte) 60);
        shdr.put(41, (byte) 0);
        shdr.putShort(42, (short) 0);
        shdr.putShort(44, (short) 1); // monoSample
        putFixedStr(shdr, 46, 20, "EOS");

        ByteArrayOutputStream info = new ByteArrayOutputStream();
        info.write("INFO".getBytes(StandardCharsets.US_ASCII));
        writeChunk(info, "ifil", new byte[]{2, 0, 1, 0});
        writeChunk(info, "isng", "EMU8000\0".getBytes(StandardCharsets.US_ASCII));
        writeChunk(info, "INAM", (bankName + "\0").getBytes(StandardCharsets.UTF_8));
        writeChunk(info, "IENG", (author + "\0").getBytes(StandardCharsets.UTF_8));
        writeChunk(info, "ICOP", (copyright + "\0").getBytes(StandardCharsets.UTF_8));

        ByteArrayOutputStream sdta = new ByteArrayOutputStream();
        sdta.write("sdta".getBytes(StandardCharsets.US_ASCII));
        writeChunk(sdta, "smpl", smpl);

        ByteArrayOutputStream pdta = new ByteArrayOutputStream();
        pdta.write("pdta".getBytes(StandardCharsets.US_ASCII));
        writeChunk(pdta, "phdr", phdr.array());
        writeChunk(pdta, "pbag", pbag.array());
        writeChunk(pdta, "pmod", pmod);
        writeChunk(pdta, "pgen", pgen.array());
        writeChunk(pdta, "inst", inst.array());
        writeChunk(pdta, "ibag", ibag.array());
        writeChunk(pdta, "imod", imod);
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

    private static void putFixedStr(ByteBuffer bb, int offset, int len, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < Math.min(len, bytes.length); i++) {
            bb.put(offset + i, bytes[i]);
        }
    }

    private static void writeChunk(ByteArrayOutputStream out, String id, byte[] data) throws IOException {
        out.write(id.getBytes(StandardCharsets.US_ASCII));
        ByteBuffer len = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.length);
        out.write(len.array());
        out.write(data);
        if ((data.length & 1) != 0) out.write(0);
    }
}
