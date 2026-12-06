package com.example.midipack.generator.redstone;

import com.example.midipack.instruments.mapping.GmInstrumentCatalog;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.instruments.mapping.PitchMapper;
import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.instruments.mapping.PitchRange;
import com.example.midipack.midi.NoteEvent;
import com.example.midipack.music.model.MidiPitch;
import com.example.midipack.music.model.MusicNote;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;
import net.minecraft.util.math.BlockPos;

import java.util.*;

/**
 * Pure geometric and timing planner for the physical redstone note-block structure.
 * <p>
 * Fixes all 0.1.9 layout and synchronization bugs:
 * <ol>
 *   <li>Every Track + Channel lane receives a synchronized start redstone block at (originX - 1, originY + 1, laneZ).</li>
 *   <li>Chord branches use a transverse redstone dust bus at (x + 1) feeding {@code minecraft:target} blocks at (x + 2)
 *       to reliably power {@code minecraft:note_block}s at (x + 3) with 0 extra tick delay and no branch repeaters.</li>
 *   <li>Indicator redstone lamps sit directly beneath the center bus at (x + 1, originY, laneZ), eliminating crosstalk.</li>
 *   <li>Note stage times align to a global even-game-tick grid so fast ornaments on one lane never cause permanent
 *       cumulative drift against other lanes.</li>
 * </ol>
 */
public final class RedstoneCircuitPlanner {
    public static final int MAX_PARTS = 64;
    public static final int MAX_PHYSICAL_NOTES = 25_000;
    public static final int MAX_PHYSICAL_REPEATERS = 50_000;
    public static final int MAX_CHORD_NOTES = 26;
    public static final int MIN_RETRIGGER_GAME_TICKS = 6; // 300 ms = 3 redstone ticks
    public static final int PHYSICAL_SUSTAIN_INTERVAL = 6;

    public record BlockPlacement(int x, int y, int z, String blockState) {}

    public record LaneSummary(
            PartId partId,
            int z,
            int noteCount,
            int stageCount,
            int repeaterCount,
            int maxQuantizationErrorTicks
    ) {}

    public record Plan(
            BlockPos origin,
            List<BlockPos> startPositions,
            List<BlockPlacement> blocks,
            List<LaneSummary> lanes,
            int maxChordSize,
            int laneSpacing,
            int maxBranchOffset,
            int maxX,
            int totalRepeaters,
            int totalNoteBlocks,
            int outOfRangeNotes,
            int maxTimingQuantizationErrorTicks,
            BlockPos boundingMin,
            BlockPos boundingMax
    ) {
        public String buildSetupScript() {
            StringBuilder sb = new StringBuilder(blocks.size() * 48);
            for (BlockPlacement b : blocks) {
                sb.append("setblock ").append(b.x()).append(' ').append(b.y()).append(' ').append(b.z())
                        .append(' ').append(b.blockState()).append(" keep\n");
            }
            return sb.toString();
        }
    }

    private record PlannedNote(
            int mcTick,
            int track,
            int channel,
            int program,
            int sourceMidiNote,
            int noteBlockPitch
    ) {}

    private RedstoneCircuitPlanner() {}

    public static Plan planFromScore(Score score, BlockPos origin, OutOfRangePolicy pitchPolicy, boolean retriggerSustain) {
        List<NoteEvent> raw = new ArrayList<>(score.notes().size());
        for (MusicNote n : score.notes()) {
            raw.add(new NoteEvent(
                    n.startGameTick(),
                    n.audibleDurationGameTicks(),
                    n.trackIndex(),
                    n.channel(),
                    n.program(),
                    n.midiNote(),
                    n.velocity()
            ));
        }
        return plan(raw, origin, pitchPolicy, retriggerSustain);
    }

    public static Plan plan(List<NoteEvent> events, BlockPos origin, OutOfRangePolicy pitchPolicy, boolean retriggerSustain) {
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("Cannot generate a redstone circuit from an empty score.");
        }
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(pitchPolicy, "pitchPolicy");

