# Minecraft 1.20.4 In-Game Verification Guide (v0.2.0)

> **Important Honesty Note**: Automated JUnit 5 unit and integration tests ran and passed offline against the compiled mod classes and synthetic MIDI/SF2/SFZ fixtures. Because an interactive Minecraft 1.20.4 game client was not launched during automated CI/CLI work, the in-game steps below must be executed in a live Minecraft 1.20.4 Fabric instance to verify live audio output and in-world redstone behavior.

---

## 1. Setup

1. Install Fabric Loader (`0.15.11+`) + Fabric API (`0.97.2+1.20.4`) for **Minecraft 1.20.4**.
2. Place `fabric-mod/build/libs/midipack-0.2.0.jar` in `<instance>/mods/`.
3. Put at least one multi-track `.mid` file (with chords, sustain pedal, and pitches outside `54..78`) in `<instance>/music/`.
4. Put at least two SoundFont files (e.g., an `.sf2` and an `.sf3` or `.sfz`) in `<instance>/config/midipack/soundfonts/`.
5. Launch a Creative Superflat world with cheats/OP enabled.

---

## 2. Client SoundFont & Multi-Track Routing Verification

1. Press **M** to open **MIDI Pack Music System**.
2. Click **SoundFont Library**:
   - Confirm all `.sf2` / `.sf3` / `.sfz` files appear with format tags and preset counts.
   - Click a bank, verify real sample range (`Real Sample Range: ...`) and copyright metadata display.
   - Click **Load / Unload** and confirm UI stays responsive (async loading) and status changes to `[ON]`.
   - Click **Audition C4 (60)** and **Audition C5 (72)** and verify audible sound without game stutter.
3. Return to main screen, click **Browse / Load MIDI**, navigate pages/scroll, select a `.mid`, and confirm it loads.
4. Click **Track Mapping**:
   - Assign Track 0 to SoundFont A and Track 1 to SoundFont B.
   - Test **M** (Mute) and **S** (Solo) toggles.
5. On the main screen with **Backend: SoundFont**:
   - Click **Play**, verify progress bar advances smoothly, click midway on the progress bar to seek, click **Pause**, then **Play** (Resume), then **Stop**.
   - Verify low/high pitches outside `54..78` play at their true octaves (not folded!).

---

## 3. Physical Redstone Note Block Verification

1. Fly to a clear flat area (`Y >= 65`), press **M**, click **Use Pos**, and import a multi-track `.mid` (with chords and snare/drum track).
2. Click **Play · note blocks** (or run `/function midi_<name>_blocks:play`).
3. Verify in-world:
   - **All lanes fire simultaneously**: check `(originX - 1, originY + 1, laneZ)` for every `Track + Channel` lane — each gets a temporary `redstone_block` removed after 4 game ticks.
   - **Target-coupled note blocks play**: verify transverse redstone dust at `x+1` bends into `minecraft:target` at `x+2`, which powers `minecraft:note_block` at `x+3` with air above it.
   - **Sand support**: verify snare tracks (`minecraft:sand`) have `minecraft:stone` underneath at `y-1`.
   - **Indicator lamps**: verify `minecraft:redstone_lamp` sits beneath the center dust at `(x+1, y, laneZ)` and flashes without triggering neighboring lanes.
   - **No cumulative drift**: verify Track 0 and Track 1 remain locked in rhythm on later beats even after fast ornaments.
4. Click **Stop Datapacks** and confirm input redstone blocks clear cleanly.
