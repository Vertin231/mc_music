package com.example.midipack.client;

import com.example.midipack.audio.soundfont.LoadedSoundbank;
import com.example.midipack.audio.soundfont.SoundFontManager;
import com.example.midipack.backends.playsound.ClientPlaysoundBackend;
import com.example.midipack.backends.soundfont.SoundFontPlaybackBackend;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.music.midi.MidiImportOptions;
import com.example.midipack.music.midi.UnifiedMidiParser;
import com.example.midipack.music.model.Score;
import com.example.midipack.playback.BackendType;
import com.example.midipack.playback.PartRouting;
import com.example.midipack.playback.RoutingTable;
import com.example.midipack.playback.TimelinePlaybackEngine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Central client-side coordinator owning the SoundFontManager, TimelinePlaybackEngine,
 * loaded Score, and per-track RoutingTable.
 */
public final class ClientMusicController {
    private static SoundFontManager soundFontManager;
    private static SoundFontPlaybackBackend soundFontBackend;
    private static ClientPlaysoundBackend playsoundBackend;
    private static TimelinePlaybackEngine engine;
    private static ScheduledExecutorService auditionScheduler;

    private static volatile BackendType activeBackendType = BackendType.SOUNDFONT;
    private static volatile Score loadedScore;
    private static volatile Path loadedMidiPath;
    private static volatile RoutingTable routingTable;
    private static volatile String statusMessage = "Select a MIDI file or open SoundFont Library.";
    private static volatile int masterVolume = 95; // 0..127
    private static volatile boolean initialized = false;

    private ClientMusicController() {}

