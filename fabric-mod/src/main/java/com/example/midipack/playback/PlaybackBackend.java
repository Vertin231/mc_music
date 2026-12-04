package com.example.midipack.playback;

import com.example.midipack.instruments.mapping.PitchMappingResult;
import com.example.midipack.music.model.MusicEvent;
import com.example.midipack.music.model.Score;

/**
 * Unified interface implemented by real-time audio playback backends.
 */
public interface PlaybackBackend {
    BackendType type();

    BackendCapabilities capabilities();

    void initialize();

    void prepareScore(Score score, RoutingTable routing);

    void noteOn(MusicEvent.NoteOnEvent event, PitchMappingResult pitch, PartRouting route);

    void noteOff(MusicEvent.NoteOffEvent event, PartRouting route);

    void controlChange(MusicEvent.ControlChangeEvent event, PartRouting route);

    void programChange(MusicEvent.ProgramChangeEvent event, PartRouting route);

    void pitchBend(MusicEvent.PitchBendEvent event, PartRouting route);

    void stopAll();

    void dispose();
}
