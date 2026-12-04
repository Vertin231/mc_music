package com.example.midipack.backends.soundfont;

import com.example.midipack.audio.soundfont.LoadedSoundbank;
import com.example.midipack.audio.soundfont.SoundFontManager;
import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.instruments.mapping.PitchRange;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.Part;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;
import com.example.midipack.playback.BackendCapabilities;
import com.example.midipack.playback.BackendType;
import com.example.midipack.playback.PartRouting;
import com.example.midipack.playback.PlaybackBackend;
import com.example.midipack.playback.RoutingTable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Multi-soundfont real-time playback backend.
 * Assigns each (Soundbank, PartId) an isolated synthesizer channel slot so multiple tracks
 * can simultaneously use different SF2/SF3/SFZ soundbanks without bank/program conflicts.
 */
public final class SoundFontPlaybackBackend implements PlaybackBackend {
    private static final BackendCapabilities CAPABILITIES = new BackendCapabilities(
            true,
            false,
            true,
            true,
            true,
            true,
            true,
            PitchRange.FULL_MIDI,
            256
    );

    private record ActiveSlot(LoadedSoundbank bank, int synthChannel) {}
    private record ActiveNoteKey(long noteId) {}

    private final SoundFontManager manager;
    private final Map<PartId, ActiveSlot> partSlots = new ConcurrentHashMap<>();
    private final Map<ActiveNoteKey, ActiveSlot> activeNotes = new ConcurrentHashMap<>();

    public SoundFontPlaybackBackend(SoundFontManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    @Override
    public BackendType type() {
        return BackendType.SOUNDFONT;
    }

    @Override
    public BackendCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public void initialize() {
        // Soundbanks are loaded via SoundFontManager lazily or explicitly by user.
    }

    @Override
    public void prepareScore(Score score, RoutingTable routing) {
        partSlots.clear();
        activeNotes.clear();
        Map<String, BitSet> usedChannelsByBank = new HashMap<>();

        for (Part part : score.parts()) {
            PartRouting route = routing.routeFor(part.id());
            LoadedSoundbank bank = resolveBank(route);
            if (bank == null) continue;

            BitSet used = usedChannelsByBank.computeIfAbsent(bank.id(), ignored -> new BitSet(16));
            int synthCh = allocateChannel(part.id(), used);
            partSlots.put(part.id(), new ActiveSlot(bank, synthCh));

            int targetBank = route.targetBank() >= 0
                    ? route.targetBank()
                    : ((part.initialBankMsb() << 7) | part.initialBankLsb());
            int targetProgram = route.targetProgram() >= 0
                    ? route.targetProgram()
                    : part.initialProgram();

            int bankMsb = part.id().isPercussion() ? 128 : ((targetBank >> 7) & 0x7F);
            int bankLsb = part.id().isPercussion() ? 0 : (targetBank & 0x7F);
            bank.selectPreset(synthCh, bankMsb, bankLsb, targetProgram);
        }
    }

    @Override
    public void noteOn(MusicEvent.NoteOnEvent event, PitchMappingResult pitch, PartRouting route) {
        PartId pid = new PartId(event.trackIndex(), event.channel());
        ActiveSlot slot = ensureSlot(pid, route);
        if (slot == null) return;
        activeNotes.put(new ActiveNoteKey(event.noteId()), slot);
        slot.bank().noteOn(slot.synthChannel(), pitch.mappedMidiNote(), event.velocity());
    }

    @Override
    public void noteOff(MusicEvent.NoteOffEvent event, PartRouting route) {
        ActiveSlot slot = activeNotes.remove(new ActiveNoteKey(event.noteId()));
        if (slot == null) {
            slot = partSlots.get(new PartId(event.trackIndex(), event.channel()));
        }
        if (slot != null) {
            slot.bank().noteOff(slot.synthChannel(), event.midiNote());
        }
    }

    @Override
    public void controlChange(MusicEvent.ControlChangeEvent event, PartRouting route) {
        // Skip MIDI bank select when user locked a specific targetBank in PartRouting
        if (route.targetBank() >= 0 && (event.controller() == 0 || event.controller() == 32)) {
            return;
        }
        PartId pid = new PartId(event.trackIndex(), event.channel());
        ActiveSlot slot = ensureSlot(pid, route);
        if (slot != null) {
            slot.bank().controlChange(slot.synthChannel(), event.controller(), event.value());
        }
    }

    @Override
    public void programChange(MusicEvent.ProgramChangeEvent event, PartRouting route) {
        if (route.targetProgram() >= 0) return;
        PartId pid = new PartId(event.trackIndex(), event.channel());
        ActiveSlot slot = ensureSlot(pid, route);
        if (slot != null) {
            int msb = route.targetBank() >= 0 ? ((route.targetBank() >> 7) & 0x7F) : event.bankMsb();
            int lsb = route.targetBank() >= 0 ? (route.targetBank() & 0x7F) : event.bankLsb();
            slot.bank().selectPreset(slot.synthChannel(), msb, lsb, event.program());
        }
    }

    @Override
    public void pitchBend(MusicEvent.PitchBendEvent event, PartRouting route) {
        PartId pid = new PartId(event.trackIndex(), event.channel());
        ActiveSlot slot = ensureSlot(pid, route);
        if (slot != null) {
            slot.bank().pitchBend(slot.synthChannel(), event.value14Bit());
        }
    }

    @Override
    public void stopAll() {
        activeNotes.clear();
        manager.stopAllNotes();
    }

    @Override
    public void dispose() {
        stopAll();
        partSlots.clear();
    }

    private ActiveSlot ensureSlot(PartId pid, PartRouting route) {
        ActiveSlot existing = partSlots.get(pid);
        LoadedSoundbank desired = resolveBank(route);
        if (desired == null) return existing;
        if (existing != null && existing.bank() == desired) return existing;

        int ch = pid.isPercussion() ? 9 : pid.channel();
        ActiveSlot created = new ActiveSlot(desired, ch);
        if (route.targetProgram() >= 0 || route.targetBank() >= 0) {
            int bank = Math.max(0, route.targetBank());
            int prog = Math.max(0, route.targetProgram());
            desired.selectPreset(ch, (bank >> 7) & 0x7F, bank & 0x7F, prog);
        }
        partSlots.put(pid, created);
        return created;
    }

    private LoadedSoundbank resolveBank(PartRouting route) {
        String id = route.soundbankId();
        if (id == null || id.isBlank()) {
            id = manager.defaultSoundbankId().orElse(null);
        }
        if (id == null) return null;
        LoadedSoundbank already = manager.getLoaded(id).orElse(null);
        if (already != null) return already;
        if (manager.getCatalogEntry(id).isPresent()) {
            try {
                return manager.loadBlocking(id);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static int allocateChannel(PartId pid, BitSet used) {
        if (pid.isPercussion()) {
            used.set(9);
            return 9;
        }
        int preferred = pid.channel();
        if (preferred != 9 && !used.get(preferred)) {
            used.set(preferred);
            return preferred;
        }
        for (int ch = 0; ch < 16; ch++) {
            if (ch != 9 && !used.get(ch)) {
                used.set(ch);
                return ch;
            }
        }
        return preferred;
    }
}