    public static synchronized void ensureInitialized() {
        if (initialized) return;
        MinecraftClient client = MinecraftClient.getInstance();
        Path gameDir = client != null ? client.runDirectory.toPath() : Path.of(".");
        Path sfRoot = gameDir.resolve("config").resolve("midipack").resolve("soundfonts").toAbsolutePath().normalize();

        soundFontManager = new SoundFontManager(sfRoot);
        soundFontManager.setMasterVolume(masterVolume / 127.0);
        try {
            soundFontManager.scan();
        } catch (Exception e) {
            statusMessage = "SoundFont folder scan warning: " + safeMessage(e);
        }

        soundFontBackend = new SoundFontPlaybackBackend(soundFontManager);
        playsoundBackend = new ClientPlaysoundBackend((soundId, volume, pitch) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc == null) return;
            mc.execute(() -> {
                Identifier id = Identifier.tryParse(soundId);
                if (id != null) {
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvent.of(id), pitch, volume));
                }
            });
        });

        engine = new TimelinePlaybackEngine(soundFontBackend);
        auditionScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "midipack-audition");
            t.setDaemon(true);
            return t;
        });
        initialized = true;
    }

    public static SoundFontManager soundFontManager() {
        ensureInitialized();
        return soundFontManager;
    }

    public static TimelinePlaybackEngine engine() {
        ensureInitialized();
        return engine;
    }

    public static BackendType activeBackendType() {
        return activeBackendType;
    }

    public static void setActiveBackendType(BackendType type) {
        ensureInitialized();
        Objects.requireNonNull(type, "type");
        activeBackendType = type;
        if (type == BackendType.SOUNDFONT) {
            engine.setBackend(soundFontBackend);
        } else if (type == BackendType.PLAYSOUND) {
            engine.setBackend(playsoundBackend);
        }
        if (loadedScore != null && routingTable != null && type != BackendType.NOTE_BLOCK) {
            engine.load(loadedScore, routingTable);
        }
        statusMessage = "Backend switched to: " + type.displayName();
    }

    public static CompletableFuture<Score> loadLocalMidiAsync(Path midiPath) {
        ensureInitialized();
        statusMessage = "Loading MIDI: " + midiPath.getFileName() + "...";
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!Files.isRegularFile(midiPath)) {
                    throw new IllegalArgumentException("MIDI file not found.");
                }
                Score score = UnifiedMidiParser.parse(midiPath, MidiImportOptions.defaults());
                String defaultSf = soundFontManager.defaultSoundbankId().orElse(null);
                OutOfRangePolicy policy = activeBackendType == BackendType.SOUNDFONT
                        ? OutOfRangePolicy.STRICT
                        : OutOfRangePolicy.OCTAVE_FOLD;
                RoutingTable table = RoutingTable.forScore(score, defaultSf, policy);

                loadedScore = score;
                loadedMidiPath = midiPath;
                routingTable = table;
                if (activeBackendType != BackendType.NOTE_BLOCK) {
                    engine.load(score, table);
                }
                statusMessage = "Loaded: " + score.title() + " (" + score.parts().size()
                        + " parts, " + score.notes().size() + " notes)";
                return score;
            } catch (Exception e) {
                statusMessage = "MIDI load failed: " + safeMessage(e);
                throw new RuntimeException(e);
            }
        });
    }

    public static void playOrResume() {
        ensureInitialized();
        if (loadedScore == null) {
            statusMessage = "Load a MIDI file first.";
            return;
        }
        if (activeBackendType == BackendType.NOTE_BLOCK) {
            statusMessage = "Note Block backend uses World Datapack Play/Stop.";
            return;
        }
        if (activeBackendType == BackendType.SOUNDFONT && soundFontManager.listLoaded().isEmpty()) {
            String def = soundFontManager.defaultSoundbankId().orElse(null);
            if (def != null) {
                statusMessage = "Loading default SoundFont...";
                soundFontManager.loadAsync(def).whenComplete((bank, err) -> {
                    if (err != null) {
                        statusMessage = "SoundFont load failed: " + safeMessage(err);
                    } else {
                        startPlaybackNow();
                    }
                });
                return;
            }
            statusMessage = "No SoundFont loaded. Open SoundFont Library to import/load an SF2/SF3/SFZ.";
            return;
        }
        startPlaybackNow();
    }

    private static void startPlaybackNow() {
        if (engine.state() == TimelinePlaybackEngine.State.PAUSED) {
            engine.resume();
            statusMessage = "Resumed playback.";
        } else {
            engine.load(loadedScore, routingTable);
            engine.play();
            statusMessage = "Playing (" + activeBackendType.displayName() + ").";
        }
    }

    public static void pause() {
        ensureInitialized();
        engine.pause();
        statusMessage = "Paused.";
    }

    public static void stop() {
        ensureInitialized();
        engine.stop();
        statusMessage = "Stopped.";
    }

    public static void seekProgress(double ratio) {
        ensureInitialized();
        if (loadedScore == null) return;
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        long target = Math.round(engine.totalMicros() * clamped);
        engine.seekMicros(target);
    }

    public static void auditionNote(String soundbankId, int bank, int program, int midiNote) {
        ensureInitialized();
        CompletableFuture.runAsync(() -> {
            try {
                LoadedSoundbank loaded = soundFontManager.getLoaded(soundbankId)
                        .orElseGet(() -> soundFontManager.loadBlocking(soundbankId));
                int msb = (bank >> 7) & 0x7F;
                int lsb = bank & 0x7F;
                if (bank == 128) {
                    msb = 128;
                    lsb = 0;
                }
                int ch = bank == 128 ? 9 : 0;
                loaded.selectPreset(ch, msb, lsb, program);
                loaded.noteOn(ch, midiNote, 100);
                auditionScheduler.schedule(() -> loaded.noteOff(ch, midiNote), 450, TimeUnit.MILLISECONDS);
                statusMessage = "Auditioned " + loaded.metadata().name() + " [" + bank + ":" + program + "]";
            } catch (Exception e) {
                statusMessage = "Audition failed: " + safeMessage(e);
            }
        });
    }

    public static void updatePartRouting(PartRouting updated) {
        if (routingTable != null) {
            routingTable.setRoute(updated);
        }
    }

    public static int masterVolume() {
        return masterVolume;
    }

    public static void setMasterVolume(int vol0To127) {
        masterVolume = Math.max(0, Math.min(127, vol0To127));
        if (soundFontManager != null) {
            soundFontManager.setMasterVolume(masterVolume / 127.0);
        }
    }

    public static Score loadedScore() {
        return loadedScore;
    }

    public static Path loadedMidiPath() {
        return loadedMidiPath;
    }

    public static RoutingTable routingTable() {
        return routingTable;
    }

    public static String statusMessage() {
        return statusMessage;
    }

    public static void setStatusMessage(String msg) {
        statusMessage = msg == null ? "" : msg;
    }

    public static synchronized void dispose() {
        if (!initialized) return;
        initialized = false;
        try { if (engine != null) engine.dispose(); } catch (Exception ignored) {}
        try { if (soundFontManager != null) soundFontManager.dispose(); } catch (Exception ignored) {}
        try { if (auditionScheduler != null) auditionScheduler.shutdownNow(); } catch (Exception ignored) {}
    }

    private static String safeMessage(Throwable t) {
        Throwable c = t.getCause() != null ? t.getCause() : t;
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }
}
