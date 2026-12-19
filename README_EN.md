# STRATUM · 层界

**0.32.14** · Android 10+ · ARM64 · [简体中文](README.md)

Back up photos and projects before migrating from an older debug build. See [CHANGELOG.md](CHANGELOG.md).

[Corresponding source and relinking](THIRD_PARTY.md) for all 149 prebuilt libraries. The matching STRATUM-0.32.14-source-local.zip and STRATUM-0.32.14-third-party-local.zip archives are provided at no extra charge under Releases → v0.32.14 → Assets.

STRATUM is an astrophotography app for Android phones and tablets. Connect to an INDI server on your local network to plan targets, align the mount, guide and capture exposures. You can also calibrate, align, stack and edit existing FITS images on the device.

[0.32.14 Manual](docs/manuals/MANUAL.md#english-summary-02903214) · [Observing guide](docs/manuals/observing.md) · [Equipment & guiding](docs/manuals/GUIDE.md#english-quick-start) · [0.28 manual archive (PDF)](docs/manuals/STRATUM%20层界%200.28%20·%20操作手册.pdf) · [Version history](CHANGELOG.md)

| Deep-sky processing | Local Siril scripts |
| --- | --- |
| ![Processing a simulated capture](docs/images/stack.png) | ![Running PixelMath on M31](docs/images/siril.png) |

## First session

- **Offline** — Try practice mode or select a FITS image in the gallery and run local Siril scripts (see [Siril build & engine notes](native/siril/README.md)). Only open trusted scripts and data.
- **At the telescope** — Connect to INDI, assign the main camera and check the optical train. Take a short exposure and verify the image, storage path and equipment state before running a sequence. Stay with the equipment.
- **After capture** — Organize light, dark, flat and bias frames in the gallery. Export originals and projects before upgrading or uninstalling.

## Build and test

Install JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` and open the repository root in Android Studio or run the following command.

```sh
./gradlew :app:assembleDebug
```

The output is `app/build/outputs/apk/debug/app-debug.apk`. The first build downloads dependencies. The repository includes ARM64 libraries and offline assets. Desktop KStars, desktop Siril and Git submodules are unnecessary for a standard build. Download blind plate-solving indexes separately.

Run `./tools/verify.sh` with CMake, a C/C++ compiler, zlib development files and Python 3 installed. It builds the host JNI library and debug APK and runs local unit tests. Tests requiring external data or simulators run separately.

See the [development guide](docs/development/README.md), [Siril build notes](native/siril/README.md), [validation records](validation/v3214/README.md), [contribution guide](CONTRIBUTING.md) and [security guidance](SECURITY.md). The detailed guides are in Chinese.

## Distribution

STRATUM's own source is licensed under [GPL-3.0-or-later](COPYING). Third-party code and data retain their respective terms. Review the [catalogue terms](docs/development/redistribution.md), [runtime source requirements](native/siril/README.md#第三方组件和许可证) and [release checklist](docs/development/release.md) before redistributing builds.
