# PGRazor (Fork)

This repository is a fork of [PGRazor](https://github.com/jpitty03/PGRazor) by [jpitty03](https://github.com/jpitty03) ([project website](https://jpitty03.github.io/PGRazor/) | [upstream releases](https://github.com/jpitty03/PGRazor/releases)).

This fork builds and ships the Zygisk root module (`PGRazor-Root-module.zip`) and its companion installer (`PGRazor-Root.apk`). For the original documentation, non-root APK builds, and `x86_64` emulator support, see [jpitty03/PGRazor](https://github.com/jpitty03/PGRazor).

## Changes from upstream

- Release workflows build only the Zygisk module and root installer; non-root APK packaging is disabled.
- Root and native builds ship only the `arm64-v8a` binary; the `x86_64` binary is omitted, so MuMu and other `x86_64` emulators are not supported.
- CI and release jobs run on `ubuntu-latest` instead of `windows-latest`, and the Python build scripts locate Android SDK tools on both Linux and Windows without hardcoded `.bat` or `.exe` names.
- Pushes to `feature/**` and `pr/**` trigger the release workflow and stamp the branch name and short commit SHA into the version string.
- Community links in Settings and the release footer point to [Telegram](https://t.me/devvdump) instead of Discord.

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
| `main` | [`95da53b0`](https://github.com/7sarus/PGRazor/actions/runs/48829307662) | feat(sniper,transfer): add x/x/x custom IV rules and non-shiny sniper mode | ✅ Success | 2026-12-11 16:49 UTC (22:19 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/48829307662/artifacts/16546792343) |
| `main` | [`95da53b0`](https://github.com/7sarus/PGRazor/actions/runs/48829307681) | feat(sniper,transfer): add x/x/x custom IV rules and non-shiny sniper mode | ✅ Success | 2026-12-11 16:49 UTC (22:19 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/48829307681/artifacts/16545148888) |
| `main` | [`977d1041`](https://github.com/7sarus/PGRazor/actions/runs/48777625372) | ci: remove discord release announcement workflow and job | ✅ Success | 2026-12-11 11:55 UTC (17:25 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/48777625372/artifacts/16518163993) |
| `main` | [`977d1041`](https://github.com/7sarus/PGRazor/actions/runs/48777606850) | ci: remove discord release announcement workflow and job | ✅ Success | 2026-12-11 11:55 UTC (17:25 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/48777606850/artifacts/16518198990) |
| `main` | [`977d1041`](https://github.com/7sarus/PGRazor/actions/runs/48777606824) | ci: remove discord release announcement workflow and job | ✅ Success | 2026-12-11 11:55 UTC (17:25 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/48777606824/artifacts/16518403421) |
| `main` | [`1f523a4a`](https://github.com/7sarus/PGRazor/actions/runs/48776558645) | docs(release): add release notes and changelog for v1.0.0-b.531 | ✅ Success | 2026-12-11 11:48 UTC (17:18 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/48776558645/artifacts/16519986199) |
| `main` | [`1f523a4a`](https://github.com/7sarus/PGRazor/actions/runs/48776558555) | docs(release): add release notes and changelog for v1.0.0-b.531 | ✅ Success | 2026-12-11 11:48 UTC (17:18 IST) | [PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/48776558555/artifacts/16518771818) |
| `main` | [`e613711f`](https://github.com/7sarus/PGRazor/actions/runs/48746328662) | Merge upstream/main (v0.3.18..v0.3.19, f4c2d7b) into main | ✅ Success | 2026-12-11 08:36 UTC (14:06 IST) | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/48746328662/artifacts/16501685598) |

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
