package com.example.midipack;

import com.example.midipack.generator.DatapackGenerator;
import com.example.midipack.generator.redstone.RedstoneCircuitPlanner;
import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.midi.MidiParser;
import com.example.midipack.midi.NoteEvent;
import com.example.midipack.music.midi.MidiImportOptions;
import com.example.midipack.music.midi.UnifiedMidiParser;
import com.example.midipack.music.model.Score;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class MidiPackMod implements ModInitializer {
    public static final Identifier UPLOAD_ID = new Identifier("midipack", "upload_midi");
    public static final Identifier ACTION_ID = new Identifier("midipack", "player_action");
    public static final int MAX_MIDI_BYTES = 512 * 1024;

    @Override
    public void onInitialize() {
        ServerPlayNetworking.registerGlobalReceiver(UPLOAD_ID, (server, player, handler, buf, responseSender) -> {
            String filename = buf.readString(128);
            BlockPos origin = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
            byte[] bytes = buf.readByteArray(MAX_MIDI_BYTES);
            server.execute(() -> importMidi(server, player, filename, bytes, origin));
        });
        ServerPlayNetworking.registerGlobalReceiver(ACTION_ID, (server, player, handler, buf, responseSender) -> {
            String namespace = buf.readString(64), action = buf.readString(16);
            server.execute(() -> handleAction(server, player, namespace, action));
        });
    }

    private static void handleAction(MinecraftServer server, ServerPlayerEntity player, String ns, String action) {
        if (!player.hasPermissionLevel(2)) {
            player.sendMessage(Text.literal("需要管理员权限才能控制 MIDI 数据包。"), false);
            return;
        }
        if (!ns.matches("[a-z0-9_]{1,64}") || !(action.equals("play") || action.equals("stop"))) {
            player.sendMessage(Text.literal("无效的播放请求。"), false);
            return;
        }
        var source = ns.endsWith("_blocks") ? server.getCommandSource() : player.getCommandSource();
        server.getCommandManager().executeWithPrefix(source, "function " + ns + ":" + action);
    }

    private static void importMidi(MinecraftServer server, ServerPlayerEntity player,
                                   String filename, byte[] bytes, BlockPos origin) {
        if (!player.hasPermissionLevel(2)) {
            player.sendMessage(Text.literal("需要管理员权限才能导入 MIDI。"), false);
            return;
        }
        if (bytes.length < 14 || bytes.length > MAX_MIDI_BYTES || bytes[0] != 'M'
                || bytes[1] != 'T' || bytes[2] != 'h' || bytes[3] != 'd') {
            player.sendMessage(Text.literal("文件头无效、文件为空或超过 512 KiB。"), false);
            return;
        }
        String normalized = filename == null ? "" : filename.replace('\\', '/');
        int separator = normalized.lastIndexOf('/');
        String safeName = separator >= 0 ? normalized.substring(separator + 1) : normalized;
        if (safeName.isBlank() || safeName.equals(".") || safeName.equals("..") || safeName.length() > 128) {
            player.sendMessage(Text.literal("非法文件名。"), false);
            return;
        }
        String lower = safeName.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".mid") && !lower.endsWith(".midi")) {
            player.sendMessage(Text.literal("只支持 .mid / .midi 文件。"), false);
            return;
        }

        final Path midiFile;
        try {
            Path worldRoot = server.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
            Path dir = worldRoot.resolve("midi_import").normalize();
            Files.createDirectories(dir);
            midiFile = dir.resolve(safeName).normalize();
            if (!midiFile.startsWith(dir)) throw new IllegalArgumentException("非法文件名");
            Files.write(midiFile, bytes);
        } catch (Exception e) {
            player.sendMessage(Text.literal("保存 MIDI 失败：" + safeMessage(e)), false);
            return;
        }

        CompletableFuture.supplyAsync(() -> {
            try {
                Score score = UnifiedMidiParser.parse(midiFile, MidiImportOptions.forDatapackCompatibility());
                List<NoteEvent> events = MidiParser.toLegacyEvents(score);
                RedstoneCircuitPlanner.Plan plan = RedstoneCircuitPlanner.plan(
                        events, origin, OutOfRangePolicy.OCTAVE_FOLD, false);
                return new ParsedImport(score, events, plan);
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }).whenComplete((result, error) -> server.execute(() -> {
            if (error != null) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                player.sendMessage(Text.literal("MIDI 解析/布局规划失败：" + safeMessage(cause)), false);
                return;
            }
            if (!validPlacement(server, origin, result.plan(), player)) return;
            generateDatapacks(server, player, safeName, result.events(), origin);
        }));
    }

    private record ParsedImport(Score score, List<NoteEvent> events, RedstoneCircuitPlanner.Plan plan) {}

    private static boolean validPlacement(MinecraftServer server, BlockPos origin,
                                          RedstoneCircuitPlanner.Plan plan, ServerPlayerEntity player) {
        var world = server.getOverworld();
        if (origin.getY() - 1 < world.getBottomY() || origin.getY() + 2 >= world.getTopY()) {
            player.sendMessage(Text.literal("放置 Y 坐标超出世界高度范围。"), false);
            return false;
        }
        if (!world.getWorldBorder().contains(plan.boundingMin())
                || !world.getWorldBorder().contains(plan.boundingMax())) {
            player.sendMessage(Text.literal("实体红石轨道超出世界边界，请调整 X/Z 起点。"), false);
            return false;
        }
        return true;
    }

    private static void generateDatapacks(MinecraftServer server, ServerPlayerEntity player,
                                          String safeName, List<NoteEvent> events, BlockPos origin) {
        try {
            String base = safeName.replaceFirst("(?i)\\.(mid|midi)$", "");
            Path datapacks = server.getSavePath(WorldSavePath.DATAPACKS);
            var soundReport = DatapackGenerator.generateDetailed(
                    datapacks, base, events, DatapackGenerator.Backend.PLAYSOUND,
                    origin, OutOfRangePolicy.OCTAVE_FOLD, false);
            var blockReport = DatapackGenerator.generateDetailed(
                    datapacks, base, events, DatapackGenerator.Backend.NOTE_BLOCK,
                    origin, OutOfRangePolicy.OCTAVE_FOLD, false);
            server.getCommandManager().executeWithPrefix(server.getCommandSource(), "reload");

            var plan = blockReport.redstonePlan();
            player.sendMessage(Text.literal("已导入 " + events.size() + " 个音符事件，识别出 "
                    + plan.lanes().size() + " 条声部轨道（Track + Channel）。"), false);
            if (blockReport.outOfRangeNotes() > 0) {
                player.sendMessage(Text.literal("提示：" + blockReport.outOfRangeNotes()
                        + " 个音符超出原版音符盒音域 (54..78)，已按八度折返映射；完整音域建议使用客户端 SoundFont 播放器。"), false);
            }
            player.sendMessage(Text.literal("实体红石轨道起点：" + origin.getX() + " " + origin.getY() + " " + origin.getZ()
                    + "；声部数：" + plan.lanes().size() + "，中继器：" + plan.totalRepeaters()
                    + "，音符盒：" + plan.totalNoteBlocks() + "，最大量化偏差："
                    + plan.maxTimingQuantizationErrorTicks() + " 游戏刻。"), false);
            player.sendMessage(Text.literal("playsound：/function " + soundReport.namespace() + ":play"), false);
            player.sendMessage(Text.literal("实体红石音符盒轨道：/function " + blockReport.namespace() + ":play"), false);
        } catch (Exception e) {
            player.sendMessage(Text.literal("数据包生成失败：" + safeMessage(e)), false);
        }
    }

    private static String safeMessage(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
