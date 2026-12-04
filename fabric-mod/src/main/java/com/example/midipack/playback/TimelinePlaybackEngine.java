package com.example.midipack.playback;

import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.instruments.mapping.PitchMapper;
import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Unified real-time timeline scheduler that drives any {@link PlaybackBackend} from a {@link Score}
 * without blocking Minecraft's client render or server tick threads.
 */
public final class TimelinePlaybackEngine {
    public enum State {
        IDLE,
        PLAYING,
        PAUSED,
        FINISHED
    }

    private record TimedEvent(long micros, MusicEvent event) {}

    private final AtomicReference<PlaybackBackend> backendRef = new AtomicReference<>();
    private final AtomicReference<State> state = new AtomicReference<>(State.IDLE);
    private final AtomicLong currentMicros = new AtomicLong(0L);
    private final AtomicLong totalMicros = new AtomicLong(0L);
    private final AtomicLong playedNoteCount = new AtomicLong(0L);
    private final AtomicLong outOfRangeCount = new AtomicLong(0L);
    private final AtomicInteger generation = new AtomicInteger(0);

    private volatile Score currentScore;
    private volatile RoutingTable currentRouting;
    private volatile List<TimedEvent> timeline = List.of();
    private volatile int eventCursor = 0;
    private volatile Thread workerThread;

    public TimelinePlaybackEngine(PlaybackBackend backend) {
        this.backendRef.set(Objects.requireNonNull(backend, "backend"));
        backend.initialize();
    }

    public synchronized void setBackend(PlaybackBackend newBackend) {
        Objects.requireNonNull(newBackend, "newBackend");
        stop();
        PlaybackBackend old = backendRef.getAndSet(newBackend);
        if (old != null && old != newBackend) {
            old.dispose();
        }
        newBackend.initialize();
        if (currentScore != null && currentRouting != null) {
            newBackend.prepareScore(currentScore, currentRouting);
        }
    }

    public PlaybackBackend backend() {
        return backendRef.get();
    }

    public synchronized void load(Score score, RoutingTable routing) {
        Objects.requireNonNull(score, "score");
        Objects.requireNonNull(routing, "routing");
        stop();
        this.currentScore = score;
        this.currentRouting = routing;
        this.timeline = score.timelineEvents().stream()
                .map(e -> new TimedEvent(Math.max(0L, e.micros().roundHalfUp()), e))
                .toList();
        long end = score.totalDurationMicros().roundHalfUp();
        if (end <= 0 && !timeline.isEmpty()) {
            end = timeline.get(timeline.size() - 1).micros();
        }
        this.totalMicros.set(Math.max(1L, end));
        this.currentMicros.set(0L);
        this.eventCursor = 0;
        this.playedNoteCount.set(0L);
        this.outOfRangeCount.set(0L);
        this.state.set(State.IDLE);
        backendRef.get().prepareScore(score, routing);
    }

    public synchronized void play() {
        if (currentScore == null) throw new IllegalStateException("No score loaded.");
        if (state.get() == State.PLAYING) return;
        if (state.get() == State.FINISHED || state.get() == State.IDLE) {
            currentMicros.set(0L);
            eventCursor = 0;
            playedNoteCount.set(0L);
            outOfRangeCount.set(0L);
        }
        startWorkerFromCursor();
    }

    public synchronized void pause() {
        if (state.get() != State.PLAYING) return;
        generation.incrementAndGet();
        state.set(State.PAUSED);
        backendRef.get().stopAll();
        interruptWorker();
    }

    public synchronized void resume() {
        if (currentScore == null) return;
        if (state.get() == State.PAUSED) {
            startWorkerFromCursor();
        } else if (state.get() == State.IDLE || state.get() == State.FINISHED) {
            play();
        }
    }

    public synchronized void stop() {
        generation.incrementAndGet();
        state.set(State.IDLE);
        currentMicros.set(0L);
        eventCursor = 0;
        PlaybackBackend backend = backendRef.get();
        if (backend != null) backend.stopAll();
        interruptWorker();
    }

    public synchronized void seekMicros(long targetMicros) {
        if (currentScore == null) return;
        boolean wasPlaying = state.get() == State.PLAYING;
        generation.incrementAndGet();
        interruptWorker();

        PlaybackBackend backend = backendRef.get();
        backend.stopAll();

        long clamped = Math.max(0L, Math.min(totalMicros.get(), targetMicros));
        currentMicros.set(clamped);

        // Fast-forward non-note state (program/CC/pitchBend) up to target timestamp
        int idx = 0;
        while (idx < timeline.size() && timeline.get(idx).micros() < clamped) {
            MusicEvent ev = timeline.get(idx).event();
            if (!(ev instanceof MusicEvent.NoteOnEvent) && !(ev instanceof MusicEvent.NoteOffEvent)) {
                dispatchEvent(ev, backend);
            }
            idx++;
        }
        eventCursor = idx;
        if (wasPlaying) {
            startWorkerFromCursor();
        } else {
            state.set(idx >= timeline.size() ? State.FINISHED : State.PAUSED);
        }
    }

