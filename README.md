# PGRazor (Fork)

This repository is a fork of [PGRazor](https://github.com/jpitty03/PGRazor) by [jpitty03](https://github.com/jpitty03) ([project website](https://jpitty03.github.io/PGRazor/) | [upstream releases](https://github.com/jpitty03/PGRazor/releases)).

This fork builds and ships the Zygisk root module (`PGRazor-Root-module.zip`) and its companion installer (`PGRazor-Root.apk`). For the original documentation, non-root APK builds, and `x86_64` emulator support, see [jpitty03/PGRazor](https://github.com/jpitty03/PGRazor).

## Changes from upstream

- Release workflows build only the Zygisk module and root installer; non-root APK packaging is disabled.
- Root and native builds ship only the `arm64-v8a` binary; the `x86_64` binary is omitted, so MuMu and other `x86_64` emulators are not supported.
- CI and release jobs run on `ubuntu-latest` instead of `windows-latest`, and the Python build scripts locate Android SDK tools on both Linux and Windows without hardcoded `.bat` or `.exe` names.
- Pushes to `feature/**` and `pr/**` trigger the release workflow and stamp the branch name and short commit SHA into the version string.
- Community links in Settings and the release footer point to [Telegram](https://t.me/devvdump) instead of Discord.

### Not included or changed

- The Feeds chooser omits LivePokeMap and Hot Raids. This only describes the chooser; it does not remove other Hot Raids functionality.
- Shiny Sniper is fork-specific: it searches PoGoCoordinates only, has no Discord sign-in gate, and adds exact A/D/S IV filtering. Upstream's catch-all, Zorua, and Backgrounds-only sniper changes are not carried over.
- Upstream Area Catch, Radius Spin, reward bubbles/toasts, and the Auto Catch-to-Autopilot rename are not included.
- Mini window / picture-in-picture is not available from the quick menu.

### Added or customized in this fork

- Road-following map routing adds walk-via-roads and double-tap teleport modes.
- Instant map loading and Battery Minimal map controls adjust map refresh and rendering.
- External gamepad support adds joystick and button input.
- The root installer adds a Quick Settings tile and separate launch actions for vanilla Pokémon GO and PGRazor.
- Pokémon export supports PvPoke CSV and JSON formats.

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
| `main` | [`747eee68`](https://github.com/7sarus/PGRazor/actions/runs/49855445721) | fix: drop duplicate pokemon-dump publish dispatch in Control | ✅ Success | 2026-12-16 17:09 UTC (22:39 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/49855445721/artifacts/17027570449) |
| `main` | [`747eee68`](https://github.com/7sarus/PGRazor/actions/runs/49855445669) | fix: drop duplicate pokemon-dump publish dispatch in Control | ✅ Success | 2026-12-16 17:09 UTC (22:39 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/49855445669/artifacts/17026118887) |
| `main` | [`500a0f4c`](https://github.com/7sarus/PGRazor/actions/runs/49805317548) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-16 13:15 UTC (18:45 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/49805317548/artifacts/17003593408) |
| `main` | [`500a0f4c`](https://github.com/7sarus/PGRazor/actions/runs/49805317539) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-16 13:15 UTC (18:45 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/49805317539/artifacts/17003163178) |
| `main` | [`8953fe0d`](https://github.com/7sarus/PGRazor/actions/runs/49345968718) | feat(feeds): hide LivePokeMap and Hot Raids entries | ✅ Success | 2026-12-14 17:18 UTC (22:48 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/49345968718/artifacts/16787528184) |
| `main` | [`8953fe0d`](https://github.com/7sarus/PGRazor/actions/runs/49345968658) | feat(feeds): hide LivePokeMap and Hot Raids entries | ✅ Success | 2026-12-14 17:18 UTC (22:48 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/49345968658/artifacts/16788277098) |
| `main` | [`b4b37553`](https://github.com/7sarus/PGRazor/actions/runs/49345417776) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-14 17:15 UTC (22:45 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/49345417776/artifacts/16788002428) |
| `main` | [`b4b37553`](https://github.com/7sarus/PGRazor/actions/runs/49345417765) | Merge remote-tracking branch 'origin/main' | ✅ Success | 2026-12-14 17:15 UTC (22:45 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/49345417765/artifacts/16786347419) |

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
