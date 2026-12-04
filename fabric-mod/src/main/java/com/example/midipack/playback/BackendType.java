package com.example.midipack.playback;

/** Supported playback / export backends. */
public enum BackendType {
    SOUNDFONT("SoundFont / Sample (Client)"),
    PLAYSOUND("Minecraft Playsound (Datapack)"),
    NOTE_BLOCK("Physical Note Blocks (Redstone)");

    private final String displayName;

    BackendType(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
