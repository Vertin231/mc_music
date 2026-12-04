package com.example.midipack.audio.soundfont;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/** Supported third-party soundbank formats. */
public enum SoundbankFormat {
    SF2("SoundFont 2", ".sf2"),
    SF3("SoundFont 3 (Ogg Vorbis)", ".sf3"),
    SFZ("SFZ Sample Definition", ".sfz");

    private final String displayName;
    private final String extension;

    SoundbankFormat(String displayName, String extension) {
        this.displayName = displayName;
        this.extension = extension;
    }

    public String displayName() {
        return displayName;
    }

    public String extension() {
        return extension;
    }

    public static Optional<SoundbankFormat> fromPath(Path path) {
        if (path == null || path.getFileName() == null) return Optional.empty();
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (SoundbankFormat fmt : values()) {
            if (name.endsWith(fmt.extension)) return Optional.of(fmt);
        }
        return Optional.empty();
    }
}
