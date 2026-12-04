package com.example.midipack.audio.soundfont;

import com.example.midipack.instruments.mapping.PitchRange;
import com.example.midipack.music.model.MidiPitch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java SFZ text definition parser supporting &lt;global&gt;, &lt;group&gt;, &lt;region&gt;,
 * key/velocity zones, default_path, loop_mode, tune, volume, and release envelope opcodes.
 */
public final class SfzSoundbank {
    private static final Pattern HEADER_OR_OPCODE = Pattern.compile(
            "<(global|group|region|control)>|([a-zA-Z0-9_]+)=([^<\\r\\n]+?)(?=\\s+[a-zA-Z0-9_]+=|\\s*<|$)");
    private static final Pattern NOTE_NAME_PATTERN = Pattern.compile("^([a-gA-G])([#b]?)(-?\\d+)$");

    public record Region(
            Path samplePath,
            int loKey,
            int hiKey,
            int pitchKeyCenter,
            int loVel,
            int hiVel,
            int tuneCents,
            double volumeDb,
            double releaseSeconds,
            String loopMode,
            long loopStart,
            long loopEnd
    ) {
        public boolean matches(int midiNote, int velocity) {
            return midiNote >= loKey && midiNote <= hiKey && velocity >= loVel && velocity <= hiVel;
        }
    }

    private final Path sfzPath;
    private final SoundbankMetadata metadata;
    private final List<Region> regions;

    private SfzSoundbank(Path sfzPath, SoundbankMetadata metadata, List<Region> regions) {
        this.sfzPath = sfzPath;
        this.metadata = metadata;
        this.regions = List.copyOf(regions);
    }

    public Path path() {
        return sfzPath;
    }

    public SoundbankMetadata metadata() {
        return metadata;
    }

    public List<Region> regions() {
        return regions;
    }

    public Optional<Region> findRegion(int midiNote, int velocity) {
        for (Region r : regions) {
            if (r.matches(midiNote, velocity)) return Optional.of(r);
        }
        return Optional.empty();
    }

    public static SfzSoundbank parse(Path sfzPath) throws IOException {
        String raw = Files.readString(sfzPath, StandardCharsets.UTF_8);
        Path baseDir = sfzPath.toAbsolutePath().normalize().getParent();
        if (baseDir == null) baseDir = Path.of(".").toAbsolutePath().normalize();

        // Strip // comments line by line
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (String line : raw.split("\\R")) {
            int comment = line.indexOf("//");
            cleaned.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }

        Map<String, String> controlOps = new HashMap<>();
        Map<String, String> globalOps = new HashMap<>();
        Map<String, String> groupOps = new HashMap<>();
        Map<String, String> regionOps = null;
        String currentSection = "global";

        List<Region> parsedRegions = new ArrayList<>();
        Matcher m = HEADER_OR_OPCODE.matcher(cleaned.toString());
        while (m.find()) {
            String header = m.group(1);
            if (header != null) {
                if ("region".equals(currentSection) && regionOps != null) {
                    buildRegion(baseDir, controlOps, globalOps, groupOps, regionOps).ifPresent(parsedRegions::add);
                }
                currentSection = header.toLowerCase(Locale.ROOT);
                switch (currentSection) {
                    case "group" -> {
                        groupOps.clear();
                        regionOps = null;
                    }
                    case "region" -> regionOps = new HashMap<>();
                    case "global" -> {
                        globalOps.clear();
                        groupOps.clear();
                        regionOps = null;
                    }
                    default -> regionOps = null;
                }
            } else {
                String key = m.group(2).toLowerCase(Locale.ROOT).trim();
                String val = m.group(3).trim();
                switch (currentSection) {
                    case "control" -> controlOps.put(key, val);
                    case "global" -> globalOps.put(key, val);
                    case "group" -> groupOps.put(key, val);
                    case "region" -> {
                        if (regionOps != null) regionOps.put(key, val);
                    }
                }
            }
        }
        if ("region".equals(currentSection) && regionOps != null) {
            buildRegion(baseDir, controlOps, globalOps, groupOps, regionOps).ifPresent(parsedRegions::add);
        }

        if (parsedRegions.isEmpty()) {
            throw new IOException("No valid <region> with sample= found in SFZ: " + sfzPath.getFileName());
        }

        int minKey = parsedRegions.stream().mapToInt(Region::loKey).min().orElse(0);
        int maxKey = parsedRegions.stream().mapToInt(Region::hiKey).max().orElse(127);
        boolean velLayers = parsedRegions.stream().anyMatch(r -> r.loVel() > 0 || r.hiVel() < 127);

        String displayName = sfzPath.getFileName().toString().replaceFirst("(?i)\\.sfz$", "");
        PresetMetadata preset = new PresetMetadata(
                0, 0, displayName,
                new PitchRange(minKey, maxKey),
                PitchRange.FULL_MIDI,
                velLayers,
                parsedRegions.size()
        );
        SoundbankMetadata meta = new SoundbankMetadata(
                SoundbankFormat.SFZ,
                displayName,
                "",
                "",
                "SFZ regions: " + parsedRegions.size(),
                1, 0,
                parsedRegions.size(),
                List.of(preset)
        );
        return new SfzSoundbank(sfzPath, meta, parsedRegions);
    }