    public State state() {
        return state.get();
    }

    public long currentMicros() {
        return currentMicros.get();
    }

    public long totalMicros() {
        return totalMicros.get();
    }

    public double progress() {
        long tot = totalMicros.get();
        return tot <= 0 ? 0.0 : Math.min(1.0, (double) currentMicros.get() / tot);
    }

    public long playedNoteCount() {
        return playedNoteCount.get();
    }

    public long outOfRangeCount() {
        return outOfRangeCount.get();
    }

    public Score currentScore() {
        return currentScore;
    }

    public RoutingTable currentRouting() {
        return currentRouting;
    }

    public synchronized void dispose() {
        stop();
        PlaybackBackend backend = backendRef.get();
        if (backend != null) backend.dispose();
    }

    private void startWorkerFromCursor() {
        final int gen = generation.incrementAndGet();
        final long startOffsetMicros = currentMicros.get();
        final long startNanos = System.nanoTime();
        state.set(State.PLAYING);

        Thread t = new Thread(() -> runLoop(gen, startNanos, startOffsetMicros), "midipack-playback-engine");
        t.setDaemon(true);
        workerThread = t;
        t.start();
    }

    private void runLoop(int gen, long startNanos, long startOffsetMicros) {
        List<TimedEvent> events = this.timeline;
        PlaybackBackend backend = backendRef.get();
        int idx = this.eventCursor;

        while (generation.get() == gen && !Thread.currentThread().isInterrupted()) {
            long elapsedMicros = startOffsetMicros + (System.nanoTime() - startNanos) / 1_000L;
            currentMicros.set(Math.min(totalMicros.get(), elapsedMicros));

            while (idx < events.size() && events.get(idx).micros() <= elapsedMicros) {
                if (generation.get() != gen) return;
                dispatchEvent(events.get(idx).event(), backend);
                idx++;
                eventCursor = idx;
            }

            if (idx >= events.size()) {
                if (elapsedMicros >= totalMicros.get()) {
                    if (generation.compareAndSet(gen, gen + 1)) {
                        currentMicros.set(totalMicros.get());
                        state.set(State.FINISHED);
                    }
                    return;
                }
                LockSupport.parkNanos(5_000_000L);
            } else {
                long waitMicros = events.get(idx).micros() - elapsedMicros;
                long sleepNanos = Math.min(10_000_000L, Math.max(200_000L, waitMicros * 1_000L - 200_000L));
                LockSupport.parkNanos(sleepNanos);
            }
        }
    }

    private void dispatchEvent(MusicEvent ev, PlaybackBackend backend) {
        RoutingTable routing = this.currentRouting;
        if (routing == null) return;

        if (ev instanceof MusicEvent.NoteOnEvent on) {
            PartId pid = new PartId(on.trackIndex(), on.channel());
            if (!routing.isAudible(pid)) return;
            PartRouting route = routing.routeFor(pid);
            OutOfRangePolicy policy = route.outOfRangePolicy();
            try {
                PitchMappingResult mapped = PitchMapper.map(
                        on.midiNote(),
                        route.transposeSemitones(),
                        backend.capabilities().nativePitchRange(),
                        policy
                );
                if (!mapped.inNativeRange() || mapped.dropped()) {
                    outOfRangeCount.incrementAndGet();
                }
                if (mapped.isPlayable()) {
                    playedNoteCount.incrementAndGet();
                    backend.noteOn(on, mapped, route);
                }
            } catch (IllegalArgumentException strictReject) {
                outOfRangeCount.incrementAndGet();
            }
        } else if (ev instanceof MusicEvent.NoteOffEvent off) {
            PartRouting route = routing.routeFor(new PartId(off.trackIndex(), off.channel()));
            backend.noteOff(off, route);
        } else if (ev instanceof MusicEvent.ControlChangeEvent cc) {
            PartRouting route = routing.routeFor(new PartId(cc.trackIndex(), cc.channel()));
            backend.controlChange(cc, route);
        } else if (ev instanceof MusicEvent.ProgramChangeEvent pc) {
            PartRouting route = routing.routeFor(new PartId(pc.trackIndex(), pc.channel()));
            backend.programChange(pc, route);
        } else if (ev instanceof MusicEvent.PitchBendEvent pb) {
            PartRouting route = routing.routeFor(new PartId(pb.trackIndex(), pb.channel()));
            backend.pitchBend(pb, route);
        }
    }

    private void interruptWorker() {
        Thread t = workerThread;
        if (t != null) t.interrupt();
    }
}
