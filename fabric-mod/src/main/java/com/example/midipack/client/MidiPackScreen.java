package com.example.midipack.client;

import com.example.midipack.music.model.MidiPitch;
import com.example.midipack.music.model.Score;
import com.example.midipack.playback.BackendType;
import com.example.midipack.playback.TimelinePlaybackEngine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.Locale;

/**
 * Main MIDI Pack control center (opened with M).
 * Unifies local MIDI loading, backend selection, SoundFont/Track management,
 * live playback transport with clickable progress bar, and server datapack controls.
 */
public final class MidiPackScreen extends Screen {
    private TextFieldWidget xField, yField, zField;
    private ButtonWidget playPauseBtn;
    private ButtonWidget backendBtn;
    private ButtonWidget trackMapBtn;
    private int barLeft, barTop, barWidth;

    public MidiPackScreen() {
        super(Text.literal("MIDI Pack Music System"));
    }

    @Override
    protected void init() {
        clearChildren();
        ClientMusicController.ensureInitialized();

        int center = width / 2;
        int left = center - 150;
        int top = Math.max(22, height / 2 - 122);

        barLeft = left;
        barTop = top + 34;
        barWidth = 300;

        // Row 1: MIDI Import & Backend Switch
        addDrawableChild(ButtonWidget.builder(Text.literal("Browse / Load MIDI"), b -> {
            BlockPos origin = readCoordinatesOrFallback();
            MidiFilePicker.open(origin);
        }).dimensions(left, top, 146, 20).build());

        backendBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Backend: " + shortBackendName(ClientMusicController.activeBackendType())),
                b -> {
                    BackendType[] types = BackendType.values();
                    BackendType next = types[(ClientMusicController.activeBackendType().ordinal() + 1) % types.length];
                    ClientMusicController.setActiveBackendType(next);
                    b.setMessage(Text.literal("Backend: " + shortBackendName(next)));
                }).dimensions(left + 154, top, 146, 20).build());

        // Row 2 (below progress bar): Live Transport & Volume
        playPauseBtn = addDrawableChild(ButtonWidget.builder(Text.literal(playPauseLabel()), b -> {
            var engine = ClientMusicController.engine();
            if (engine.state() == TimelinePlaybackEngine.State.PLAYING) {
                ClientMusicController.pause();
            } else {
                ClientMusicController.playOrResume();
            }
            b.setMessage(Text.literal(playPauseLabel()));
        }).dimensions(left, top + 52, 86, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Stop"), b -> {
            ClientMusicController.stop();
            playPauseBtn.setMessage(Text.literal(playPauseLabel()));
        }).dimensions(left + 90, top + 52, 60, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Vol -"), b ->
                ClientMusicController.setMasterVolume(ClientMusicController.masterVolume() - 10))
                .dimensions(left + 156, top + 52, 46, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Vol +"), b ->
                ClientMusicController.setMasterVolume(ClientMusicController.masterVolume() + 10))
                .dimensions(left + 206, top + 52, 46, 20).build());

        // Row 3: SoundFont Library & Track Mapping
        addDrawableChild(ButtonWidget.builder(Text.literal("SoundFont Library"), b -> {
            if (client != null) client.setScreen(new SoundFontManagerScreen(this));
        }).dimensions(left, top + 78, 146, 20).build());

        Score score = ClientMusicController.loadedScore();
        String mapLabel = score == null ? "Track Mapping" : "Track Mapping (" + score.parts().size() + ")";
        trackMapBtn = addDrawableChild(ButtonWidget.builder(Text.literal(mapLabel), b -> {
            if (client != null) client.setScreen(new TrackMappingScreen(this));
        }).dimensions(left + 154, top + 78, 146, 20).build());

        // Row 4: World Datapack Origin Coordinates
        BlockPos current = MinecraftClient.getInstance().player == null
                ? BlockPos.ORIGIN
                : MinecraftClient.getInstance().player.getBlockPos().down();

        xField = new TextFieldWidget(textRenderer, left, top + 116, 68, 20, Text.literal("X"));
        yField = new TextFieldWidget(textRenderer, left + 74, top + 116, 68, 20, Text.literal("Y"));
        zField = new TextFieldWidget(textRenderer, left + 148, top + 116, 68, 20, Text.literal("Z"));
        for (TextFieldWidget field : new TextFieldWidget[]{xField, yField, zField}) {
            field.setMaxLength(10);
            addDrawableChild(field);
        }
        setCoordinates(current);

        addDrawableChild(ButtonWidget.builder(Text.literal("Use Pos"), b -> {
            if (client != null && client.player != null) setCoordinates(client.player.getBlockPos().down());
        }).dimensions(left + 222, top + 116, 78, 20).build());

        // Row 5: Datapack Play/Stop controls
        addDrawableChild(ButtonWidget.builder(Text.literal("Play · playsound"), b -> {
            MidiPackClient.action(MidiPackClient.lastNamespace + "_sound", "stop");
            MidiPackClient.action(MidiPackClient.lastNamespace + "_sound", "play");
        }).dimensions(left, top + 142, 146, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Play · note blocks"), b -> {
            MidiPackClient.action(MidiPackClient.lastNamespace + "_blocks", "stop");
            MidiPackClient.action(MidiPackClient.lastNamespace + "_blocks", "play");
        }).dimensions(left + 154, top + 142, 146, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Stop Datapacks"), b -> {
            MidiPackClient.action(MidiPackClient.lastNamespace + "_sound", "stop");
            MidiPackClient.action(MidiPackClient.lastNamespace + "_blocks", "stop");
        }).dimensions(left, top + 168, 146, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> close())
                .dimensions(left + 154, top + 168, 146, 20).build());
    }

    private String playPauseLabel() {
        return ClientMusicController.engine().state() == TimelinePlaybackEngine.State.PLAYING
                ? "Pause" : "Play";
    }

    private static String shortBackendName(BackendType t) {
        return switch (t) {
            case SOUNDFONT -> "SoundFont";
            case PLAYSOUND -> "Playsound";
            case NOTE_BLOCK -> "NoteBlock";
        };
    }

    private void setCoordinates(BlockPos pos) {
        xField.setText(Integer.toString(pos.getX()));
        yField.setText(Integer.toString(pos.getY()));
        zField.setText(Integer.toString(pos.getZ()));
    }

    private BlockPos readCoordinatesOrFallback() {
        try {
            int x = Integer.parseInt(xField.getText().trim());
            int y = Integer.parseInt(yField.getText().trim());
            int z = Integer.parseInt(zField.getText().trim());
            return new BlockPos(x, y, z);
        } catch (NumberFormatException e) {
            return MinecraftClient.getInstance().player == null
                    ? BlockPos.ORIGIN
                    : MinecraftClient.getInstance().player.getBlockPos().down();
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && ClientMusicController.loadedScore() != null
                && mouseX >= barLeft && mouseX <= barLeft + barWidth
                && mouseY >= barTop && mouseY <= barTop + 10) {
            double ratio = (mouseX - barLeft) / barWidth;
            ClientMusicController.seekProgress(ratio);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int center = width / 2;
        int left = center - 150;
        int top = Math.max(22, height / 2 - 122);

        context.drawCenteredTextWithShadow(textRenderer, title, center, top - 16, 0xFFFFFF);

        // Keep dynamic labels fresh
        if (playPauseBtn != null) playPauseBtn.setMessage(Text.literal(playPauseLabel()));
        Score score = ClientMusicController.loadedScore();
        if (trackMapBtn != null) {
            trackMapBtn.setMessage(Text.literal(score == null ? "Track Mapping" : "Track Mapping (" + score.parts().size() + ")"));
        }

        // Loaded song summary line
        String songLine;
        if (score == null) {
            songLine = "No local MIDI loaded (Datapack namespace: " + MidiPackClient.lastNamespace + ")";
        } else {
            String range = score.notes().isEmpty() ? "-"
                    : MidiPitch.name(score.minMidiNote()) + ".." + MidiPitch.name(score.maxMidiNote());
            songLine = trim(score.title(), 22) + " | " + score.parts().size() + "p "
                    + score.notes().size() + "n | Range " + range;
        }
        context.drawTextWithShadow(textRenderer, songLine, left, top + 23, 0xBFC8D2);

        // Progress bar (barLeft, barTop, width=300, height=8)
        var engine = ClientMusicController.engine();
        context.fill(barLeft, barTop, barLeft + barWidth, barTop + 8, 0xFF2B313B);
        int fillW = (int) Math.round(barWidth * engine.progress());
        context.fill(barLeft, barTop, barLeft + fillW, barTop + 8, 0xFF4CC9F0);

        String timeText = formatMicros(engine.currentMicros()) + " / " + formatMicros(engine.totalMicros());
        context.drawTextWithShadow(textRenderer, timeText, left, barTop + 10, 0xA8D8EA);
        context.drawTextWithShadow(textRenderer,
                "Vol: " + Math.round(ClientMusicController.masterVolume() * 100.0 / 127.0) + "%",
                left + 256, top + 58, 0xE6EDF3);

        // Datapack origin label
        context.drawTextWithShadow(textRenderer, "Datapack Note-Block Origin (X / Y / Z):",
                left, top + 104, 0xBFC8D2);

        // Status line
        context.drawTextWithShadow(textRenderer, trim(ClientMusicController.statusMessage(), 58),
                left, top + 196, 0xFFFF55);

        super.render(context, mouseX, mouseY, delta);
    }

    private static String formatMicros(long micros) {
        long secs = Math.max(0L, micros / 1_000_000L);
        return String.format(Locale.ROOT, "%02d:%02d", secs / 60, secs % 60);
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
