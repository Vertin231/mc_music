package com.example.midipack.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

import java.nio.file.Path;
import java.util.function.Consumer;

/** Opens the in-game paginated file browser for MIDI or SoundFont files. */
public final class MidiFilePicker {
    private MidiFilePicker() {}

    public static void open(BlockPos origin) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.setScreen(new MidiFilePickerScreen(origin, client.currentScreen));
    }

    public static void open(MidiFilePickerScreen.Mode mode, BlockPos origin, Consumer<Path> onSelected) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.setScreen(new MidiFilePickerScreen(mode, origin, client.currentScreen, onSelected));
    }
}
