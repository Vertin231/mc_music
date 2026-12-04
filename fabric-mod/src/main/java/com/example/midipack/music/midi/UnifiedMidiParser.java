package com.example.midipack.music.midi;

import com.example.midipack.music.model.*;
import com.example.midipack.music.timing.Rational;
import com.example.midipack.music.timing.TempoMap;

import javax.sound.midi.*;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Unified Standard MIDI File (SMF 0/1, PPQ) parser producing an immutable {@link Score}.
 * Preserves exact rational timing, tempo changes, time signatures, bank/program changes,
 * control changes (including CC64 sustain pedal), pitch bend, velocity, and track/channel separation.
 */
public final class UnifiedMidiParser {
    private UnifiedMidiParser() {}

    private record RawEvent(long tick, int trackIndex, int eventIndex, int order, MidiMessage message) {}

    private record TrackChannelPitch(int trackIndex, int channel, int pitch) {}

    private static final class PendingNote {
        final long noteId;
        final long startTick;
        final Rational startBeat;
        final Rational startMicros;
        final int trackIndex;
        final int channel;
        final int bankMsb;
        final int bankLsb;
        final int program;
        final int pitch;
        final int velocity;
        final boolean percussion;
        long keyEndTick = -1;
        int releaseVelocity = 0;

        PendingNote(long noteId, long startTick, Rational startBeat, Rational startMicros,
                    int trackIndex, int channel, int bankMsb, int bankLsb, int program,
                    int pitch, int velocity, boolean percussion) {
            this.noteId = noteId;
            this.startTick = startTick;
            this.startBeat = startBeat;
            this.startMicros = startMicros;
            this.trackIndex = trackIndex;
            this.channel = channel;
            this.bankMsb = bankMsb;
            this.bankLsb = bankLsb;
            this.program = program;
            this.pitch = pitch;
            this.velocity = velocity;
            this.percussion = percussion;
        }
    }

    private static final class PartAccumulator {
        final PartId id;
        final String trackName;
        int initialBankMsb = 0;
        int initialBankLsb = 0;
        int initialProgram = 0;
        boolean initialAssigned = false;
        final List<MusicNote> notes = new ArrayList<>();
        final List<MusicEvent.ProgramChangeEvent> programChanges = new ArrayList<>();
        final List<MusicEvent.ControlChangeEvent> controlChanges = new ArrayList<>();
        final List<MusicEvent.PitchBendEvent> pitchBends = new ArrayList<>();

        PartAccumulator(PartId id, String trackName) {
            this.id = id;
            this.trackName = trackName;
        }
    }

    public static Score parse(File file) throws IOException, InvalidMidiDataException {
        return parse(file.toPath(), MidiImportOptions.defaults());
    }

    public static Score parse(Path path) throws IOException, InvalidMidiDataException {
        return parse(path, MidiImportOptions.defaults());
    }

