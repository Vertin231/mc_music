# MIDI Pack — Fabric 1.20.4 (0.2.0)

MIDI Pack (`midipack`) is a unified Minecraft MIDI music system for **Minecraft Java 1.20.4**, **Fabric Loader 0.15+**, and **Java 17**.

## Key Features in 0.2.0

- **Unified Music Data Layer & Exact Timing**
  - Parses Standard MIDI Format 0/1 (PPQ) into an immutable `Score` using exact `Rational` beats and a piecewise-linear `TempoMap` (supporting mid-song tempo changes and time signatures without cumulative floating-point drift).
  - Retains full `0..127` MIDI pitches, velocity, release velocity, `Bank Select (CC0/CC32)`, `Program Change`, `Pitch Bend`, `Channel 10` percussion, and `CC64` Sustain Pedal (preserving both key-release and pedal-sustained audible durations).
- **Third-Party SoundFont & Sample Library (`SF2` / `SF3` / `SFZ`)**
  - Place user-imported soundbanks under `<gameDir>/config/midipack/soundfonts/` (supports nested categories like `piano/`, `orchestra/`, `synth/`).
  - Supports **SF2** (native Java Sound Gervill), **SF3** (Ogg Vorbis decoded via Minecraft's built-in LWJGL `STBVorbis`), and **SFZ** (pure-Java WAV/OGG multi-region sample synthesizer).
  - Each loaded soundbank runs in an isolated slot, allowing **different MIDI Tracks/Parts to play through different SoundFonts simultaneously** with zero bank/program collisions.
  - Inspects Preset lists, real sampled key ranges (`lokey..hikey`) vs playable `0..127` range, and copyright/license metadata asynchronously without blocking the Minecraft render thread.
- **Unified Multi-Backend Playback & Export**
  - **SoundFont / Sample (Client)**: real-time polyphonic playback with velocity, sustain pedal, pitch bend, mute/solo, seekable progress bar, and per-track instrument routing.
  - **Minecraft Playsound**: live client preview and balanced binary-tree datapack export with expanded 16-instrument GM mapping and explicit out-of-range pitch policies (`OCTAVE_FOLD`, `CLAMP`, `DROP`, `STRICT`).
  - **Physical Note Blocks (Redstone Datapack)**:
    - Synchronized start pulse across **all** `Track + Channel` lanes (`play.mcfunction` / `tick.mcfunction` / `stop.mcfunction`).
    - Parallel chord branches powered via transverse redstone dust bus + `minecraft:target` couplers directly adjacent to `note_block`s (no branch repeaters, zero extra delay, air clearance maintained above note blocks, stone support beneath gravity bases like sand).
    - Indicator redstone lamps beneath the center dust bus (zero cross-lane crosstalk).
    - Global even-game-tick timeline alignment to prevent cumulative cross-lane drift.
- **In-Game GUI (Press `M`)**
  - Unified control center with live clickable progress/seek bar, backend switch, volume control, paginated/mouse-wheel scrollable file browser (plus optional LWJGL `TinyFileDialogs` OS dialog; zero AWT), SoundFont Library screen with preset auditioning, and per-Track Mapping screen.

## SoundFont Licensing Policy

No third-party copyrighted soundbanks are bundled in this mod. Users supply their own local `.sf2`, `.sf3`, or `.sfz` files inside `<gameDir>/config/midipack/soundfonts/`. Metadata inspection surfaces `INAM`, `IENG`, and `ICOP` fields where present.

## Build & Test

Requires **Java 17** (uses included Gradle 8.6 wrapper):

```powershell
cd fabric-mod
.\gradlew.bat test build --no-daemon
```

Mod JARs are written to `fabric-mod/build/libs/midipack-0.2.0.jar`.

## Install

1. Install **Fabric Loader** (`>=0.15.0`) and **Fabric API** for **Minecraft 1.20.4**.
2. Copy `midipack-0.2.0.jar` into `<gameDir>/mods/`.
3. Optional: place `.sf2` / `.sf3` / `.sfz` files into `<gameDir>/config/midipack/soundfonts/` and `.mid` / `.midi` files into `<gameDir>/music/`.
4. Launch Minecraft 1.20.4 and press **M** to open the MIDI Pack Music System.
