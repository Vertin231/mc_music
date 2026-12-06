package com.example.midipack.generator;

import com.example.midipack.generator.redstone.RedstoneCircuitPlanner;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.midi.NoteEvent;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RedstoneAndDatapackTest {

    @Test
    void multiLaneStartsAllLanesAndConnectsChordsViaTargetWithoutBranchRepeaters(@TempDir Path tempDir) throws Exception {
        BlockPos origin = new BlockPos(100, 64, 200);
        // Lane 0 (Track 0, Ch 0): C major triad at tick 0, then repeated C4 at tick 6, then D4 at tick 12
        // Lane 1 (Track 1, Ch 1): Snare drum (sand base block!) at tick 0, plus high C6 (out of range -> folded) at tick 12
        List<NoteEvent> events = List.of(
                new NoteEvent(0, 4, 0, 0, 0, 60, 100),
                new NoteEvent(0, 4, 0, 0, 0, 64, 100),
                new NoteEvent(0, 4, 0, 0, 0, 67, 100),
                new NoteEvent(6, 4, 0, 0, 0, 60, 95),
                new NoteEvent(12, 4, 0, 0, 0, 62, 90),
                new NoteEvent(0, 2, 1, 9, 0, 38, 120),   // Snare -> minecraft:sand base
                new NoteEvent(12, 4, 1, 1, 80, 84, 110)  // Lead square (bit) + C6 folded -> C5
        );

        DatapackGenerator.GenerationReport report = DatapackGenerator.generateDetailed(
                tempDir, "redstone_verify", events,
                DatapackGenerator.Backend.NOTE_BLOCK, origin, OutOfRangePolicy.OCTAVE_FOLD, false);

        RedstoneCircuitPlanner.Plan plan = report.redstonePlan();
        assertNotNull(plan);
        assertEquals(3, plan.lanes().size()); // (0,0), (1,1), (1,9)
        assertEquals(3, plan.startPositions().size());
        assertTrue(report.outOfRangeNotes() >= 1);

        // Verify no branch repeaters are placed: all repeaters must sit exclusively on the lane center spine z!
        Set<Integer> laneZs = new HashSet<>();
        for (var l : plan.lanes()) laneZs.add(l.z());
        for (var b : plan.blocks()) {
            if (b.blockState().startsWith("minecraft:repeater")) {
                assertTrue(laneZs.contains(b.z()), "Branch repeater found off center spine at z=" + b.z());
            }
        }

        // Verify Target couplers exist adjacent to every Note Block (at x-1) and dust exists at x-2
        Map<String, String> blockMap = new HashMap<>();
        for (var b : plan.blocks()) {
            blockMap.put(b.x() + "," + b.y() + "," + b.z(), b.blockState());
        }
        int noteBlocksChecked = 0;
        for (var b : plan.blocks()) {
            if (b.blockState().startsWith("minecraft:note_block")) {
                noteBlocksChecked++;
                assertEquals("minecraft:target", blockMap.get((b.x() - 1) + "," + b.y() + "," + b.z()));
                assertEquals("minecraft:redstone_wire", blockMap.get((b.x() - 2) + "," + b.y() + "," + b.z()));
                // Ensure nothing sits directly on top of the note block (would mute it!)
                assertNull(blockMap.get(b.x() + "," + (b.y() + 1) + "," + b.z()));
                // If base block is sand (snare), stone support exists at y-2 relative to note_block (y-1 relative to base)
                if ("minecraft:sand".equals(blockMap.get(b.x() + "," + (b.y() - 1) + "," + b.z()))) {
                    assertEquals("minecraft:stone", blockMap.get(b.x() + "," + (b.y() - 2) + "," + b.z()));
                }
            }
        }
        assertEquals(7, noteBlocksChecked);

        // Verify play.mcfunction, tick.mcfunction, and stop.mcfunction touch ALL 3 lane start positions
        Path funcs = tempDir.resolve(report.namespace()).resolve("data").resolve(report.namespace()).resolve("functions");
        String playMc = Files.readString(funcs.resolve("play.mcfunction"));
        String tickMc = Files.readString(funcs.resolve("tick.mcfunction"));
        String stopMc = Files.readString(funcs.resolve("stop.mcfunction"));
        for (BlockPos startPos : plan.startPositions()) {
            String coords = startPos.getX() + " " + startPos.getY() + " " + startPos.getZ();
            assertTrue(playMc.contains("setblock " + coords + " minecraft:redstone_block replace"));
            assertTrue(tickMc.contains("setblock " + coords + " minecraft:air replace"));
            assertTrue(stopMc.contains("setblock " + coords + " minecraft:air replace"));
        }
    }

    @Test
    void fastOrnamentDoesNotCauseCumulativeCrossLaneDriftAndSupportsDenseChords() {
        BlockPos origin = new BlockPos(0, 64, 0);
        List<NoteEvent> events = new ArrayList<>();
        // Lane 0 has a fast 3-tick ornament at tick 3 before a steady beat at tick 20
        events.add(new NoteEvent(0, 1, 0, 0, 0, 60, 100));
        events.add(new NoteEvent(3, 1, 0, 0, 0, 62, 100)); // pushed to tick 6
        events.add(new NoteEvent(20, 1, 0, 0, 0, 64, 100)); // must snap back to exact global tick 20!

        // Lane 1 has a dense 16-note chord at tick 0 and beat at tick 20
        for (int i = 0; i < 16; i++) {
            events.add(new NoteEvent(0, 1, 1, 1, 0, 54 + i, 100));
        }
        events.add(new NoteEvent(20, 1, 1, 1, 0, 64, 100));

        RedstoneCircuitPlanner.Plan plan = RedstoneCircuitPlanner.plan(
                events, origin, OutOfRangePolicy.STRICT, false);

        assertEquals(16, plan.maxChordSize());
        assertEquals(2, plan.lanes().size());
        // Lane 0 max error is 3 ticks (from tick 3 -> tick 6), NOT propagated to tick 20!
        assertEquals(3, plan.lanes().get(0).maxQuantizationErrorTicks());
        // Lane spacing leaves at least 1 air block between lanes
        assertTrue(plan.laneSpacing() >= plan.maxBranchOffset() * 2 + 2);
    }

    @Test
    void playsoundDatapackGeneratesBinaryDispatchAndExtendedInstruments(@TempDir Path tempDir) throws Exception {
        List<NoteEvent> events = List.of(
                new NoteEvent(0, 12, 0, 0, 80, 60, 100),  // Square lead -> bit
                new NoteEvent(600, 4, 0, 0, 105, 84, 80)  // Banjo + C6 folded
        );
        DatapackGenerator.GenerationReport report = DatapackGenerator.generateDetailed(
                tempDir, "ps_test", events, DatapackGenerator.Backend.PLAYSOUND,
                BlockPos.ORIGIN, OutOfRangePolicy.OCTAVE_FOLD, false);

        assertEquals(1, report.outOfRangeNotes());
        Path funcs = tempDir.resolve(report.namespace()).resolve("data").resolve(report.namespace()).resolve("functions");
        String t0 = Files.readString(funcs.resolve("notes/t_0.mcfunction"));
        String t600 = Files.readString(funcs.resolve("notes/t_600.mcfunction"));
        assertTrue(t0.contains("minecraft:block.note_block.bit"));
        assertTrue(t600.contains("minecraft:block.note_block.banjo"));
        assertTrue(Files.exists(funcs.resolve("dispatch/n_0.mcfunction")));
    }
}
