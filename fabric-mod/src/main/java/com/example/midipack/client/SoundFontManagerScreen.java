package com.example.midipack.client;

import com.example.midipack.audio.soundfont.PresetMetadata;
import com.example.midipack.audio.soundfont.SoundFontManager;
import com.example.midipack.audio.soundfont.SoundbankMetadata;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.List;

/**
 * SoundFont &amp; Sample Library manager screen.
 * Displays discovered SF2/SF3/SFZ banks, load states, preset lists, real sampled key ranges,
 * copyright/license metadata, async loading/unloading, and note auditioning.
 */
public final class SoundFontManagerScreen extends Screen {
    private static final int BANK_PAGE_SIZE = 4;
    private static final int PRESET_PAGE_SIZE = 5;

    private final Screen parent;
    private List<SoundFontManager.CatalogEntry> entries = List.of();
    private int bankPage = 0;
    private int presetPage = 0;
    private String selectedBankId;
    private int selectedPresetIdx = 0;
    private String status = "Manage SF2, SF3, and SFZ soundbanks in config/midipack/soundfonts/";

    public SoundFontManagerScreen(Screen parent) {
        super(Text.literal("SoundFont & Sample Library"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        clearChildren();
        SoundFontManager manager = ClientMusicController.soundFontManager();
        entries = manager.listCatalog();
        if (selectedBankId == null && !entries.isEmpty()) {
            selectedBankId = manager.defaultSoundbankId().orElse(entries.get(0).id());
        }

        int center = width / 2;
        int left = Math.max(8, center - 195);
        int top = Math.max(22, height / 2 - 125);

        // Top toolbar
        addDrawableChild(ButtonWidget.builder(Text.literal("Scan Folder"), b -> {
            try {
                manager.scan();
                status = "Scanned " + manager.listCatalog().size() + " soundbank(s).";
            } catch (Exception e) {
                status = "Scan failed: " + safe(e);
            }
            clearAndInit();
        }).dimensions(left, top, 85, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Import SF2/SF3/SFZ"), b ->
                MidiFilePicker.open(MidiFilePickerScreen.Mode.SOUNDFONT, BlockPos.ORIGIN, path -> {
                    try {
                        var imported = manager.importFile(path, "", true);
                        selectedBankId = imported.id();
                        status = "Imported: " + imported.displayName();
                    } catch (Exception e) {
                        status = "Import failed: " + safe(e);
                    }
                    if (client != null) client.setScreen(this);
                })
        ).dimensions(left + 90, top, 125, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Load / Unload"), b -> toggleLoadSelected(manager))
                .dimensions(left + 220, top, 95, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Default"), b -> {
            if (selectedBankId != null) {
                try {
                    manager.setDefaultSoundbankId(selectedBankId);
                    status = "Default soundbank set to: " + selectedBankId;
                } catch (Exception e) {
                    status = "Error: " + safe(e);
                }
                clearAndInit();
            }
        }).dimensions(left + 320, top, 70, 18).build());

        // Bank list (left column)
        int bankStart = bankPage * BANK_PAGE_SIZE;
        int bankEnd = Math.min(entries.size(), bankStart + BANK_PAGE_SIZE);
        for (int i = bankStart; i < bankEnd; i++) {
            SoundFontManager.CatalogEntry entry = entries.get(i);
            int row = i - bankStart;
            boolean isSel = entry.id().equals(selectedBankId);
            boolean isDef = entry.id().equals(manager.defaultSoundbankId().orElse(""));
            String prefix = (isSel ? "> " : "  ") + "[" + entry.format().name() + "] ";
            String suffix = isDef ? " *" : "";
            String stateTag = switch (entry.state()) {
                case LOADED -> " [ON]";
                case LOADING -> " [...]";
                case ERROR -> " [ERR]";
                case DISCOVERED -> "";
            };
            String label = trimLabel(prefix + entry.displayName() + stateTag + suffix, 30);
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> {
                selectedBankId = entry.id();
                selectedPresetIdx = 0;
                presetPage = 0;
                if (entry.errorMessage() != null) status = "Error: " + entry.errorMessage();
                else status = "Selected: " + entry.displayName();
                clearAndInit();
            }).dimensions(left, top + 26 + row * 22, 190, 20).build());
        }

        addDrawableChild(ButtonWidget.builder(Text.literal("< Banks"), b -> {
            if (bankPage > 0) { bankPage--; clearAndInit(); }
        }).dimensions(left, top + 116, 92, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Banks >"), b -> {
            if ((bankPage + 1) * BANK_PAGE_SIZE < entries.size()) { bankPage++; clearAndInit(); }
        }).dimensions(left + 98, top + 116, 92, 18).build());