        List<NoteEvent> working = retriggerSustain ? expandPhysicalSustain(events) : events;
        if (working.size() > MAX_PHYSICAL_NOTES) {
            throw new IllegalArgumentException("音符盒轨道最多支持 " + MAX_PHYSICAL_NOTES
                    + " 个音符事件；当前包含 " + working.size() + " 个。");
        }

        int[] outOfRangeCounter = {0};
        SortedMap<PartId, NavigableMap<Integer, List<PlannedNote>>> byPartAndTick = new TreeMap<>();
        for (NoteEvent ev : working) {
            PitchMappingResult mapped = PitchMapper.map(ev.midiNote(), PitchRange.VANILLA_NOTEBLOCK, pitchPolicy);
            if (!mapped.inNativeRange()) {
                outOfRangeCounter[0]++;
            }
            if (!mapped.isPlayable()) continue;

            int nbPitch = mapped.mappedMidiNote() - MidiPitch.VANILLA_NOTEBLOCK_MIN;
            PartId pid = new PartId(ev.track(), ev.channel());
            byPartAndTick.computeIfAbsent(pid, ignored -> new TreeMap<>())
                    .computeIfAbsent(ev.mcTick(), ignored -> new ArrayList<>())
                    .add(new PlannedNote(ev.mcTick(), ev.track(), ev.channel(), ev.program(),
                            ev.midiNote(), nbPitch));
        }

        if (byPartAndTick.isEmpty()) {
            throw new IllegalArgumentException("所有音符均被超音域策略过滤，无法生成实体音符盒装置。");
        }
        if (byPartAndTick.size() > MAX_PARTS) {
            throw new IllegalArgumentException("声部数量超过限制：最多支持 " + MAX_PARTS + " 条并行轨道。");
        }

        // First compute aligned redstone tick per lane and deduplicate same-note collisions inside same chord.
        int maxChordSize = 1;
        Map<PartId, NavigableMap<Integer, List<PlannedNote>>> alignedByPart = new TreeMap<>();
        Map<PartId, Integer> maxErrByPart = new HashMap<>();

        for (Map.Entry<PartId, NavigableMap<Integer, List<PlannedNote>>> entry : byPartAndTick.entrySet()) {
            NavigableMap<Integer, List<PlannedNote>> aligned = new TreeMap<>();
            Integer prevAlignedTick = null;
            int maxLaneErr = 0;

            for (Map.Entry<Integer, List<PlannedNote>> tickEntry : entry.getValue().entrySet()) {
                int rawTick = tickEntry.getKey();
                int idealEven = ((rawTick + 1) / 2) * 2;
                int actualTick = (prevAlignedTick == null)
                        ? idealEven
                        : Math.max(prevAlignedTick + MIN_RETRIGGER_GAME_TICKS, idealEven);
                maxLaneErr = Math.max(maxLaneErr, Math.abs(actualTick - rawTick));
                prevAlignedTick = actualTick;

                List<PlannedNote> chord = new ArrayList<>(tickEntry.getValue());
                chord.sort(Comparator.comparingInt(PlannedNote::noteBlockPitch)
                        .thenComparingInt(PlannedNote::program));
                aligned.put(actualTick, chord);
                maxChordSize = Math.max(maxChordSize, chord.size());
            }
            alignedByPart.put(entry.getKey(), aligned);
            maxErrByPart.put(entry.getKey(), maxLaneErr);
        }

        if (maxChordSize > MAX_CHORD_NOTES) {
            throw new IllegalArgumentException("单个同时发声的和弦最多支持 " + MAX_CHORD_NOTES
                    + " 个音符；当前和弦包含 " + maxChordSize + " 个。");
        }

        int maxBranchOffset = chordMaxOffset(maxChordSize);
        int laneSpacing = maxBranchOffset * 2 + 2;

        List<BlockPos> startPositions = new ArrayList<>(alignedByPart.size());
        List<BlockPlacement> blocks = new ArrayList<>();
        List<LaneSummary> lanes = new ArrayList<>(alignedByPart.size());

        int totalRepeaters = 0;
        int totalNoteBlocks = 0;
        int maxX = origin.getX();
        int maxTimingErr = 0;
        int laneIndex = 0;

