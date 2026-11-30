# Third-Party Notices

AgentDroid's original source code and documentation are licensed under the
[PolyForm Noncommercial License 1.0.0](LICENSE) (SPDX:
`PolyForm-Noncommercial-1.0.0`). That license applies only to material
authored for this project. It does not apply to, and does not alter or
restrict, any third-party component listed below.

This repository and the released APK redistribute the components in the table.
Full license texts are in [LICENSES/](LICENSES/). Where a component's upstream
license imposes a notice or source obligation, the relevant upstream copyright
and license file is included.

## At a glance

| Component | Version / provenance | License (SPDX) | Where |
| --- | --- | --- | --- |
| proot / proot_loader | Built from upstream proot for Android | `GPL-2.0-or-later` | `app/src/main/jniLibs/*/libproot.so`, `libproot_loader.so` |
| talloc | 2.4.2, statically linked into proot | `LGPL-3.0-or-later` | inside `libproot.so` |
| Termux terminal-emulator PTY JNI | Byte-identical to upstream `termux.c` | `Apache-2.0` (Termux exception) | `app/src/main/cpp/termux.c`, built as `libtermux.so` |
| Dropbear SSH | 2024.86, Android-patched | `MIT` | `app/src/main/jniLibs/*/libdropbear.so` |
| LibTomMath / LibTomCrypt | Statically linked into Dropbear | Public domain | inside `libdropbear.so` |
| OpenSSH sftp-server | Android build | `SSH-OpenSSH` | `app/src/main/jniLibs/*/libsftpserver.so` |
| JSch (mwiede fork) | 0.2.21 | `BSD-3-Clause` | Gradle dependency |
| Shizuku API / provider | 13.1.5 | `MIT` | Gradle dependency |
| OkHttp / Okio | 4.12.0 | `Apache-2.0` | Gradle dependency |
| AndroidX, Jetpack Compose | core-ktx 1.15.0, lifecycle 2.8.7, activity-compose 1.9.3, Compose BOM 2024.10.01 | `Apache-2.0` | Gradle dependencies |
| Kotlin, kotlinx-coroutines, kotlinx-serialization | 1.9.0 / 1.7.3 | `Apache-2.0` | Gradle dependencies |
| JUnit, MockWebServer, coroutines-test | test only | `EPL-1.0` / `Apache-2.0` | not shipped in the APK |

## proot and talloc

- Files: `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/libproot.so` and
  `libproot_loader.so`.
- Upstream: <https://github.com/proot-me/proot>.
- License: GNU General Public License v2.0 or later. Full text:
  [LICENSES/GPL-2.0.txt](LICENSES/GPL-2.0.txt) and
  [LICENSES/proot-COPYING.txt](LICENSES/proot-COPYING.txt).
- talloc 2.4.2 is statically linked into the prebuilt proot binary. talloc is
  licensed under LGPL-3.0-or-later; see
  [LICENSES/LGPL-3.0.txt](LICENSES/LGPL-3.0.txt) and
  [LICENSES/GPL-3.0.txt](LICENSES/GPL-3.0.txt). Because proot is
  GPL-2.0-or-later and GPLv3 is compatible with LGPLv3, the combined proot
  binary may be conveyed under GPLv3.
- Relationship to AgentDroid: proot is launched as a separate process by
  `TermuxBootstrapManager`; it is not linked into the Kotlin/JVM application.
  AgentDroid treats it as a separate program distributed alongside the app
  (mere aggregation). The noncommercial license for AgentDroid's original code
  does not apply to proot or talloc.
- Recipients' rights: the GPL grants the right to run, study, modify and
  redistribute proot, including for commercial purposes, provided the GPL is
  complied with. Nothing in AgentDroid's license restricts those rights.
- Source availability: the prebuilt binaries were built from upstream proot
  with talloc 2.4.2. The exact build scripts and any Android patches used for
  the checked-in binaries are **not recorded in this repository**. If you
  redistribute an APK containing these binaries, you are responsible for
  supplying the complete corresponding source and build information required
  by GPL-2.0. Upstream source: <https://github.com/proot-me/proot> and the
  talloc 2.4.2 release from the Samba project.

## Termux terminal-emulator PTY JNI

- Files: `app/src/main/cpp/termux.c` (built as `libtermux.so`) and the JNI
  wrapper `app/src/main/java/com/termux/terminal/JNI.java`.
- `termux.c` is byte-identical to
  `terminal-emulator/src/main/jni/termux.c` in
  <https://github.com/termux/termux-app> at the time of this notice.
