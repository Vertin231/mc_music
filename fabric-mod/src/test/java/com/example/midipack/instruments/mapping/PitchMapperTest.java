package com.example.midipack.instruments.mapping;

import com.example.midipack.music.model.MidiPitch;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PitchMapperTest {

    @Test
    void fullMidiRangeAcceptsEveryTestPitch() {
        int[] testPitches = {0, 12, 24, 36, 48, 60, 72, 84, 96, 108, 120, 127};
        for (int pitch : testPitches) {
            PitchMappingResult res = PitchMapper.map(pitch, PitchRange.FULL_MIDI, OutOfRangePolicy.STRICT);
            assertTrue(res.inNativeRange());
            assertTrue(res.isPlayable());
            assertEquals(pitch, res.mappedMidiNote());
        }
    }

    @Test
    void vanillaNoteBlockPoliciesHandleOutOfRangeExplicitly() {
        assertThrows(IllegalArgumentException.class, () ->
                PitchMapper.map(36, PitchRange.VANILLA_NOTEBLOCK, OutOfRangePolicy.STRICT));

        PitchMappingResult foldedLow = PitchMapper.map(36, PitchRange.VANILLA_NOTEBLOCK, OutOfRangePolicy.OCTAVE_FOLD);
        assertFalse(foldedLow.inNativeRange());
        assertTrue(foldedLow.octaveShifted());
        assertEquals(60, foldedLow.mappedMidiNote()); // C2 -> C4

        PitchMappingResult foldedHigh = PitchMapper.map(96, PitchRange.VANILLA_NOTEBLOCK, OutOfRangePolicy.OCTAVE_FOLD);
        assertEquals(72, foldedHigh.mappedMidiNote()); // C7 -> C5

        PitchMappingResult clamped = PitchMapper.map(120, PitchRange.VANILLA_NOTEBLOCK, OutOfRangePolicy.CLAMP);
        assertTrue(clamped.clamped());
        assertEquals(MidiPitch.VANILLA_NOTEBLOCK_MAX, clamped.mappedMidiNote());

        PitchMappingResult dropped = PitchMapper.map(12, PitchRange.VANILLA_NOTEBLOCK, OutOfRangePolicy.DROP);
        assertTrue(dropped.dropped());
        assertFalse(dropped.isPlayable());
    }

    @Test
    void gmCatalogCoversProgramsAndNoteBlockInstruments() {
        assertEquals("Acoustic Grand Piano", GmInstrumentCatalog.programName(0));
        assertEquals("bit", GmInstrumentCatalog.toVanillaNoteBlockInstrument(0, 80, 60));
        assertEquals("banjo", GmInstrumentCatalog.toVanillaNoteBlockInstrument(0, 105, 60));
        assertEquals("basedrum", GmInstrumentCatalog.toVanillaNoteBlockInstrument(9, 0, 36));
        assertEquals("minecraft:emerald_block", GmInstrumentCatalog.vanillaBaseBlock("bit"));
    }
}
