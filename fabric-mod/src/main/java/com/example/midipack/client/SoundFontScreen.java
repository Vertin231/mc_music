package com.example.midipack.client;

import net.minecraft.client.gui.screen.Screen;

/**
 * Compatibility screen wrapper redirecting to {@link SoundFontManagerScreen}.
 */
public final class SoundFontScreen extends Screen {
    private final Screen parent;

    public SoundFontScreen(Screen parent) {
        super(net.minecraft.text.Text.literal("SoundFont Player"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (client != null) {
            client.setScreen(new SoundFontManagerScreen(parent));
        }
    }
}