        // Preset list (right column)
        SoundFontManager.CatalogEntry selected = selectedBankId == null ? null : manager.getCatalogEntry(selectedBankId).orElse(null);
        List<PresetMetadata> presets = (selected != null && selected.metadata() != null)
                ? selected.metadata().presets() : List.of();
        int presetStart = presetPage * PRESET_PAGE_SIZE;
        int presetEnd = Math.min(presets.size(), presetStart + PRESET_PAGE_SIZE);
        for (int i = presetStart; i < presetEnd; i++) {
            PresetMetadata p = presets.get(i);
            int idx = i;
            int row = i - presetStart;
            String label = trimLabel((idx == selectedPresetIdx ? "> " : "  ") + p.formattedId() + " " + p.name(), 30);
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> {
                selectedPresetIdx = idx;
                status = "Preset " + p.formattedId() + " | Real range: " + p.realSampleRange().describe();
                clearAndInit();
            }).dimensions(left + 200, top + 26 + row * 22, 190, 20).build());
        }

        addDrawableChild(ButtonWidget.builder(Text.literal("< Presets"), b -> {
            if (presetPage > 0) { presetPage--; clearAndInit(); }
        }).dimensions(left + 200, top + 138, 92, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Presets >"), b -> {
            if ((presetPage + 1) * PRESET_PAGE_SIZE < presets.size()) { presetPage++; clearAndInit(); }
        }).dimensions(left + 298, top + 138, 92, 18).build());

        // Bottom actions
        addDrawableChild(ButtonWidget.builder(Text.literal("Audition C4 (60)"), b -> auditionSelected(presets, 60))
                .dimensions(left, top + 186, 125, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Audition C5 (72)"), b -> auditionSelected(presets, 72))
                .dimensions(left + 130, top + 186, 125, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> close())
                .dimensions(left + 260, top + 186, 130, 20).build());
    }

    private void toggleLoadSelected(SoundFontManager manager) {
        if (selectedBankId == null) return;
        if (manager.getLoaded(selectedBankId).isPresent()) {
            manager.unload(selectedBankId);
            status = "Unloaded: " + selectedBankId;
            clearAndInit();
        } else {
            status = "Loading " + selectedBankId + " asynchronously...";
            manager.loadAsync(selectedBankId).whenComplete((loaded, err) -> {
                if (err != null) {
                    status = "Load failed: " + safe(err);
                } else {
                    status = "Loaded: " + loaded.metadata().name() + " (" + loaded.metadata().presets().size() + " presets)";
                }
                if (client != null) client.execute(this::clearAndInit);
            });
        }
    }

    private void auditionSelected(List<PresetMetadata> presets, int midiNote) {
        if (selectedBankId == null) {
            status = "Select a soundbank first.";
            return;
        }
        int bank = 0;
        int prog = 0;
        if (selectedPresetIdx >= 0 && selectedPresetIdx < presets.size()) {
            PresetMetadata p = presets.get(selectedPresetIdx);
            bank = p.bank();
            prog = p.program();
        }
        ClientMusicController.auditionNote(selectedBankId, bank, prog, midiNote);
        status = "Playing audition note " + midiNote + " on " + bank + ":" + prog;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int center = width / 2;
        int left = Math.max(8, center - 195);
        int top = Math.max(22, height / 2 - 125);
        context.drawCenteredTextWithShadow(textRenderer, title, center, top - 16, 0xFFFFFF);

        SoundFontManager manager = ClientMusicController.soundFontManager();
        SoundFontManager.CatalogEntry sel = selectedBankId == null ? null : manager.getCatalogEntry(selectedBankId).orElse(null);
        if (sel != null) {
            SoundbankMetadata meta = sel.metadata();
            String infoLine = meta != null
                    ? String.format("%s | %d presets | %d samples | %.1f MB",
                    sel.format().displayName(), meta.presets().size(), meta.sampleCount(), sel.sizeBytes() / (1024.0 * 1024.0))
                    : sel.format().displayName() + " | " + (sel.errorMessage() == null ? "Inspecting..." : sel.errorMessage());
            context.drawTextWithShadow(textRenderer, trimLabel(infoLine, 68), left, top + 142, 0xA8D8EA);

            if (meta != null && !meta.copyright().isBlank()) {
                context.drawTextWithShadow(textRenderer, trimLabel("License/Copyright: " + meta.copyright(), 68),
                        left, top + 156, 0xA0A0A0);
            }
            if (meta != null && selectedPresetIdx >= 0 && selectedPresetIdx < meta.presets().size()) {
                PresetMetadata pm = meta.presets().get(selectedPresetIdx);
                context.drawTextWithShadow(textRenderer,
                        "Real Sample Range: " + pm.realSampleRange().describe() + " | Full MIDI: 0..127",
                        left, top + 170, 0xB8E986);
            }
        }
        context.drawTextWithShadow(textRenderer, trimLabel(status, 68), left, top + 212, 0xFFFF55);
        super.render(context, mouseX, mouseY, delta);
    }

    private static String trimLabel(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }

    private static String safe(Throwable t) {
        Throwable c = t.getCause() != null ? t.getCause() : t;
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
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
