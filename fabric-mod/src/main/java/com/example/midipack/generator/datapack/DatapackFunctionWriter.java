package com.example.midipack.generator.datapack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Shared Minecraft 1.20.4 (pack_format 26) datapack writer with balanced binary-tree tick dispatch.
 */
public final class DatapackFunctionWriter {
    public static final int PACK_FORMAT_1_20_4 = 26;
    private static final int DISPATCH_SEGMENT_TICKS = 256;

    private DatapackFunctionWriter() {}

    public static String sanitizeNamespace(String sourceName, String suffix) {
        String slug = (sourceName == null ? "" : sourceName).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_]", "_")
                .replaceAll("_+", "_");
        if (slug.isBlank()) slug = "song";
        if (!Character.isLetter(slug.charAt(0)) && slug.charAt(0) != '_') slug = "song_" + slug;
        int maxSlug = Math.max(1, 64 - 5 - suffix.length());
        if (slug.length() > maxSlug) slug = slug.substring(0, maxSlug);
        String ns = "midi_" + slug + suffix;
        return ns.length() > 64 ? ns.substring(0, 64) : ns;
    }

    public static String objective(String namespace) {
        return "mt_" + String.format(Locale.ROOT, "%08x", namespace.hashCode());
    }

    public static String playingObjective(String namespace) {
        return objective(namespace) + "p";
    }

    public static void writePackScaffold(Path datapacksDir, String namespace, String description) throws IOException {
        Path root = datapacksDir.resolve(namespace).normalize();
        if (!root.startsWith(datapacksDir.normalize())) {
            throw new IllegalArgumentException("Invalid datapack path.");
        }
        Path functions = root.resolve("data").resolve(namespace).resolve("functions");
        Files.createDirectories(functions.resolve("notes"));
        Files.createDirectories(functions.resolve("dispatch"));
        Files.createDirectories(root.resolve("data/minecraft/tags/functions"));

        write(root.resolve("pack.mcmeta"), """
                {
                  "pack": {
                    "pack_format": %d,
                    "description": "%s"
                  }
                }
                """.formatted(PACK_FORMAT_1_20_4, description.replace("\"", "'")));
        write(root.resolve("data/minecraft/tags/functions/load.json"),
                "{\"values\":[\"" + namespace + ":load\"]}");
        write(root.resolve("data/minecraft/tags/functions/tick.json"),
                "{\"values\":[\"" + namespace + ":tick\"]}");
    }

    public static void writeDispatchTree(Path functions, String namespace,
                                        NavigableMap<Integer, List<String>> commands,
                                        String scoreHolder, String objective) throws IOException {
        if (commands.isEmpty()) {
            write(functions.resolve("dispatch.mcfunction"), "");
            return;
        }

        NavigableMap<Integer, List<Integer>> segmentTicks = new TreeMap<>();
        for (int tick : commands.keySet()) {
            segmentTicks.computeIfAbsent(tick / DISPATCH_SEGMENT_TICKS, ignored -> new ArrayList<>()).add(tick);
        }

        for (Map.Entry<Integer, List<Integer>> segment : segmentTicks.entrySet()) {
            List<String> lines = new ArrayList<>();
            for (int tick : segment.getValue()) {
                lines.add("execute if score " + scoreHolder + " " + objective + " matches "
                        + tick + " run function " + namespace + ":notes/t_" + tick);
            }
            write(functions.resolve("dispatch/s_" + segment.getKey() + ".mcfunction"),
                    String.join("\n", lines) + "\n");
        }

        List<Integer> segmentIds = new ArrayList<>(segmentTicks.keySet());
        int[] nextNodeId = {0};
        String rootTarget = buildDispatchNode(functions, namespace, segmentIds, scoreHolder, objective, nextNodeId);
        int minTick = segmentIds.get(0) * DISPATCH_SEGMENT_TICKS;
        int maxTick = segmentIds.get(segmentIds.size() - 1) * DISPATCH_SEGMENT_TICKS + DISPATCH_SEGMENT_TICKS - 1;
        write(functions.resolve("dispatch.mcfunction"),
                "execute if score " + scoreHolder + " " + objective + " matches "
                        + minTick + ".." + maxTick + " run " + rootTarget + "\n");

        for (Map.Entry<Integer, List<String>> entry : commands.entrySet()) {
            write(functions.resolve("notes/t_" + entry.getKey() + ".mcfunction"),
                    String.join("\n", entry.getValue()) + "\n");
        }
    }

    private static String buildDispatchNode(Path functions, String namespace, List<Integer> segments,
                                            String scoreHolder, String objective, int[] nextNodeId) throws IOException {
        if (segments.size() == 1) {
            return "function " + namespace + ":dispatch/s_" + segments.get(0);
        }
        int middle = segments.size() / 2;
        int pivot = segments.get(middle);
        int pivotStart = pivot * DISPATCH_SEGMENT_TICKS;
        int pivotEnd = pivotStart + DISPATCH_SEGMENT_TICKS - 1;
        int nodeId = nextNodeId[0]++;
        List<String> lines = new ArrayList<>();

        if (middle > 0) {
            String left = buildDispatchNode(functions, namespace, segments.subList(0, middle),
                    scoreHolder, objective, nextNodeId);
            int leftStart = segments.get(0) * DISPATCH_SEGMENT_TICKS;
            lines.add("execute if score " + scoreHolder + " " + objective + " matches "
                    + leftStart + ".." + (pivotStart - 1) + " run " + left);
        }
        lines.add("execute if score " + scoreHolder + " " + objective + " matches "
                + pivotStart + ".." + pivotEnd + " run function " + namespace + ":dispatch/s_" + pivot);
        if (middle + 1 < segments.size()) {
            String right = buildDispatchNode(functions, namespace, segments.subList(middle + 1, segments.size()),
                    scoreHolder, objective, nextNodeId);
            int rightEnd = segments.get(segments.size() - 1) * DISPATCH_SEGMENT_TICKS + DISPATCH_SEGMENT_TICKS - 1;
            lines.add("execute if score " + scoreHolder + " " + objective + " matches "
                    + (pivotEnd + 1) + ".." + rightEnd + " run " + right);
        }

        write(functions.resolve("dispatch/n_" + nodeId + ".mcfunction"), String.join("\n", lines) + "\n");
        return "function " + namespace + ":dispatch/n_" + nodeId;
    }

    public static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