- The Termux project states that the `termux/termux-app` repository is GPLv3
  only **except** that Terminal Emulator for Android code used by the
  `terminal-view` and `terminal-emulator` libraries is Apache-2.0; see
  [LICENSES/Termux-LICENSE.md](LICENSES/Termux-LICENSE.md). The terminal
  emulator is derived from Jack Palevich's Android Terminal Emulator and AOSP
  Terminal. AgentDroid relies on that Apache-2.0 exception and includes
  [LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt).
- If a court or the upstream project treats any portion of `termux.c` as
  GPLv3-only, GPLv3 governs that portion, and nothing in AgentDroid's license
  restricts the rights GPLv3 grants. In that case see
  [LICENSES/GPL-3.0.txt](LICENSES/GPL-3.0.txt).
- `JNI.java` in this repository is an original AgentDroid wrapper around the
  native methods; it is not copied from upstream.

## Dropbear, LibTomMath / LibTomCrypt

- File: `app/src/main/jniLibs/*/libdropbear.so` (version string
  `SSH-2.0-dropbear_2024.86`).
- Upstream: <https://github.com/mkj/dropbear>.
- License: MIT for Dropbear; LibTomMath and LibTomCrypt are public domain.
  Copyright (c) 2002-2020 Matt Johnston; portions copyright (c) 2004 Mihnea
  Stoenescu. The full Dropbear notice also covers its OpenSSH-derived files,
  PuTTY-derived `keyimport.c` and TweetNaCl; see
  [LICENSES/Dropbear-LICENSE.txt](LICENSES/Dropbear-LICENSE.txt) and
  [LICENSES/MIT.txt](LICENSES/MIT.txt).
- Modifications: built for Android and renamed to `libdropbear.so`; no other
  changes are recorded in this repository.

## OpenSSH sftp-server

- File: `app/src/main/jniLibs/*/libsftpserver.so`.
- Upstream: <https://github.com/openssh/openssh-portable>.
- License: OpenSSH BSD-style license. Full text:
  [LICENSES/SSH-OpenSSH.txt](LICENSES/SSH-OpenSSH.txt) and
  [LICENSES/OpenSSH-LICENCE.txt](LICENSES/OpenSSH-LICENCE.txt).
- The OpenSSH names and marks are not used to endorse AgentDroid.

## JSch (mwiede fork)

- Dependency: `com.github.mwiede:jsch:0.2.21`.
- Copyright (c) 2002-2015 Atsuhiko Yamanaka, JCraft, Inc.; mwiede fork
  contributors.
- License: BSD-3-Clause. Full text:
  [LICENSES/JSch-LICENSE.txt](LICENSES/JSch-LICENSE.txt) and
  [LICENSES/BSD-3-Clause.txt](LICENSES/BSD-3-Clause.txt).

## Shizuku API / provider

- Dependencies: `dev.rikka.shizuku:api:13.1.5` and
  `dev.rikka.shizuku:provider:13.1.5`.
- Copyright (c) 2021 RikkaW.
- License: MIT. Full text:
  [LICENSES/Shizuku-LICENSE.txt](LICENSES/Shizuku-LICENSE.txt) and
  [LICENSES/MIT.txt](LICENSES/MIT.txt).
- The Shizuku app itself is a separate download and is not bundled.

## OkHttp / Okio, AndroidX, Jetpack Compose, Kotlin, kotlinx

- Licenses: Apache-2.0. Full text:
  [LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt).
- Copyright holders and NOTICE files are those of the respective upstream
  projects: Square (OkHttp/Okio), The Android Open Source Project and JetBrains
  (AndroidX, Compose, Kotlin, kotlinx).
- No modifications are made to these libraries; they are consumed as published
  artifacts.

## Test-only dependencies

JUnit 4.13.2 (EPL-1.0), MockWebServer (Apache-2.0) and
kotlinx-coroutines-test (Apache-2.0) are `testImplementation` dependencies and
are not packaged in the release APK.

## Runtime downloads

At first run AgentDroid may download a Termux bootstrap archive from the Termux
project or a mirror. That archive is not part of this repository or the release
APK; the packages inside it remain under their own licenses, and AgentDroid is
not their distributor.

## Source and license requests

For the source of AgentDroid's original code, use this repository. For
third-party source, use the upstream links above. If you distribute a binary
containing proot, you must separately satisfy proot's GPL-2.0 source
obligations; see the warning in the proot section.

This notice is provided for compliance convenience and is not legal advice.
