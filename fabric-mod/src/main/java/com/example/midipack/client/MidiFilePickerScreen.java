package com.example.midipack.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Paginated, mouse-wheel scrollable in-game file browser for MIDI and SoundFont files.
 * Avoids java.awt completely (no HeadlessException) and optionally delegates to LWJGL TinyFileDialogs.
 */
public final class MidiFilePickerScreen extends Screen {
    public enum Mode {
        MIDI("Select MIDI (.mid/.midi)", "music", new String[]{"*.mid", "*.midi"}, "MIDI Files"),
        SOUNDFONT("Select SoundFont (.sf2/.sf3/.sfz)", "config/midipack/soundfonts",
                new String[]{"*.sf2", "*.sf3", "*.sfz"}, "SoundFont Files");

        final String title;
        final String defaultRelativeDir;
        final String[] filters;
        final String filterDesc;

        Mode(String title, String defaultRelativeDir, String[] filters, String filterDesc) {
            this.title = title;
            this.defaultRelativeDir = defaultRelativeDir;
            this.filters = filters;
            this.filterDesc = filterDesc;
        }
    }

    private static final int PAGE_SIZE = 6;

    private final Mode mode;
    private final BlockPos origin;
    private final Screen parent;
    private final Consumer<Path> onSelected;
    private Path directory;
    private TextFieldWidget pathField;
    private List<Path> allEntries = List.of();
    private int page = 0;
    private String status = "";

    public MidiFilePickerScreen(BlockPos origin, Screen parent) {
        this(Mode.MIDI, origin, parent, path -> {
            try {
                long size = Files.size(path);
                if (size <= 0 || size > MidiPackClient.MAX_MIDI_BYTES) {
                    ClientMusicController.setStatusMessage("Datapack upload limit is 512 KiB; loaded locally instead.");
                } else {
                    byte[] data = Files.readAllBytes(path);
                    MidiPackClient.upload(path.getFileName().toString(), data, origin);
                }
                ClientMusicController.loadLocalMidiAsync(path);
            } catch (Exception e) {
                ClientMusicController.setStatusMessage("Failed to load MIDI: " + safeMessage(e));
            }
        });
    }

    public MidiFilePickerScreen(Mode mode, BlockPos origin, Screen parent, Consumer<Path> onSelected) {
        super(Text.literal(mode.title));
        this.mode = mode;
        this.origin = origin;
        this.parent = parent;
        this.onSelected = onSelected;
        Path gameDir = MinecraftClient.getInstance().runDirectory.toPath();
        this.directory = gameDir.resolve(mode.defaultRelativeDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(directory);
        } catch (Exception e) {
            status = "Cannot create default dir: " + safeMessage(e);
            directory = gameDir.toAbsolutePath().normalize();
        }
    }

    @Override
    protected void init() {
        clearChildren();
        int left = Math.max(8, width / 2 - 165);
        int top = Math.max(24, height / 2 - 122);

        pathField = new TextFieldWidget(textRenderer, left, top, 330, 20, Text.literal("Path"));
        pathField.setMaxLength(1024);
        pathField.setText(directory.toString());
        addDrawableChild(pathField);

        addDrawableChild(ButtonWidget.builder(Text.literal("Open"), b -> openTypedPath())
                .dimensions(left, top + 24, 58, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Default Dir"), b -> {
            directory = MinecraftClient.getInstance().runDirectory.toPath()
                    .resolve(mode.defaultRelativeDir).toAbsolutePath().normalize();
            page = 0;
            refresh();
        }).dimensions(left + 62, top + 24, 82, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Up"), b -> {
            if (directory.getParent() != null) {
                directory = directory.getParent();
                page = 0;
                refresh();
            }
        }).dimensions(left + 148, top + 24, 40, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("OS Browse..."), b -> openNativeDialog())
                .dimensions(left + 192, top + 24, 86, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Refresh"), b -> refresh())
                .dimensions(left + 282, top + 24, 48, 20).build());

        loadDirectoryEntries();
        int maxPage = Math.max(0, (allEntries.size() - 1) / PAGE_SIZE);
        if (page > maxPage) page = maxPage;

