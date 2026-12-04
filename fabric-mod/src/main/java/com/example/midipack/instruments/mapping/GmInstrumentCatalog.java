package com.example.midipack.instruments.mapping;

/**
 * General MIDI Level 1 instrument names (0..127), GM percussion key names (35..81),
 * and full 16-instrument Minecraft Note Block mappings.
 */
public final class GmInstrumentCatalog {
    private static final String[] GM_NAMES = {
            "Acoustic Grand Piano", "Bright Acoustic Piano", "Electric Grand Piano", "Honky-tonk Piano",
            "Electric Piano 1", "Electric Piano 2", "Harpsichord", "Clavinet",
            "Celesta", "Glockenspiel", "Music Box", "Vibraphone",
            "Marimba", "Xylophone", "Tubular Bells", "Dulcimer",
            "Drawbar Organ", "Percussive Organ", "Rock Organ", "Church Organ",
            "Reed Organ", "Accordion", "Harmonica", "Tango Accordion",
            "Acoustic Guitar (nylon)", "Acoustic Guitar (steel)", "Electric Guitar (jazz)", "Electric Guitar (clean)",
            "Electric Guitar (muted)", "Overdriven Guitar", "Distortion Guitar", "Guitar Harmonics",
            "Acoustic Bass", "Electric Bass (finger)", "Electric Bass (pick)", "Fretless Bass",
            "Slap Bass 1", "Slap Bass 2", "Synth Bass 1", "Synth Bass 2",
            "Violin", "Viola", "Cello", "Contrabass",
            "Tremolo Strings", "Pizzicato Strings", "Orchestral Harp", "Timpani",
            "String Ensemble 1", "String Ensemble 2", "Synth Strings 1", "Synth Strings 2",
            "Choir Aahs", "Voice Oohs", "Synth Choir", "Orchestra Hit",
            "Trumpet", "Trombone", "Tuba", "Muted Trumpet",
            "French Horn", "Brass Section", "Synth Brass 1", "Synth Brass 2",
            "Soprano Sax", "Alto Sax", "Tenor Sax", "Baritone Sax",
            "Oboe", "English Horn", "Bassoon", "Clarinet",
            "Piccolo", "Flute", "Recorder", "Pan Flute",
            "Blown Bottle", "Shakuhachi", "Whistle", "Ocarina",
            "Lead 1 (square)", "Lead 2 (sawtooth)", "Lead 3 (calliope)", "Lead 4 (chiff)",
            "Lead 5 (charang)", "Lead 6 (voice)", "Lead 7 (fifths)", "Lead 8 (bass + lead)",
            "Pad 1 (new age)", "Pad 2 (warm)", "Pad 3 (polysynth)", "Pad 4 (choir)",
            "Pad 5 (bowed)", "Pad 6 (metallic)", "Pad 7 (halo)", "Pad 8 (sweep)",
            "FX 1 (rain)", "FX 2 (soundtrack)", "FX 3 (crystal)", "FX 4 (atmosphere)",
            "FX 5 (brightness)", "FX 6 (goblins)", "FX 7 (echoes)", "FX 8 (sci-fi)",
            "Sitar", "Banjo", "Shamisen", "Koto",
            "Kalimba", "Bagpipe", "Fiddle", "Shanai",
            "Tinkle Bell", "Agogo", "Steel Drums", "Woodblock",
            "Taiko Drum", "Melodic Tom", "Synth Drum", "Reverse Cymbal",
            "Guitar Fret Noise", "Breath Noise", "Seashore", "Bird Tweet",
            "Telephone Ring", "Helicopter", "Applause", "Gunshot"
    };

    private GmInstrumentCatalog() {}

    public static String programName(int program) {
        if (program < 0 || program > 127) return "Unknown (" + program + ")";
        return GM_NAMES[program];
    }

    /** Maps GM program or channel-10 percussion key to Minecraft's 16 vanilla note-block instruments. */
    public static String toVanillaNoteBlockInstrument(int channel, int program, int midiNote) {
        if (channel == 9) {
            return switch (midiNote) {
                case 35, 36, 41, 43, 45 -> "basedrum";
                case 38, 40 -> "snare";
                case 37, 39, 56, 75, 76, 77 -> "hat";
                default -> (midiNote >= 42 && midiNote <= 59) ? "hat" : "snare";
            };
        }
        if (program >= 0 && program <= 3) return "harp";
        if (program == 4 || program == 5) return "pling";
        if (program == 6 || program == 7) return "harp";
        if (program == 8) return "chime";
        if (program == 9 || program == 10 || program == 14) return "bell";
        if (program == 11) return "iron_xylophone";
        if (program == 12 || program == 13) return "xylophone";
        if (program == 15) return "harp";
        if (program >= 16 && program <= 23) return "didgeridoo";
        if (program >= 24 && program <= 31) return "guitar";
        if (program >= 32 && program <= 39) return "bass";
        if (program >= 40 && program <= 47) return "harp";
        if (program >= 48 && program <= 55) return "harp";
        if (program >= 56 && program <= 63) return "didgeridoo";
        if (program >= 64 && program <= 79) return "flute";
        if (program >= 80 && program <= 87) return "bit";
        if (program >= 88 && program <= 95) return "harp";
        if (program == 105) return "banjo";
        if (program >= 104 && program <= 111) return "guitar";
        if (program == 112) return "bell";
        if (program == 113) return "cow_bell";
        if (program >= 114 && program <= 118) return "basedrum";
        return "harp";
    }

    public static String vanillaBaseBlock(String instrument) {
        return switch (instrument) {
            case "bass" -> "minecraft:oak_planks";
            case "snare" -> "minecraft:sand";
            case "hat" -> "minecraft:glass";
            case "basedrum" -> "minecraft:stone";
            case "bell" -> "minecraft:gold_block";
            case "flute" -> "minecraft:clay";
            case "chime" -> "minecraft:packed_ice";
            case "guitar" -> "minecraft:white_wool";
            case "xylophone" -> "minecraft:bone_block";
            case "iron_xylophone" -> "minecraft:iron_block";
            case "cow_bell" -> "minecraft:soul_sand";
            case "didgeridoo" -> "minecraft:pumpkin";
            case "bit" -> "minecraft:emerald_block";
            case "banjo" -> "minecraft:hay_block";
            case "pling" -> "minecraft:glowstone";
            default -> "minecraft:dirt";
        };
    }

    public static String toVanillaSoundEvent(String noteBlockInstrument) {
        return "minecraft:block.note_block." + noteBlockInstrument;
    }
}
