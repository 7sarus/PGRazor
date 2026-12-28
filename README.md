# PGRazor (Fork)

This repository is a fork of [PGRazor](https://github.com/jpitty03/PGRazor) by [jpitty03](https://github.com/jpitty03) ([project website](https://jpitty03.github.io/PGRazor/) | [upstream releases](https://github.com/jpitty03/PGRazor/releases)). Settings persist across restarts, with light and dark themes and optional Acrylic surfaces with background blur.

This fork builds and ships the Zygisk root module (`PGRazor-Root-module.zip`) and its companion installer (`PGRazor-Root.apk`). For the original documentation, non-root APK builds, and `x86_64` emulator support, see [jpitty03/PGRazor](https://github.com/jpitty03/PGRazor).

## Fork status & upstream divergence

- **Upstream sync:** Up to date with [`upstream/main`](https://github.com/jpitty03/PGRazor) at [`df4cf0f`](https://github.com/jpitty03/PGRazor/commit/df4cf0f) (including [`v0.3.26`](https://github.com/jpitty03/PGRazor/releases/tag/v0.3.26) / `37607c9`), merged at [`702c604`](../../commit/702c604) (`0` commits behind `upstream/main`).
- **Initial divergence:** Branched from upstream [`v0.3.6`](https://github.com/jpitty03/PGRazor/commit/c998ed1) (`c998ed1`) starting at [`a0c69c5`](../../commit/a0c69c5) (`feat(joystick): add directional lock badge and continuous steering`), followed by root-only packaging and README scoping at [`7297cf7`](../../commit/7297cf7).
- **Current delta:** `228` commits ahead of `upstream/main` on `main` (at [`3ec6b18`](../../commit/3ec6b18)):
  - [`7297cf7`](../../commit/7297cf7) — root-only packaging, Linux build tooling, and feature-branch version stamping
  - [`8953fe0`](../../commit/8953fe0) — omit `LivePokeMap` and `Hot Raids` from the `Feeds` chooser (`FeedChooser`)
  - [`e78325c`](../../commit/e78325c), [`d483fba`](../../commit/d483fba), [`e96755e`](../../commit/e96755e), [`b8c558c`](../../commit/b8c558c) — PoGoCoordinates bulk `pokemon,a/d/s` CSV search, one-group-per-refresh trickle, `5s`/`10s` auto-refresh, and resizable popout (`0ee6e18`–`381455d`)
  - [`e26fe96`](../../commit/e26fe96), [`f3d42d9`](../../commit/f3d42d9) — 5-city Maps (`NYC`, `SYD`, `SG`, `VAN`, `LON`) in `Feeds` and `Nearby` with per-city rate limits
  - [`702c604`](../../commit/702c604) — upstream `v0.3.26..df4cf0f` integration (`Theme`, `transferProtect` research keep, `gym-itinerary-v1`; fork transfer reason codes `keep-level`/`custom-iv` renumbered to `26`/`27`)
  - [`1b53b73`](../../commit/1b53b73) — Shiny Sniper berry priority changed to Pinap (`705`) -> Silver Pinap (`708`) -> Razz (`701`) without Golden Razz

## Changes from upstream

In unreleased builds, turn on **Keep Max Battle Pokémon** under **Auto Transfer → Always keep** to protect catches from Max Battles independently of raid catches. It also keeps new Pokémon when the game doesn’t say where they came from.

Find feature guides, support answers and release notes here.

- Release workflows build only the Zygisk module and root installer; non-root APK packaging is disabled.
- Root and native builds ship only the `arm64-v8a` binary; the `x86_64` binary is omitted, so MuMu and other `x86_64` emulators are not supported.
- CI and release jobs run on `ubuntu-latest` instead of `windows-latest`, and the Python build scripts locate Android SDK tools on both Linux and Windows without hardcoded `.bat` or `.exe` names.
- Pushes to `feature/**` and `pr/**` trigger the release workflow and stamp the branch name and short commit SHA into the version string.
- Community links in Settings and the release footer point to [Telegram](https://t.me/devvdump) instead of Discord.
- **[PGRazor website](https://jpitty03.github.io/PGRazor/)**: overview, screenshots, and the cooldown chart.
- **[Feature guides](https://jpitty03.github.io/PGRazor/?guide=all)**: where each feature is in the app and how to use it.
- **[Support guides and FAQ](docs/knowledge/README.md)** cover setup, automation and troubleshooting for this checkout.
- **[Changelog](CHANGELOG.md)** and [release notes](https://github.com/jpitty03/PGRazor/releases): what each version added.

### Not included or changed

- The Feeds chooser omits `LivePokeMap` and `Hot Raids` and adds **City Maps**. This only describes the chooser; it does not remove other Hot Raids functionality.
- Shiny Sniper searches `PoGoCoordinates` only (no PGRazor Discord `SniperAccess` gate or shared 100% feed), adds exact `a/d/s` IV filtering, keeps catch-non-shiny/Zorua and backgrounds-only support, and prioritizes Pinap -> Silver Pinap -> Razz berries.
- Mini window / picture-in-picture is not available from the quick menu.

**Unreleased:** In **Automation → Auto Gym → Gym list**, paste one `lat,lon[,name]` per line. Choose a gym to see the distance and estimated cooldown before walking or teleporting. Settings backups include gym coordinates.

**Unreleased:** Settings backups include your saved GPX routes. Importing one adds them and replaces routes with the same name. Your other saved routes stay.

**Raid premium catch** is off by default under **Settings → Battles → Raids**. In manually opened raids, throws against legendary, mythical and Ultra Beast bosses get an Excellent rating. With Catch berries & overlay on, it uses Golden Razz first, then regular Razz, regardless of your berry priority. If both run out, it throws without a berry. Auto-Raid keeps its own settings.

**Unreleased:** **Rocket catches** — On the map or in Nearby, open a Team GO Rocket stop to see which shadow Pokémon you can catch from that grunt or leader, with possible shinies marked. The list comes from [LeekDuck](https://leekduck.com) through [ScrapedDuck](https://github.com/bigfoott/ScrapedDuck).

**Overlay positions** — Use Overlay positions in Settings to move a panel back on screen or reset its placement.

### Added or customized in this fork

- PoGoCoordinates bulk `pokemon,a/d/s` CSV search with single-group trickle, `5s`/`10s` auto-refresh, and resizable popout strip.
- City Maps feed & Nearby provider (`NYC`, `Sydney`, `Singapore`, `Vancouver`, `London`) with per-city cooldowns and `429`/`403` backoff.
- Auto-transfer custom `a/d/s` IV keep rule (`K3`), road-following map routing (`mapTap` modes `0..5`), Instant map loading, Battery Minimal map, and external gamepad input.
- Root installer Quick Settings tile and separate launch actions for vanilla Pokémon GO vs PGRazor.
- Pokémon export supporting PvPoke CSV and JSON formats.

## Root installation

You need an `arm64-v8a` rooted Android device running KernelSU, APatch, or Magisk with Zygisk enabled.

1. Download `PGRazor-Root.apk` and `PGRazor-Root-module.zip` from [Releases](../../releases).
2. Flash `PGRazor-Root-module.zip` in KernelSU (`ksud module install PGRazor-Root-module.zip`) or Magisk, then reboot.
3. Install `PGRazor-Root.apk` to manage service status and account switching.
4. Launch the target app. The overlay appears once the module attaches to the game process.

## Building

### Prerequisites

- Android SDK (`platforms;android-36`, `build-tools;36.0.0`)
- JDK 17+
- Python 3.12+ and Node.js 22+
- Pinned Android NDKs (`27.3.13750724` and `29.0.14206865`)
- CMake `4.4.4` and Ninja `1.13.2`

### Build commands

Run the test and schema suite:

```bash
python -B tools/check.py
```

Build the root module and companion installer against an unmodified game APK or APKM:

```bash
python -B pgrazor/rooted.py <path-to-target-apkm>
```

`pgrazor/rooted.py` writes outputs under `pgrazor/build/rooted/<timestamp>/`.

## Latest CI builds

| Branch | Commit | Last feature | Result | Run time | Download |
| --- | --- | --- | --- | --- | --- |
| `main` | [`e7ef944a`](https://github.com/7sarus/PGRazor/actions/runs/51813871683) | fix(map): restore upstream favorites and window state lost in the merge | ✅ Success | 2026-12-25 16:22 UTC (21:52 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/51813871683/artifacts/17859337080) |
| `main` | [`e7ef944a`](https://github.com/7sarus/PGRazor/actions/runs/51813871640) | fix(map): restore upstream favorites and window state lost in the merge | ✅ Success | 2026-12-25 16:22 UTC (21:52 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/51813871640/artifacts/17859008547) |
| `main` | [`8783b46c`](https://github.com/7sarus/PGRazor/actions/runs/51782654770) | Merge branch 'main' of https://github.com/7sarus/PGRazor | ✅ Success | 2026-12-25 12:08 UTC (17:38 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/51782654770/artifacts/17847259909) |
| `main` | [`8783b46c`](https://github.com/7sarus/PGRazor/actions/runs/51782654763) | Merge branch 'main' of https://github.com/7sarus/PGRazor | ✅ Success | 2026-12-25 12:08 UTC (17:38 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/51782654763/artifacts/17847602639) |
| `main` | [`20e486bc`](https://github.com/7sarus/PGRazor/actions/runs/51434832222) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-23 20:49 UTC (02:19 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/51434832222/artifacts/17704853120) |
| `main` | [`20e486bc`](https://github.com/7sarus/PGRazor/actions/runs/51434832337) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-23 20:49 UTC (02:19 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/51434832337/artifacts/17705823187) |
| `main` | [`dc45b4b0`](https://github.com/7sarus/PGRazor/actions/runs/51366487590) | fix(sniper): clear PoGoCoordinates note on exact IV change and add wildcard tests | ✅ Success | 2026-12-23 15:16 UTC (20:46 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/51366487590/artifacts/17676964302) |
| `main` | [`dc45b4b0`](https://github.com/7sarus/PGRazor/actions/runs/51366487455) | fix(sniper): clear PoGoCoordinates note on exact IV change and add wildcard tests | ✅ Success | 2026-12-23 15:16 UTC (20:46 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/51366487455/artifacts/17676344632) |

## Repository layout

```text
.github/workflows/       CI and release automation
docs/                    Technical notes and release logs
pgrazor/src/             Java controls and overlay views
pgrazor/native/          C++ gameplay core and hooks
pgrazor/art/             ART bridge routines
pgrazor/zygisk/          Zygisk loader
pgrazor/root-installer/  Companion root installer APK
pgrazor/test/            Unit and integration test suites
tools/                   Build, verification, and packaging scripts
```

## License

Available under the [MIT License](LICENSE). Third-party dependencies keep their own licenses. This project is independent and has no affiliation with the game publisher.