        for (Map.Entry<PartId, NavigableMap<Integer, List<PlannedNote>>> entry : alignedByPart.entrySet()) {
            PartId pid = entry.getKey();
            int z = origin.getZ() + laneIndex * laneSpacing;
            startPositions.add(new BlockPos(origin.getX() - 1, origin.getY() + 1, z));

            int repeaterX = origin.getX();
            Integer prevTick = null;
            int laneRepeaters = 0;
            int laneStages = 0;
            int laneNotes = 0;

            for (Map.Entry<Integer, List<PlannedNote>> evEntry : entry.getValue().entrySet()) {
                int tick = evEntry.getKey();
                List<PlannedNote> chord = evEntry.getValue();
                List<Integer> delays = (prevTick == null)
                        ? initialDelays(tick)
                        : repeaterDelays(tick - prevTick);

                for (int i = 0; i < delays.size(); i++) {
                    List<PlannedNote> stageNotes = (i == delays.size() - 1) ? chord : List.of();
                    int stageWidth = appendStage(blocks, repeaterX, origin.getY(), z, delays.get(i), stageNotes);
                    repeaterX += stageWidth;
                    laneRepeaters++;
                    laneStages++;
                }
                laneNotes += chord.size();
                prevTick = tick;
            }

            totalRepeaters += laneRepeaters;
            totalNoteBlocks += laneNotes;
            maxX = Math.max(maxX, repeaterX);
            int laneErr = maxErrByPart.getOrDefault(pid, 0);
            maxTimingErr = Math.max(maxTimingErr, laneErr);
            lanes.add(new LaneSummary(pid, z, laneNotes, laneStages, laneRepeaters, laneErr));
            laneIndex++;
        }

        if (totalRepeaters > MAX_PHYSICAL_REPEATERS) {
            throw new IllegalArgumentException("实体红石线路需要的中继器超过安全上限 "
                    + MAX_PHYSICAL_REPEATERS + " 个（当前需要 " + totalRepeaters + " 个）。");
        }

        BlockPos minBound = new BlockPos(origin.getX() - 1, origin.getY() - 1, origin.getZ() - maxBranchOffset);
        BlockPos maxBound = new BlockPos(maxX, origin.getY() + 2,
                origin.getZ() + Math.max(0, laneIndex - 1) * laneSpacing + maxBranchOffset);