    public static Score parse(Path path, MidiImportOptions options) throws IOException, InvalidMidiDataException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(options, "options");
        byte[] bytes = Files.readAllBytes(path);
        String rawName = path.getFileName() == null ? "song" : path.getFileName().toString();
        String title = rawName.replaceFirst("(?i)\\.(mid|midi)$", "");
        return parse(bytes, title, options);
    }

    public static Score parse(byte[] bytes, String title, MidiImportOptions options)
            throws IOException, InvalidMidiDataException {
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(options, "options");
        MidiFileFormat format = MidiSystem.getMidiFileFormat(new ByteArrayInputStream(bytes));
        int midiType = format.getType();
        if (midiType != 0 && midiType != 1) {
            throw new IllegalArgumentException("仅支持 Standard MIDI Format 0/1；不支持 Type " + midiType + "。");
        }
        Sequence sequence = MidiSystem.getSequence(new ByteArrayInputStream(bytes));
        return parseSequence(sequence, title, midiType, options);
    }

    public static Score parseSequence(Sequence sequence, String title, int midiType, MidiImportOptions options) {
        Objects.requireNonNull(sequence, "sequence");
        Objects.requireNonNull(options, "options");
        if (midiType != 0 && midiType != 1) {
            throw new IllegalArgumentException("仅支持 Standard MIDI Format 0/1；不支持 Type " + midiType + "。");
        }
        if (sequence.getDivisionType() != Sequence.PPQ || sequence.getResolution() <= 0) {
            throw new IllegalArgumentException("仅支持 PPQ 时间基准；SMPTE MIDI 暂不支持。");
        }

        int ppq = sequence.getResolution();
        Track[] rawTracks = sequence.getTracks();
        String[] trackNames = new String[rawTracks.length];
        Arrays.fill(trackNames, "");

        List<RawEvent> rawEvents = new ArrayList<>();
        List<TempoMap.RawTempoPoint> tempoPoints = new ArrayList<>();
        long maxMidiTick = 0;

        for (int ti = 0; ti < rawTracks.length; ti++) {
            Track track = rawTracks[ti];
            for (int ei = 0; ei < track.size(); ei++) {
                MidiEvent event = track.get(ei);
                long tick = Math.max(0L, event.getTick());
                maxMidiTick = Math.max(maxMidiTick, tick);
                MidiMessage msg = event.getMessage();
                if (msg instanceof MetaMessage meta) {
                    if (meta.getType() == 0x03 && trackNames[ti].isEmpty()) {
                        trackNames[ti] = decodeMetaText(meta.getData());
                    } else if (meta.getType() == 0x51) {
                        byte[] d = meta.getData();
                        if (d.length == 3) {
                            int tempo = ((d[0] & 0xFF) << 16) | ((d[1] & 0xFF) << 8) | (d[2] & 0xFF);
                            if (tempo > 0) {
                                tempoPoints.add(new TempoMap.RawTempoPoint(tick, ti, tempo));
                            }
                        }
                    }
                }
                rawEvents.add(new RawEvent(tick, ti, ei, rawSortOrder(msg), msg));
            }
        }

        TempoMap tempoMap = TempoMap.fromRawPoints(ppq, tempoPoints);
        Rational totalDuration = tempoMap.microsAtTick(maxMidiTick);
        if (totalDuration.compareTo(Rational.of(options.maxDurationMicros())) > 0) {
            throw new IllegalArgumentException("MIDI 时长超过限制。");
        }

        rawEvents.sort(Comparator.comparingLong(RawEvent::tick)
                .thenComparingInt(RawEvent::order)
                .thenComparingInt(RawEvent::trackIndex)
                .thenComparingInt(RawEvent::eventIndex));

        int[] bankMsb = new int[16];
        int[] bankLsb = new int[16];
        int[] programs = new int[16];
        boolean[] sustainDown = new boolean[16];

        Map<TrackChannelPitch, ArrayDeque<PendingNote>> activeNotes = new HashMap<>();
        List<List<PendingNote>> sustainedByChannel = new ArrayList<>(16);
        for (int c = 0; c < 16; c++) sustainedByChannel.add(new ArrayList<>());

        Map<PartId, PartAccumulator> partMap = new TreeMap<>();
        List<MusicEvent.TimeSignatureChange> timeSignatures = new ArrayList<>();
        List<MusicEvent> timelineEvents = new ArrayList<>();
        List<MusicNote> finishedNotes = new ArrayList<>();
        Set<String> warningsSet = new LinkedHashSet<>();

        @SuppressWarnings("unchecked")
        Set<Integer>[] trackChannels = new Set[rawTracks.length];
        int[] trackNoteCounts = new int[rawTracks.length];
        for (int i = 0; i < rawTracks.length; i++) {
            trackChannels[i] = new TreeSet<>();
        }

        long nextNoteId = 1L;
        int unmatchedNoteOffCount = 0;
        int danglingNoteOnCount = 0;

        for (RawEvent raw : rawEvents) {
            long tick = raw.tick();
            Rational beat = tempoMap.beatAtTick(tick);
            Rational micros = tempoMap.microsAtTick(tick);
            MidiMessage message = raw.message();

            if (message instanceof MetaMessage meta) {
                if (meta.getType() == 0x51) {
                    byte[] d = meta.getData();
                    if (d.length == 3) {
                        int tempo = ((d[0] & 0xFF) << 16) | ((d[1] & 0xFF) << 8) | (d[2] & 0xFF);
                        if (tempo > 0) {
                            timelineEvents.add(new MusicEvent.TempoChange(tick, beat, micros, raw.trackIndex(), tempo));
                        }
                    }
                } else if (meta.getType() == 0x58) {
                    byte[] d = meta.getData();
                    if (d.length >= 2) {
                        int num = d[0] & 0xFF;
                        int denPow = d[1] & 0xFF;
                        int den = (denPow >= 0 && denPow < 16) ? (1 << denPow) : 4;
                        int clocks = d.length >= 3 ? (d[2] & 0xFF) : 24;
                        int thirtySeconds = d.length >= 4 ? (d[3] & 0xFF) : 8;
                        if (num > 0 && den > 0) {
                            var ts = new MusicEvent.TimeSignatureChange(
                                    tick, beat, micros, raw.trackIndex(), num, den, clocks, thirtySeconds);
                            timeSignatures.add(ts);
                            timelineEvents.add(ts);
                        }
                    }
                }
            } else if (message instanceof ShortMessage sm) {
                int cmd = sm.getCommand();
                int ch = sm.getChannel();
                PartId partId = new PartId(raw.trackIndex(), ch);

                if (cmd == ShortMessage.CONTROL_CHANGE) {
                    int cc = sm.getData1();
                    int val = sm.getData2();
                    if (cc == MusicEvent.ControlChangeEvent.CC_BANK_SELECT_MSB) {
                        bankMsb[ch] = val;
                    } else if (cc == MusicEvent.ControlChangeEvent.CC_BANK_SELECT_LSB) {
                        bankLsb[ch] = val;
                    } else if (cc == MusicEvent.ControlChangeEvent.CC_SUSTAIN_PEDAL && options.resolveSustainPedal()) {
                        boolean nowDown = val >= 64;
                        if (sustainDown[ch] && !nowDown) {
                            releaseSustainedChannelNotes(ch, tick, tempoMap, sustainedByChannel, finishedNotes);
                        }
                        sustainDown[ch] = nowDown;
                    } else if (cc == MusicEvent.ControlChangeEvent.CC_ALL_NOTES_OFF
                            || cc == MusicEvent.ControlChangeEvent.CC_ALL_SOUND_OFF) {
                        closeChannelActiveNotes(ch, tick, tempoMap, activeNotes, sustainedByChannel, finishedNotes);
                        sustainDown[ch] = false;
                    }

                    var ccEvent = new MusicEvent.ControlChangeEvent(tick, beat, micros, raw.trackIndex(), ch, cc, val);
                    timelineEvents.add(ccEvent);
                    PartAccumulator acc = partMap.computeIfAbsent(partId, id -> new PartAccumulator(id, trackNames[raw.trackIndex()]));
                    acc.controlChanges.add(ccEvent);
                    trackChannels[raw.trackIndex()].add(ch);
                } else if (cmd == ShortMessage.PROGRAM_CHANGE) {
                    int prog = sm.getData1();
                    programs[ch] = prog;
                    var pcEvent = new MusicEvent.ProgramChangeEvent(
                            tick, beat, micros, raw.trackIndex(), ch, bankMsb[ch], bankLsb[ch], prog);
                    timelineEvents.add(pcEvent);
                    PartAccumulator acc = partMap.computeIfAbsent(partId, id -> new PartAccumulator(id, trackNames[raw.trackIndex()]));
                    if (!acc.initialAssigned && acc.notes.isEmpty()) {
                        acc.initialBankMsb = bankMsb[ch];
                        acc.initialBankLsb = bankLsb[ch];
                        acc.initialProgram = prog;
                        acc.initialAssigned = true;
                    }
                    acc.programChanges.add(pcEvent);
                    trackChannels[raw.trackIndex()].add(ch);
                } else if (cmd == ShortMessage.PITCH_BEND) {
                    int lsb = sm.getData1() & 0x7F;
                    int msb = sm.getData2() & 0x7F;
                    int value14 = (msb << 7) | lsb;
                    var pbEvent = new MusicEvent.PitchBendEvent(tick, beat, micros, raw.trackIndex(), ch, value14);
                    timelineEvents.add(pbEvent);
                    PartAccumulator acc = partMap.computeIfAbsent(partId, id -> new PartAccumulator(id, trackNames[raw.trackIndex()]));
                    acc.pitchBends.add(pbEvent);
                    trackChannels[raw.trackIndex()].add(ch);
                } else if (cmd == ShortMessage.NOTE_ON && sm.getData2() > 0) {
                    int pitch = sm.getData1();
                    int velocity = sm.getData2();
                    if (finishedNotes.size() + countPending(activeNotes, sustainedByChannel) >= options.maxNotes()) {
                        throw new IllegalArgumentException("音符事件过多；最多支持 " + options.maxNotes() + " 个。");
                    }

                    // Re-striking a sustained pitch on the same channel dampens the previously sustained voice.
                    if (options.resolveSustainPedal()) {
                        dampenSamePitchSustained(ch, pitch, tick, tempoMap, sustainedByChannel, finishedNotes);
                    }

                    long noteId = nextNoteId++;
                    boolean percussion = (ch == 9);
                    PendingNote pending = new PendingNote(
                            noteId, tick, beat, micros,
                            raw.trackIndex(), ch, bankMsb[ch], bankLsb[ch], programs[ch],
                            pitch, velocity, percussion);

                    TrackChannelPitch key = new TrackChannelPitch(raw.trackIndex(), ch, pitch);
                    activeNotes.computeIfAbsent(key, ignored -> new ArrayDeque<>()).addLast(pending);

                    PartAccumulator acc = partMap.computeIfAbsent(partId, id -> new PartAccumulator(id, trackNames[raw.trackIndex()]));
                    if (!acc.initialAssigned) {
                        acc.initialBankMsb = bankMsb[ch];
                        acc.initialBankLsb = bankLsb[ch];
                        acc.initialProgram = programs[ch];
                        acc.initialAssigned = true;
                    }

                    timelineEvents.add(new MusicEvent.NoteOnEvent(
                            noteId, tick, beat, micros,
                            raw.trackIndex(), ch, bankMsb[ch], bankLsb[ch], programs[ch],
                            pitch, velocity, percussion));
                    trackChannels[raw.trackIndex()].add(ch);
                    trackNoteCounts[raw.trackIndex()]++;
                } else if (cmd == ShortMessage.NOTE_OFF || (cmd == ShortMessage.NOTE_ON && sm.getData2() == 0)) {
                    int pitch = sm.getData1();
                    int relVel = cmd == ShortMessage.NOTE_OFF ? sm.getData2() : 0;
                    PendingNote matched = pollMatchingNote(activeNotes, raw.trackIndex(), ch, pitch, warningsSet);
                    if (matched == null) {
                        unmatchedNoteOffCount++;
                        continue;
                    }
                    matched.keyEndTick = tick;
                    matched.releaseVelocity = relVel;

                    timelineEvents.add(new MusicEvent.NoteOffEvent(
                            matched.noteId, tick, beat, micros,
                            matched.trackIndex, matched.channel, pitch, relVel, false));

                    if (options.resolveSustainPedal() && sustainDown[ch]) {
                        sustainedByChannel.get(ch).add(matched);
                    } else {
                        finishedNotes.add(finalizeNote(matched, tick, tempoMap));
                    }
                }
            }
        }

        long eofTick = Math.max(1L, maxMidiTick);
        Rational eofBeat = tempoMap.beatAtTick(eofTick);
        Rational eofMicros = tempoMap.microsAtTick(eofTick);

        for (ArrayDeque<PendingNote> queue : activeNotes.values()) {
            for (PendingNote pending : queue) {
                danglingNoteOnCount++;
                long closedTick = Math.max(pending.startTick + 1L, eofTick);
                pending.keyEndTick = closedTick;
                timelineEvents.add(new MusicEvent.NoteOffEvent(
                        pending.noteId, closedTick,
                        tempoMap.beatAtTick(closedTick), tempoMap.microsAtTick(closedTick),
                        pending.trackIndex, pending.channel, pending.pitch, 0, false));
                if (options.resolveSustainPedal() && sustainDown[pending.channel]) {
                    sustainedByChannel.get(pending.channel).add(pending);
                } else {
                    finishedNotes.add(finalizeNote(pending, closedTick, tempoMap));
                }
            }
        }

        for (int ch = 0; ch < 16; ch++) {
            if (!sustainedByChannel.get(ch).isEmpty()) {
                for (PendingNote pending : sustainedByChannel.get(ch)) {
                    long closedTick = Math.max(pending.keyEndTick, eofTick);
                    finishedNotes.add(finalizeNote(pending, closedTick, tempoMap));
                }
                sustainedByChannel.get(ch).clear();
            }
        }

        if (unmatchedNoteOffCount > 0) {
            warningsSet.add("已忽略 " + unmatchedNoteOffCount + " 个未配对的 Note Off 事件。");
        }
        if (danglingNoteOnCount > 0) {
            warningsSet.add("已为 " + danglingNoteOnCount + " 个缺少 Note Off 的音符自动补全至乐曲结尾。");
        }

        if (finishedNotes.isEmpty()) {
            throw new IllegalArgumentException("MIDI 文件中没有有效的 Note On 事件。");
        }

        finishedNotes.sort(Comparator.comparingLong(MusicNote::startTick)
                .thenComparingInt(MusicNote::trackIndex)
                .thenComparingInt(MusicNote::channel)
                .thenComparingInt(MusicNote::midiNote)
                .thenComparingLong(MusicNote::noteId));

        for (MusicNote note : finishedNotes) {
            PartAccumulator acc = partMap.get(note.partId());
            if (acc != null) {
                acc.notes.add(note);
            }
        }

        List<Part> parts = new ArrayList<>();
        for (PartAccumulator acc : partMap.values()) {
            if (options.ignoreEmptyTracks() && acc.notes.isEmpty()) continue;
            acc.notes.sort(Comparator.comparingLong(MusicNote::startTick)
                    .thenComparingInt(MusicNote::midiNote)
                    .thenComparingLong(MusicNote::noteId));
            parts.add(new Part(
                    acc.id,
                    acc.trackName,
                    acc.initialBankMsb,
                    acc.initialBankLsb,
                    acc.initialProgram,
                    acc.notes,
                    acc.programChanges,
                    acc.controlChanges,
                    acc.pitchBends
            ));
        }

        List<TrackInfo> trackInfos = new ArrayList<>();
        for (int i = 0; i < rawTracks.length; i++) {
            if (options.ignoreEmptyTracks() && trackNoteCounts[i] == 0 && trackChannels[i].isEmpty()) continue;
            trackInfos.add(new TrackInfo(i, trackNames[i], trackChannels[i], trackNoteCounts[i]));
        }

        if (timeSignatures.isEmpty()) {
            timeSignatures.add(new MusicEvent.TimeSignatureChange(
                    0L, Rational.ZERO, Rational.ZERO, 0, 4, 4, 24, 8));
        }

        timelineEvents.sort(Comparator.comparingLong(MusicEvent::midiTick)
                .thenComparingInt(MusicEvent::sameTickPriority)
                .thenComparingInt(MusicEvent::trackIndex));

        long finalTick = Math.max(maxMidiTick, finishedNotes.stream().mapToLong(MusicNote::audibleEndTick).max().orElse(0L));
        Rational finalBeats = tempoMap.beatAtTick(finalTick);
        Rational finalMicros = tempoMap.microsAtTick(finalTick);
        if (finalMicros.compareTo(eofMicros) < 0) finalMicros = eofMicros;
        if (finalBeats.compareTo(eofBeat) < 0) finalBeats = eofBeat;

        return new Score(
                title == null || title.isBlank() ? "Untitled" : title,
                ppq,
                midiType,
                finalTick,
                finalBeats,
                finalMicros,
                tempoMap,
                timeSignatures,
                trackInfos,
                parts,
                finishedNotes,
                timelineEvents,
                List.copyOf(warningsSet)
        );
    }

    private static PendingNote pollMatchingNote(Map<TrackChannelPitch, ArrayDeque<PendingNote>> activeNotes,
                                              int trackIndex, int channel, int pitch, Set<String> warnings) {
        TrackChannelPitch exactKey = new TrackChannelPitch(trackIndex, channel, pitch);
        ArrayDeque<PendingNote> exactQueue = activeNotes.get(exactKey);
        if (exactQueue != null && !exactQueue.isEmpty()) {
            return exactQueue.removeFirst();
        }
        for (Map.Entry<TrackChannelPitch, ArrayDeque<PendingNote>> entry : activeNotes.entrySet()) {
            TrackChannelPitch k = entry.getKey();
            if (k.channel() == channel && k.pitch() == pitch && !entry.getValue().isEmpty()) {
                warnings.add("检测到跨 Track 同通道 Note On/Off 配对，已按 Channel 回退配对。");
                return entry.getValue().removeFirst();
            }
        }
        return null;
    }

    private static void releaseSustainedChannelNotes(int channel, long pedalUpTick, TempoMap tempoMap,
                                                     List<List<PendingNote>> sustainedByChannel,
                                                     List<MusicNote> finishedNotes) {
        List<PendingNote> list = sustainedByChannel.get(channel);
        if (list.isEmpty()) return;
        for (PendingNote pending : list) {
            long endTick = Math.max(pending.keyEndTick, pedalUpTick);
            finishedNotes.add(finalizeNote(pending, endTick, tempoMap));
        }
        list.clear();
    }

    private static void dampenSamePitchSustained(int channel, int pitch, long attackTick, TempoMap tempoMap,
                                                 List<List<PendingNote>> sustainedByChannel,
                                                 List<MusicNote> finishedNotes) {
        List<PendingNote> list = sustainedByChannel.get(channel);
        if (list.isEmpty()) return;
        Iterator<PendingNote> it = list.iterator();
        while (it.hasNext()) {
            PendingNote pending = it.next();
            if (pending.pitch == pitch) {
                long endTick = Math.max(pending.keyEndTick, attackTick);
                finishedNotes.add(finalizeNote(pending, endTick, tempoMap));
                it.remove();
            }
        }
    }

    private static void closeChannelActiveNotes(int channel, long tick, TempoMap tempoMap,
                                                Map<TrackChannelPitch, ArrayDeque<PendingNote>> activeNotes,
                                                List<List<PendingNote>> sustainedByChannel,
                                                List<MusicNote> finishedNotes) {
        for (Map.Entry<TrackChannelPitch, ArrayDeque<PendingNote>> entry : activeNotes.entrySet()) {
            if (entry.getKey().channel() != channel) continue;
            ArrayDeque<PendingNote> queue = entry.getValue();
            while (!queue.isEmpty()) {
                PendingNote pending = queue.removeFirst();
                pending.keyEndTick = Math.max(pending.startTick, tick);
                finishedNotes.add(finalizeNote(pending, pending.keyEndTick, tempoMap));
            }
        }
        releaseSustainedChannelNotes(channel, tick, tempoMap, sustainedByChannel, finishedNotes);
    }

    private static MusicNote finalizeNote(PendingNote p, long audibleEndTick, TempoMap tempoMap) {
        long keyEnd = Math.max(p.startTick, p.keyEndTick);
        long audibleEnd = Math.max(keyEnd, audibleEndTick);
        Rational keyEndBeat = tempoMap.beatAtTick(keyEnd);
        Rational audibleEndBeat = tempoMap.beatAtTick(audibleEnd);
        Rational keyEndMicros = tempoMap.microsAtTick(keyEnd);
        Rational audibleEndMicros = tempoMap.microsAtTick(audibleEnd);
        return new MusicNote(
                p.noteId,
                p.startTick,
                keyEnd,
                audibleEnd,
                p.startBeat,
                keyEndBeat.sub(p.startBeat),
                audibleEndBeat.sub(p.startBeat),
                p.startMicros,
                keyEndMicros.sub(p.startMicros),
                audibleEndMicros.sub(p.startMicros),
                p.trackIndex,
                p.channel,
                p.bankMsb,
                p.bankLsb,
                p.program,
                p.pitch,
                p.velocity,
                p.releaseVelocity,
                p.percussion
        );
    }

    private static int countPending(Map<TrackChannelPitch, ArrayDeque<PendingNote>> activeNotes,
                                    List<List<PendingNote>> sustainedByChannel) {
        int count = 0;
        for (ArrayDeque<PendingNote> q : activeNotes.values()) count += q.size();
        for (List<PendingNote> s : sustainedByChannel) count += s.size();
        return count;
    }

    private static int rawSortOrder(MidiMessage msg) {
        if (msg instanceof MetaMessage meta) {
            if (meta.getType() == 0x51) return 0;
            if (meta.getType() == 0x58) return 1;
            return 1;
        }
        if (msg instanceof ShortMessage sm) {
            int cmd = sm.getCommand();
            if (cmd == ShortMessage.CONTROL_CHANGE) {
                int cc = sm.getData1();
                if (cc == 0 || cc == 32) return 2;
                return 4;
            }
            if (cmd == ShortMessage.PROGRAM_CHANGE) return 3;
            if (cmd == ShortMessage.PITCH_BEND) return 5;
            if (cmd == ShortMessage.NOTE_OFF || (cmd == ShortMessage.NOTE_ON && sm.getData2() == 0)) return 6;
            if (cmd == ShortMessage.NOTE_ON) return 7;
        }
        return 8;
    }

    private static String decodeMetaText(byte[] data) {
        if (data == null || data.length == 0) return "";
        return new String(data, StandardCharsets.UTF_8).trim();
    }
}
