package com.example.midipack.client;

import com.example.midipack.audio.soundfont.PresetMetadata;
import com.example.midipack.audio.soundfont.SoundFontManager;
import com.example.midipack.instruments.mapping.GmInstrumentCatalog;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.music.model.MidiPitch;
import com.example.midipack.music.model.Part;
import com.example.midipack.music.model.Score;
import com.example.midipack.playback.PartRouting;
import com.example.midipack.playback.RoutingTable;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-Track/Channel SoundFont, Preset, Pitch-Range Policy, and Mute/Solo mapping screen.
 */
public final class TrackMappingScreen extends Screen {
    private static final int PARTS_PER_PAGE = 5;

    private final Screen parent;
    private int page = 0;
    private String status = "Assign individual SoundFonts, Presets, and pitch policies per MIDI Track.";

    public TrackMappingScreen(Screen parent) {
        super(Text.literal("MIDI Track & Instrument Mapping"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        clearChildren();
        Score score = ClientMusicController.loadedScore();
        RoutingTable routing = ClientMusicController.routingTable();
        SoundFontManager sfManager = ClientMusicController.soundFontManager();
        List<SoundFontManager.CatalogEntry> banks = sfManager.listCatalog().stream()
                .filter(e -> e.state() != SoundFontManager.LoadState.ERROR)
                .toList();

        int center = width / 2;
        int left = Math.max(8, center - 205);
        int top = Math.max(24, height / 2 - 115);

        if (score == null || routing == null || score.parts().isEmpty()) {
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> close())
                    .dimensions(center - 60, top + 60, 120, 20).build());
            return;
        }

        List<Part> parts = score.parts();
        int maxPage = Math.max(0, (parts.size() - 1) / PARTS_PER_PAGE);
        if (page > maxPage) page = maxPage;

        int start = page * PARTS_PER_PAGE;
        int end = Math.min(parts.size(), start + PARTS_PER_PAGE);

        for (int i = start; i < end; i++) {
            Part part = parts.get(i);
            PartRouting route = routing.routeFor(part.id());
            int rowY = top + (i - start) * 34;

            // Button 1: Cycle SoundFont for this Track/Part
            String bankName = resolveBankShortName(route.soundbankId(), banks);
            addDrawableChild(ButtonWidget.builder(Text.literal("SF: " + bankName), b -> {
                String nextBank = cycleSoundbank(route.soundbankId(), banks);
                ClientMusicController.updatePartRouting(route.withSoundbank(nextBank, -1, -1));
                status = part.id() + " -> SoundFont: " + (nextBank == null ? "Default" : nextBank);
                clearAndInit();
            }).dimensions(left + 135, rowY + 11, 105, 18).build());

            // Button 2: Cycle Preset in assigned SoundFont
            String presetLabel = route.targetProgram() < 0
                    ? "MIDI (" + part.initialProgram() + ")"
                    : (route.targetBank() + ":" + route.targetProgram());
            addDrawableChild(ButtonWidget.builder(Text.literal("Pre: " + presetLabel), b -> {
                PartRouting next = cyclePreset(route, sfManager);
                ClientMusicController.updatePartRouting(next);
                status = part.id() + " -> Preset: " + (next.targetProgram() < 0 ? "Follow MIDI" : next.targetBank() + ":" + next.targetProgram());
                clearAndInit();
            }).dimensions(left + 244, rowY + 11, 84, 18).build());

            // Button 3: Out-of-range policy
            addDrawableChild(ButtonWidget.builder(Text.literal(shortPolicy(route.outOfRangePolicy())), b -> {
                OutOfRangePolicy[] vals = OutOfRangePolicy.values();
                OutOfRangePolicy next = vals[(route.outOfRangePolicy().ordinal() + 1) % vals.length];
                ClientMusicController.updatePartRouting(route.withPolicy(next));
                clearAndInit();
            }).dimensions(left + 332, rowY + 11, 42, 18).build());

            // Button 4: Mute toggle
            addDrawableChild(ButtonWidget.builder(Text.literal(route.muted() ? "M*" : "M"), b -> {
                ClientMusicController.updatePartRouting(route.withMuted(!route.muted()));
                clearAndInit();
            }).dimensions(left + 378, rowY + 11, 18, 18).build());

            // Button 5: Solo toggle
            addDrawableChild(ButtonWidget.builder(Text.literal(route.solo() ? "S*" : "S"), b -> {
                ClientMusicController.updatePartRouting(route.withSolo(!route.solo()));
                clearAndInit();
            }).dimensions(left + 398, rowY + 11, 18, 18).build());
        }

        int footerY = top + PARTS_PER_PAGE * 34 + 8;
        addDrawableChild(ButtonWidget.builder(Text.literal("< Prev"), b -> {
            if (page > 0) { page--; clearAndInit(); }
        }).dimensions(left, footerY, 80, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Next >"), b -> {
            if ((page + 1) * PARTS_PER_PAGE < parts.size()) { page++; clearAndInit(); }
        }).dimensions(left + 86, footerY, 80, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> close())
                .dimensions(left + 310, footerY, 100, 20).build());
    }

    private static String cycleSoundbank(String current, List<SoundFontManager.CatalogEntry> banks) {
        if (banks.isEmpty()) return null;
        List<String> ids = new ArrayList<>();
        ids.add(null); // Default
        for (var b : banks) ids.add(b.id());
        int idx = ids.indexOf(current);
        return ids.get((idx + 1) % ids.size());
    }

    private static PartRouting cyclePreset(PartRouting route, SoundFontManager manager) {
        String id = route.soundbankId() != null ? route.soundbankId() : manager.defaultSoundbankId().orElse(null);
        if (id == null) return route.withSoundbank(route.soundbankId(), -1, -1);
        var entryOpt = manager.getCatalogEntry(id);
        if (entryOpt.isEmpty() || entryOpt.get().metadata() == null || entryOpt.get().metadata().presets().isEmpty()) {
            return route.withSoundbank(route.soundbankId(), -1, -1);
        }
        List<PresetMetadata> presets = entryOpt.get().metadata().presets();
        if (route.targetProgram() < 0) {
            PresetMetadata first = presets.get(0);
            return route.withSoundbank(route.soundbankId(), first.bank(), first.program());
        }
        for (int i = 0; i < presets.size(); i++) {
            PresetMetadata p = presets.get(i);
            if (p.bank() == route.targetBank() && p.program() == route.targetProgram()) {
                if (i + 1 < presets.size()) {
                    PresetMetadata next = presets.get(i + 1);
                    return route.withSoundbank(route.soundbankId(), next.bank(), next.program());
                }
                return route.withSoundbank(route.soundbankId(), -1, -1);
            }
        }
        PresetMetadata first = presets.get(0);
        return route.withSoundbank(route.soundbankId(), first.bank(), first.program());
    }

    private static String resolveBankShortName(String id, List<SoundFontManager.CatalogEntry> banks) {
        if (id == null) return "Default";
        for (var b : banks) {
            if (b.id().equals(id)) {
                String n = b.displayName();
                return n.length() <= 11 ? n : n.substring(0, 9) + "..";
            }
        }
        return "Default";
    }

    private static String shortPolicy(OutOfRangePolicy policy) {
        return switch (policy) {
            case STRICT -> "STR";
            case OCTAVE_FOLD -> "FOLD";
            case CLAMP -> "CLMP";
            case DROP -> "DROP";
        };
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int center = width / 2;
        int left = Math.max(8, center - 205);
        int top = Math.max(24, height / 2 - 115);

        context.drawCenteredTextWithShadow(textRenderer, title, center, top - 16, 0xFFFFFF);

        Score score = ClientMusicController.loadedScore();
        if (score == null || score.parts().isEmpty()) {
            context.drawCenteredTextWithShadow(textRenderer, "Load a MIDI file first to configure per-track instruments.",
                    center, top + 30, 0xFFFF55);
            super.render(context, mouseX, mouseY, delta);
            return;
        }

        List<Part> parts = score.parts();
        int start = page * PARTS_PER_PAGE;
        int end = Math.min(parts.size(), start + PARTS_PER_PAGE);
        for (int i = start; i < end; i++) {
            Part part = parts.get(i);
            int rowY = top + (i - start) * 34;
            String inst = part.id().isPercussion() ? "Percussion" : GmInstrumentCatalog.programName(part.initialProgram());
            String range = part.notes().isEmpty() ? "-"
                    : MidiPitch.name(part.minMidiNote()) + ".." + MidiPitch.name(part.maxMidiNote());
            String line1 = part.id() + (part.trackName().isBlank() ? "" : " (" + part.trackName() + ")");
            if (line1.length() > 54) line1 = line1.substring(0, 51) + "...";
            String line2 = inst + " | " + range;
            if (line2.length() > 24) line2 = line2.substring(0, 21) + "...";
            context.drawTextWithShadow(textRenderer, line1, left, rowY, 0xE6EDF3);
            context.drawTextWithShadow(textRenderer, line2, left, rowY + 13, 0x9FB1C3);
        }

        int footerY = top + PARTS_PER_PAGE * 34 + 34;
        context.drawTextWithShadow(textRenderer, status, left, footerY, 0xFFFF55);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(parent);
    }
}