        int listTop = top + 52;
        int startIdx = page * PAGE_SIZE;
        int endIdx = Math.min(allEntries.size(), startIdx + PAGE_SIZE);
        for (int i = startIdx; i < endIdx; i++) {
            Path entry = allEntries.get(i);
            int row = i - startIdx;
            String prefix = Files.isDirectory(entry) ? "[DIR] " : (mode == Mode.MIDI ? "[MIDI] " : "[SF] ");
            String label = prefix + entry.getFileName();
            if (label.length() > 46) label = label.substring(0, 43) + "...";
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> {
                if (Files.isDirectory(entry)) {
                    directory = entry.toAbsolutePath().normalize();
                    page = 0;
                    refresh();
                } else {
                    pathField.setText(entry.toAbsolutePath().toString());
                    status = "Selected: " + entry.getFileName();
                }
            }).dimensions(left, listTop + row * 22, 330, 20).build());
        }

        int navY = listTop + PAGE_SIZE * 22 + 4;
        addDrawableChild(ButtonWidget.builder(Text.literal("< Prev"), b -> {
            if (page > 0) {
                page--;
                clearAndInit();
            }
        }).dimensions(left, navY, 70, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Next >"), b -> {
            if ((page + 1) * PAGE_SIZE < allEntries.size()) {
                page++;
                clearAndInit();
            }
        }).dimensions(left + 75, navY, 70, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Confirm"), b -> confirmSelected())
                .dimensions(left + 155, navY, 90, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Cancel"), b -> close())
                .dimensions(left + 250, navY, 80, 20).build());
    }

    private void loadDirectoryEntries() {
        try (Stream<Path> stream = Files.list(directory)) {
            allEntries = stream
                    .filter(p -> Files.isDirectory(p) || matchesMode(p))
                    .sorted(Comparator.<Path, Boolean>comparing(p -> !Files.isDirectory(p))
                            .thenComparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
            if (allEntries.isEmpty()) status = "No matching files or folders here.";
        } catch (Exception e) {
            allEntries = List.of();
            status = "Cannot list folder: " + safeMessage(e);
        }
    }

    private void openNativeDialog() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer patterns = stack.mallocPointer(mode.filters.length);
            for (String f : mode.filters) patterns.put(stack.UTF8(f));
            patterns.flip();
            String picked = TinyFileDialogs.tinyfd_openFileDialog(
                    mode.title,
                    directory.toString() + "/",
                    patterns,
                    mode.filterDesc,
                    false
            );
            if (picked != null && !picked.isBlank()) {
                Path p = Path.of(picked).toAbsolutePath().normalize();
                pathField.setText(p.toString());
                if (Files.isRegularFile(p) && matchesMode(p)) {
                    confirmPath(p);
                }
            }
        } catch (Throwable t) {
            status = "OS file dialog unavailable; use the in-game browser.";
        }
    }

    private void openTypedPath() {
        try {
            Path typed = Path.of(pathField.getText().trim()).toAbsolutePath().normalize();
            if (Files.isDirectory(typed)) {
                directory = typed;
                page = 0;
                refresh();
            } else if (Files.isRegularFile(typed) && matchesMode(typed)) {
                pathField.setText(typed.toString());
                status = "File selected: " + typed.getFileName();
            } else {
                status = "Not a folder or supported file.";
            }
        } catch (Exception e) {
            status = "Invalid path: " + safeMessage(e);
        }
    }

    private void confirmSelected() {
        try {
            Path selected = Path.of(pathField.getText().trim()).toAbsolutePath().normalize();
            if (!Files.isRegularFile(selected) || !matchesMode(selected)) {
                status = "Please select a valid file.";
                return;
            }
            confirmPath(selected);
        } catch (Exception e) {
            status = "Selection failed: " + safeMessage(e);
        }
    }

    private void confirmPath(Path selected) {
        MinecraftClient.getInstance().setScreen(parent);
        onSelected.accept(selected);
    }

    private boolean matchesMode(Path path) {
        if (path.getFileName() == null) return false;
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String f : mode.filters) {
            String ext = f.substring(1); // strip '*'
            if (name.endsWith(ext)) return true;
        }
        return false;
    }

    private static String safeMessage(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private void refresh() {
        status = "";
        clearAndInit();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount < 0 && (page + 1) * PAGE_SIZE < allEntries.size()) {
            page++;
            clearAndInit();
            return true;
        }
        if (verticalAmount > 0 && page > 0) {
            page--;
            clearAndInit();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int center = width / 2;
        int top = Math.max(24, height / 2 - 122);
        context.drawCenteredTextWithShadow(textRenderer, title, center, top - 16, 0xFFFFFF);

        int totalPages = Math.max(1, (allEntries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        context.drawTextWithShadow(textRenderer,
                "Page " + (page + 1) + "/" + totalPages + " (" + allEntries.size() + " items) - Scroll or use Prev/Next",
                Math.max(8, center - 165), top + 214, 0xBFC8D2);
        context.drawTextWithShadow(textRenderer, status,
                Math.max(8, center - 165), top + 228, 0xFFFF55);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        MinecraftClient.getInstance().setScreen(parent);
    }
}
