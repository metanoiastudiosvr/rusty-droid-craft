# Rusty Droid Craft

**Rusty Droid Craft** is an independent Android client and launcher for **Minecraft: Java Edition `26.4.1`+** rewritten in Rust, built directly on **[Horizon](https://github.com/horizon-rust/horizon)** (`26.4.1`, GNU LGPL-3.0-or-later) and **[`sillygru/horizon`](https://github.com/sillygru/horizon)**'s native Android port.

> **Attribution & License:** Built on **[Horizon](https://github.com/horizon-rust/horizon)** (founded by `@ludovic111` and the Horizon contributors) and the Android port by `@sillygru`. Distributed under the **GNU Lesser General Public License v3.0 or later** ([LICENSE](LICENSE)). Third-party notices are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
>
> *NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.*

## Highlights

- **Minecraft: Java Edition `26.4.1` Out of the Box + Native Horizon Mods on Android:**
  - Bundles the native Rust **`26.4.1`** engine (`protocol 779`, `DataVersion 5141`) with Vulkan / OpenGL ES rendering, editable touch controls, gyro, vibration, and gamepads.
  - Downloads and prepares your copy of Minecraft `26.4.1` directly on the phone (no PC required).
  - Supports **Horizon `.hmod` content mods, WebAssembly mods, and on-device native Rust mod compilation** (Android 12+), so your macOS/PC Horizon mods carry straight over to Android.
- **Custom Rusty Droid Identity & Minecraft-Style UI (No Purple AI Look):**
  - Handcrafted voxel/pixel-art **Rusty Droid** icon (an oxidized copper-and-iron Android robot mining diamond ore with a diamond pickaxe) across the adaptive Android icon and launcher chrome.
  - Warm deepslate, stone, weathered copper-rust, and diamond-cyan palettes replacing default purple tones (`Rusty Droid`, `Diamond Mine`, `Oxidized Copper`, `Nether Forge`, plus all Horizon themes).
- **4 Built-In Selectable Pixelated Backgrounds:**
  - **Rusty Droid Mine** (default) — blocky voxel mine entrance with the Rusty Droid mining diamond ore
  - **Deepslate Forge** — cozy underground deepslate cavern with furnace, anvil, diamond ore, and the Rusty Droid
  - **Pixelated Rust** — seamless weathered riveted rusty iron & verdigris metal wall
  - **Cobble & Copper** — seamless mossy cobblestone & oxidized copper block wall
  - Switchable directly from **Home** or **Settings → Appearance**, alongside custom images.
- **Foldable & All-Aspect-Ratio Optimization (Galaxy Z Fold 8 & More):**
  - `android:resizeableActivity="true"`, `screenOrientation="fullUser"`, `max_aspect="3.0"`, and `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` (API 30+) for seamless live fold/unfold transitions between the narrow ~23:9 cover screen and near-square ~6:5 unfolded inner display.
  - 3-tier responsive GPUI launcher layout: **Bottom Bar + Drawer** on narrow portrait cover screens (`< 560dp`), **Compact Rail** on near-square unfolded foldable displays (`560dp..840dp`), and **Full Rail** on wide landscape screens (`>= 840dp`).
- **Multi-Version & Future-Proof Launcher (`26.3` → `26.4` → `26.4.1` → Future):**
  - Live Mojang `version_manifest_v2.json` tracker (with verified offline fallback) covering `26.3`, `26.4`, `26.4.1` (Bundled Native), and any future `26.x`/`27.x`+ Minecraft Java Edition release — skipping pre-`26.3` legacy versions.
  - Per-instance version selection, version-isolated storage (`.local/horizon-client/<version>/` and `files/engines/<version>/libhorizon_android.so`), and a pluggable Android per-version native engine loader (`EngineModules.java`) with ELF validation and 2-try crash fallback.

## Build from Source

Requirements: Android SDK (`build-tools;35.0.0`, `platforms;android-36`, `ndk;28.2.13676358`), JDK 25, and the pinned Rust toolchain (`tools/ci/rust-version`) with `aarch64-linux-android` target.

```sh
git clone https://github.com/metanoiastudiosvr/rusty-droid-craft.git
cd rusty-droid-craft
sh android/build.sh arm64-v8a    # -> target/android/rusty-droid-craft-arm64-v8a.apk
```

GitHub Actions (`.github/workflows/android-apk.yml`) builds signed ARM64 APKs automatically on pushes to `main` and publishes GitHub Releases on `v*` tags.
