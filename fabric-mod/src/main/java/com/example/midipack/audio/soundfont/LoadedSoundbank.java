package com.example.midipack.audio.soundfont;

/**
 * Live playable SoundFont / Sample synthesizer slot.
 * Each loaded soundbank owns its own isolated channel &amp; voice state so multiple
 * soundfonts can be played simultaneously without bank/program collisions.
 */
public interface LoadedSoundbank extends AutoCloseable {
    String id();

    SoundbankMetadata metadata();

    void selectPreset(int channel, int bankMsb, int bankLsb, int program);

    void noteOn(int channel, int midiNote, int velocity);

    void noteOff(int channel, int midiNote);

    void controlChange(int channel, int controller, int value);

    void pitchBend(int channel, int value14Bit);

    void setMasterVolume(double gain0To1);

    void stopAll();

    boolean isOpen();

    @Override
    void close();
}
