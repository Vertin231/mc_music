package com.example.midipack.audio.soundfont;

import java.util.List;
import java.util.Optional;

/**
 * Lightweight metadata extracted from an SF2, SF3, or SFZ file without loading full audio buffers.
 */
public record SoundbankMetadata(
        SoundbankFormat format,
        String name,
        String author,
        String copyright,
        String comments,
        int majorVersion,
        int minorVersion,
        int sampleCount,
        List<PresetMetadata> presets
) {
    public SoundbankMetadata {
        name = (name == null || name.isBlank()) ? "Unnamed Soundbank" : name.trim();
        author = author == null ? "" : author.trim();
        copyright = copyright == null ? "" : copyright.trim();
        comments = comments == null ? "" : comments.trim();
        presets = List.copyOf(presets);
    }

    public Optional<PresetMetadata> findPreset(int bank, int program) {
        for (PresetMetadata p : presets) {
            if (p.bank() == bank && p.program() == program) return Optional.of(p);
        }
        return Optional.empty();
    }

    public Optional<PresetMetadata> findFirstMatchingProgram(int program) {
        for (PresetMetadata p : presets) {
            if (p.bank() == 0 && p.program() == program) return Optional.of(p);
        }
        for (PresetMetadata p : presets) {
            if (!p.isPercussionBank() && p.program() == program) return Optional.of(p);
        }
        return presets.isEmpty() ? Optional.empty() : Optional.of(presets.get(0));
    }
}
