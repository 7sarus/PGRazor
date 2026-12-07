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

| Branch | Commit | Last feature | Result | Run time |
| --- | --- | --- | --- | --- |
| `pr/walk-via-roads` | [`4c426982`](https://github.com/7sarus/PGRazor/actions/runs/47827988878) | fix(walk): cap distance, pace OSRM calls, fail bisection cleanly, abort cancel, and add privacy notice | ✅ Success | 2026-12-07 13:12 UTC (18:42 IST) |
| `pr/root-status-log` | [`0c452d1f`](https://github.com/7sarus/PGRazor/actions/runs/47827991595) | docs: document Root installer status rows and scrollable log box | ✅ Success | 2026-12-07 13:12 UTC (18:42 IST) |
| `pr/root-qs-tile` | [`3ec6863e`](https://github.com/7sarus/PGRazor/actions/runs/47827991309) | feat(root-installer): add PGRazor Quick Settings tile with state cache and stop prompt | ✅ Success | 2026-12-07 13:12 UTC (18:42 IST) |
| `pr/vgp-status-toggle` | [`baa023aa`](https://github.com/7sarus/PGRazor/actions/runs/47695319545) | docs: document VGP status pill visibility toggle | ✅ Success | 2026-12-06 20:04 UTC (01:34 IST) |
| `pr/root-launch-pogo` | [`742e3145`](https://github.com/7sarus/PGRazor/actions/runs/47693978790) | docs: document root installer launch controls and Quick Settings tile | ✅ Success | 2026-12-06 19:51 UTC (01:21 IST) |
| `pr/vgp-overlay-long-press` | [`62655a22`](https://github.com/7sarus/PGRazor/actions/runs/47680762672) | docs: document VGP overlay long-press mode toggle | ✅ Success | 2026-12-06 17:42 UTC (23:12 IST) |
| `pr/walk-via-roads` | [`1d68df39`](https://github.com/7sarus/PGRazor/actions/runs/47676539609) | Merge remote-tracking branch 'origin/main' into feature/walk-via-roads | ✅ Success | 2026-12-06 17:01 UTC (22:31 IST) |
| `pr/walk-via-roads` | [`1d68df39`](https://github.com/7sarus/PGRazor/actions/runs/47676539633) | Merge remote-tracking branch 'origin/main' into feature/walk-via-roads | ❌ Failure | 2026-12-06 17:01 UTC (22:31 IST) |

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
