package com.example.midipack.playback;

import com.example.midipack.instruments.mapping.PitchRange;

/**
 * Explicit capability declaration for each playback backend so callers never assume
 * unsupported features (such as pitch bend on vanilla note blocks) silently work.
 */
public record BackendCapabilities(
        boolean realTimeStreaming,
        boolean datapackExport,
        boolean supportsVelocity,
        boolean supportsSustainPedal,
        boolean supportsPitchBend,
        boolean supportsProgramChange,
        boolean supportsMultipleSoundfonts,
        PitchRange nativePitchRange,
        int maxPolyphony
) {}