        return new Plan(
                origin,
                List.copyOf(startPositions),
                List.copyOf(blocks),
                List.copyOf(lanes),
                maxChordSize,
                laneSpacing,
                maxBranchOffset,
                maxX,
                totalRepeaters,
                totalNoteBlocks,
                outOfRangeCounter[0],
                maxTimingErr,
                minBound,
                maxBound
        );
    }

    private static List<NoteEvent> expandPhysicalSustain(List<NoteEvent> events) {
        List<NoteEvent> expanded = new ArrayList<>();
        for (NoteEvent note : events) {
            expanded.add(note);
            long end = (long) note.mcTick() + Math.max(1, note.durationTicks());
            for (long tick = (long) note.mcTick() + PHYSICAL_SUSTAIN_INTERVAL;
                 tick < end; tick += PHYSICAL_SUSTAIN_INTERVAL) {
                if (expanded.size() >= MAX_PHYSICAL_NOTES) {
                    throw new IllegalArgumentException("延音重触发后事件数超过实体音符盒安全上限 " + MAX_PHYSICAL_NOTES + "。");
                }
                expanded.add(new NoteEvent((int) tick, 1, note.track(), note.channel(), note.program(),
                        note.midiNote(), note.velocity()));
            }
        }
        return expanded;
    }

    /** First stage always includes at least 1 repeater (2 game ticks) + any initial rest before tick 0. */
    private static List<Integer> initialDelays(int firstAlignedEvenTick) {
        if (firstAlignedEvenTick <= 0) return List.of(1);
        List<Integer> delays = new ArrayList<>();
        delays.add(1);
        delays.addAll(repeaterDelays(firstAlignedEvenTick));
        return delays;
    }

    private static List<Integer> repeaterDelays(int evenGameTicks) {
        List<Integer> delays = new ArrayList<>();
        int remaining = Math.max(2, evenGameTicks);
        while (remaining > 8) {
            delays.add(4);
            remaining -= 8;
        }
        delays.add(Math.max(1, remaining / 2));
        return delays;
    }

    /** Offset starts at +/- 2 so center spine (z) has 1-block air isolation from Target couplers. */
    private static int chordMaxOffset(int chordSize) {
        if (chordSize <= 0) return 0;
        return ((chordSize + 1) / 2) + 1;
    }

    private static int appendStage(List<BlockPlacement> out, int x, int y, int z,
                                   int delay, List<PlannedNote> chord) {
        out.add(new BlockPlacement(x, y, z, "minecraft:stone"));
        out.add(new BlockPlacement(x, y + 1, z, "minecraft:repeater[delay=" + delay + ",facing=east]"));

        if (chord.isEmpty()) {
            for (int dx = 1; dx <= 2; dx++) {
                out.add(new BlockPlacement(x + dx, y, z, "minecraft:stone"));
                out.add(new BlockPlacement(x + dx, y + 1, z, "minecraft:redstone_wire"));
            }
            return 3;
        }

        // Indicator lamp sits directly beneath the energized dust at (x + 1, y, z).
        out.add(new BlockPlacement(x + 1, y, z, "minecraft:redstone_lamp"));
        out.add(new BlockPlacement(x + 1, y + 1, z, "minecraft:redstone_wire"));

        int minBranchZ = z;
        int maxBranchZ = z;
        List<Integer> branchZs = new ArrayList<>(chord.size());
        for (int i = 0; i < chord.size(); i++) {
            int offset = (i / 2) + 2;
            int bz = z + ((i % 2 == 0) ? offset : -offset);
            branchZs.add(bz);
            minBranchZ = Math.min(minBranchZ, bz);
            maxBranchZ = Math.max(maxBranchZ, bz);
        }

        // Transverse dust bus at (x + 1, y + 1, minBranchZ..maxBranchZ)
        for (int bz = minBranchZ; bz <= maxBranchZ; bz++) {
            if (bz == z) continue;
            out.add(new BlockPlacement(x + 1, y, bz, "minecraft:stone"));
            out.add(new BlockPlacement(x + 1, y + 1, bz, "minecraft:redstone_wire"));
        }

        // Continue center spine straight East at (x + 2..3, y + 1, z)
        for (int dx = 2; dx <= 3; dx++) {
            out.add(new BlockPlacement(x + dx, y, z, "minecraft:stone"));
            out.add(new BlockPlacement(x + dx, y + 1, z, "minecraft:redstone_wire"));
        }

        // Branch Target couplers at x + 2 and Note Blocks at x + 3 (no branch repeaters).
        for (int i = 0; i < chord.size(); i++) {
            PlannedNote note = chord.get(i);
            int bz = branchZs.get(i);
            String instrument = GmInstrumentCatalog.toVanillaNoteBlockInstrument(
                    note.channel(), note.program(), note.sourceMidiNote());
            String baseBlock = GmInstrumentCatalog.vanillaBaseBlock(instrument);

            // Target block pulls adjacent dust into itself and powers the Note Block at x + 3.
            out.add(new BlockPlacement(x + 2, y, bz, "minecraft:stone"));
            out.add(new BlockPlacement(x + 2, y + 1, bz, "minecraft:target"));

            if (isGravityBlock(baseBlock)) {
                out.add(new BlockPlacement(x + 3, y - 1, bz, "minecraft:stone"));
            }
            out.add(new BlockPlacement(x + 3, y, bz, baseBlock));
            out.add(new BlockPlacement(x + 3, y + 1, bz,
                    "minecraft:note_block[instrument=" + instrument + ",note="
                            + note.noteBlockPitch() + ",powered=false]"));
        }

        return 4;
    }

    private static boolean isGravityBlock(String blockId) {
        return "minecraft:sand".equals(blockId)
                || "minecraft:gravel".equals(blockId)
                || "minecraft:red_sand".equals(blockId);
    }
}
