package com.example.midipack.audio.soundfont;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

/**
 * Manages discovery, lightweight metadata inspection, asynchronous loading, caching,
 * switching, and lifecycle disposal for SF2, SF3, and SFZ soundbanks.
 */
public final class SoundFontManager {
    public enum LoadState {
        DISCOVERED,
        LOADING,
        LOADED,
        ERROR
    }

    public record CatalogEntry(
            String id,
            Path path,
            SoundbankFormat format,
            long sizeBytes,
            LoadState state,
            SoundbankMetadata metadata,
            String errorMessage
    ) {
        public String displayName() {
            if (metadata != null && !metadata.name().isBlank()) return metadata.name();
            return path.getFileName() == null ? id : path.getFileName().toString();
        }
    }

    private final Path rootDir;
    private final Map<String, CatalogEntry> catalog = new ConcurrentHashMap<>();
    private final Map<String, LoadedSoundbank> loaded = new ConcurrentHashMap<>();
    private final ExecutorService loaderExecutor;
    private volatile String defaultSoundbankId;
    private volatile double masterVolume = 0.8;

    public SoundFontManager(Path rootDir) {
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir").toAbsolutePath().normalize();
        this.loaderExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "midipack-soundfont-loader");
            t.setDaemon(true);
            return t;
        });
    }

    public Path rootDirectory() {
        return rootDir;
    }

    /** Scans the soundfonts directory and refreshes lightweight metadata without loading sample audio. */
    public List<CatalogEntry> scan() throws IOException {
        Files.createDirectories(rootDir);
        Set<String> seenIds = new HashSet<>();

        try (Stream<Path> walk = Files.walk(rootDir, 4)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> SoundbankFormat.fromPath(p).isPresent())
                    .sorted()
                    .toList();

            for (Path file : files) {
                String id = idFor(file);
                seenIds.add(id);
                SoundbankFormat fmt = SoundbankFormat.fromPath(file).orElseThrow();
                long size = Files.size(file);
                boolean isLoaded = loaded.containsKey(id);

                try {
                    SoundbankMetadata meta = inspectMetadata(file, fmt);
                    catalog.put(id, new CatalogEntry(
                            id, file, fmt, size,
                            isLoaded ? LoadState.LOADED : LoadState.DISCOVERED,
                            meta, null));
                } catch (Exception e) {
                    catalog.put(id, new CatalogEntry(
                            id, file, fmt, size,
                            LoadState.ERROR,
                            null, safeMessage(e)));
                }
            }
        }

        catalog.keySet().removeIf(id -> !seenIds.contains(id) && !loaded.containsKey(id));
        if (defaultSoundbankId == null || !catalog.containsKey(defaultSoundbankId)) {
            defaultSoundbankId = catalog.values().stream()
                    .filter(e -> e.state() != LoadState.ERROR)
                    .map(CatalogEntry::id)
                    .sorted()
                    .findFirst()
                    .orElse(null);
        }
        return listCatalog();
    }

    /** Registers or imports an external soundbank file into the managed soundfonts directory. */
    public CatalogEntry importFile(Path externalFile, String categorySubdir, boolean copyIntoLibrary) throws IOException {
        Objects.requireNonNull(externalFile, "externalFile");
        if (!Files.isRegularFile(externalFile)) {
            throw new IOException("Soundbank file not found: " + externalFile);
        }
        SoundbankFormat fmt = SoundbankFormat.fromPath(externalFile)
                .orElseThrow(() -> new IllegalArgumentException("Unsupported format (expected .sf2, .sf3, or .sfz)"));

        Path target = externalFile.toAbsolutePath().normalize();
        if (copyIntoLibrary && fmt != SoundbankFormat.SFZ) {
            Path destDir = (categorySubdir == null || categorySubdir.isBlank())
                    ? rootDir
                    : rootDir.resolve(categorySubdir).normalize();
            if (!destDir.startsWith(rootDir)) {
                throw new IllegalArgumentException("Invalid category directory");
            }
            Files.createDirectories(destDir);
            target = destDir.resolve(externalFile.getFileName().toString());
            Files.copy(externalFile, target, StandardCopyOption.REPLACE_EXISTING);
        }

        String id = idFor(target);
        long size = Files.size(target);
        SoundbankMetadata meta = inspectMetadata(target, fmt);
        CatalogEntry entry = new CatalogEntry(id, target, fmt, size,
                loaded.containsKey(id) ? LoadState.LOADED : LoadState.DISCOVERED, meta, null);
        catalog.put(id, entry);
        if (defaultSoundbankId == null) defaultSoundbankId = id;
        return entry;
    }

    public CompletableFuture<LoadedSoundbank> loadAsync(String id) {
        return CompletableFuture.supplyAsync(() -> loadBlocking(id), loaderExecutor);
    }

    public synchronized LoadedSoundbank loadBlocking(String id) {
        Objects.requireNonNull(id, "id");
        LoadedSoundbank existing = loaded.get(id);
        if (existing != null && existing.isOpen()) return existing;

        CatalogEntry entry = catalog.get(id);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown soundbank id: " + id);
        }
        catalog.put(id, new CatalogEntry(entry.id(), entry.path(), entry.format(), entry.sizeBytes(),
                LoadState.LOADING, entry.metadata(), null));
        try {
            SoundbankMetadata meta = entry.metadata() != null
                    ? entry.metadata()
                    : inspectMetadata(entry.path(), entry.format());
            LoadedSoundbank bank = switch (entry.format()) {
                case SF2, SF3 -> GervillLoadedSoundbank.load(id, entry.path(), meta);
                case SFZ -> SfzLoadedSoundbank.load(id, entry.path());
            };
            bank.setMasterVolume(masterVolume);
            loaded.put(id, bank);
            catalog.put(id, new CatalogEntry(id, entry.path(), entry.format(), entry.sizeBytes(),
                    LoadState.LOADED, bank.metadata(), null));
            if (defaultSoundbankId == null) defaultSoundbankId = id;
            return bank;
        } catch (Exception e) {
            catalog.put(id, new CatalogEntry(id, entry.path(), entry.format(), entry.sizeBytes(),
                    LoadState.ERROR, entry.metadata(), safeMessage(e)));
            throw new CompletionException(e);
        }
    }

    public synchronized void unload(String id) {
        LoadedSoundbank bank = loaded.remove(id);
        if (bank != null) {
            bank.close();
        }
        CatalogEntry entry = catalog.get(id);
        if (entry != null && entry.state() == LoadState.LOADED) {
            catalog.put(id, new CatalogEntry(entry.id(), entry.path(), entry.format(),
                    entry.sizeBytes(), LoadState.DISCOVERED, entry.metadata(), null));
        }
    }

    public Optional<LoadedSoundbank> getLoaded(String id) {
        if (id == null) return Optional.empty();
        LoadedSoundbank bank = loaded.get(id);
        return (bank != null && bank.isOpen()) ? Optional.of(bank) : Optional.empty();
    }

    public Optional<CatalogEntry> getCatalogEntry(String id) {
        return Optional.ofNullable(catalog.get(id));
    }

    public List<CatalogEntry> listCatalog() {
        return catalog.values().stream()
                .sorted(Comparator.comparing(CatalogEntry::id))
                .toList();
    }

    public List<LoadedSoundbank> listLoaded() {
        return loaded.values().stream()
                .filter(LoadedSoundbank::isOpen)
                .sorted(Comparator.comparing(LoadedSoundbank::id))
                .toList();
    }

    public Optional<String> defaultSoundbankId() {
        return Optional.ofNullable(defaultSoundbankId);
    }

    public void setDefaultSoundbankId(String id) {
        if (id != null && !catalog.containsKey(id)) {
            throw new IllegalArgumentException("Unknown soundbank id: " + id);
        }
        this.defaultSoundbankId = id;
    }

    public void setMasterVolume(double gain0To1) {
        this.masterVolume = Math.max(0.0, Math.min(1.0, gain0To1));
        for (LoadedSoundbank bank : loaded.values()) {
            bank.setMasterVolume(this.masterVolume);
        }
    }

    public double masterVolume() {
        return masterVolume;
    }

    public void stopAllNotes() {
        for (LoadedSoundbank bank : loaded.values()) {
            bank.stopAll();
        }
    }

    public synchronized void dispose() {
        for (LoadedSoundbank bank : loaded.values()) {
            try { bank.close(); } catch (Exception ignored) {}
        }
        loaded.clear();
        loaderExecutor.shutdownNow();
    }

    private SoundbankMetadata inspectMetadata(Path path, SoundbankFormat fmt) throws IOException {
        return switch (fmt) {
            case SF2, SF3 -> Sf2Inspector.inspect(path);
            case SFZ -> SfzSoundbank.parse(path).metadata();
        };
    }

    private String idFor(Path path) {
        Path norm = path.toAbsolutePath().normalize();
        if (norm.startsWith(rootDir)) {
            return rootDir.relativize(norm).toString().replace('\\', '/');
        }
        return norm.toString().replace('\\', '/');
    }

    private static String safeMessage(Throwable t) {
        Throwable c = t.getCause() != null ? t.getCause() : t;
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }
}