    private static Optional<Region> buildRegion(Path baseDir, Map<String, String> control,
                                                Map<String, String> global, Map<String, String> group,
                                                Map<String, String> region) {
        Map<String, String> merged = new HashMap<>(global);
        merged.putAll(group);
        merged.putAll(region);
        String sample = merged.get("sample");
        if (sample == null || sample.isBlank() || sample.startsWith("*")) {
            return Optional.empty();
        }
        String defaultPath = merged.getOrDefault("default_path", control.getOrDefault("default_path", ""));
        String normalizedSample = (defaultPath + sample).replace('\\', '/');
        Path samplePath = baseDir.resolve(normalizedSample).normalize();

        int loKey = 0;
        int hiKey = 127;
        int pitchCenter = 60;
        if (merged.containsKey("key")) {
            int k = parseMidiKey(merged.get("key"), 60);
            loKey = k;
            hiKey = k;
            pitchCenter = k;
        }
        if (merged.containsKey("lokey")) loKey = parseMidiKey(merged.get("lokey"), loKey);
        if (merged.containsKey("hikey")) hiKey = parseMidiKey(merged.get("hikey"), hiKey);
        if (merged.containsKey("pitch_keycenter")) {
            pitchCenter = parseMidiKey(merged.get("pitch_keycenter"), pitchCenter);
        } else if (!merged.containsKey("key")) {
            pitchCenter = loKey;
        }
        loKey = Math.max(0, Math.min(127, loKey));
        hiKey = Math.max(loKey, Math.min(127, hiKey));
        pitchCenter = Math.max(0, Math.min(127, pitchCenter));

        int loVel = parseIntClamped(merged.get("lovel"), 0, 0, 127);
        int hiVel = parseIntClamped(merged.get("hivel"), 127, loVel, 127);
        int tune = parseIntClamped(merged.get("tune"), 0, -2400, 2400);
        double volumeDb = parseDouble(merged.get("volume"), 0.0);
        double release = Math.max(0.01, parseDouble(merged.get("ampeg_release"), 0.25));
        String loopMode = merged.getOrDefault("loop_mode", "no_loop").toLowerCase(Locale.ROOT);
        long loopStart = Math.max(0L, (long) parseDouble(merged.get("loop_start"), 0.0));
        long loopEnd = Math.max(0L, (long) parseDouble(merged.get("loop_end"), 0.0));

        return Optional.of(new Region(
                samplePath, loKey, hiKey, pitchCenter, loVel, hiVel,
                tune, volumeDb, release, loopMode, loopStart, loopEnd
        ));
    }

    static int parseMidiKey(String token, int fallback) {
        if (token == null || token.isBlank()) return fallback;
        String t = token.trim();
        try {
            int val = Integer.parseInt(t);
            MidiPitch.validate(val);
            return val;
        } catch (NumberFormatException ignored) {}

        Matcher m = NOTE_NAME_PATTERN.matcher(t);
        if (m.matches()) {
            int semitone = switch (Character.toUpperCase(m.group(1).charAt(0))) {
                case 'C' -> 0;
                case 'D' -> 2;
                case 'E' -> 4;
                case 'F' -> 5;
                case 'G' -> 7;
                case 'A' -> 9;
                case 'B' -> 11;
                default -> 0;
            };
            String acc = m.group(2);
            if ("#".equals(acc)) semitone++;
            else if ("b".equals(acc)) semitone--;
            int octave = Integer.parseInt(m.group(3));
            int midi = (octave + 1) * 12 + semitone;
            return Math.max(0, Math.min(127, midi));
        }
        return fallback;
    }

    private static int parseIntClamped(String val, int def, int min, int max) {
        if (val == null) return def;
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(val.trim())));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double parseDouble(String val, double def) {
        if (val == null) return def;
        try {
            return Double.parseDouble(val.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
