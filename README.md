# luka Vulkan renderer

A Vulkan renderer for Minecraft 1.8.9 and 1.7.10 (Fabric through [Ornithe](https://ornithemc.net)). It replaces the
game's OpenGL rendering with a Vulkan renderer written in C++, driven by a Kotlin/Java mod.

This is luka's fork of **[Astatine](https://github.com/yeahhren/astatine) by Ren Karuizawa**. All the core renderer
design is Ren's; luka added an OpenGL compatibility layer, connected textures, a 1.7.10 port with threaded terrain
meshing, and performance work. OptiFine-format shader packs work through Ren's Vulkan port of
[Iris](https://github.com/IrisShaders/Iris) (GNU LGPL v3), which luka brought to 1.7.10 and to replay renders. See [NOTICE.md](NOTICE.md) for the list of changes. It is the renderer behind the
"Vulkan" option in the luka client's launcher.

## Versions

| Folder | Minecraft | Jar |
|---|---|---|
| [`mc1.8.9`](mc1.8.9) | 1.8.9 | `astatine-0.1.0+mc1.8.9.jar` |
| [`mc1.7.10`](mc1.7.10) | 1.7.10 | `astatine-0.1.0+mc1.7.10.jar` |

Each folder is a standalone Gradle project.

Runtime requirements: Java 25, Fabric Loader 0.19.5+, Fabric Language Kotlin, [pylon](https://maven.cloverclient.com)
0.2.2+ (SDL3 window), and a GPU with a Vulkan 1.2 driver. The jar luka ships carries Windows x64 and Linux x64 natives.

## Building

Windows x64, with the Visual Studio 2022 C++ Build Tools, CMake, Ninja, the Vulkan SDK (1.4.363), Git, JDK 21 and
JDK 25. Full steps are in each folder's `BUILDING.md`; in short:

```
cd mc1.8.9
build-native.bat
gradlew build -x configureNative -x buildNative "-Porg.gradle.java.installations.paths=<JDK 21>,<JDK 25>"
```

The jar is in `build/libs`. On Linux (g++ 12+, CMake, Ninja, Vulkan SDK) a plain `./gradlew build` also runs the
native build through the `configureNative`/`buildNative` tasks. Keep the checkout in a short path (for example `C:\src\luka-vulkan`): the native build
creates deep paths and MSVC fails with C1083 when they get too long. Remove MinGW from `PATH` for the native step.

## Licence

GNU Affero General Public License v3.0 only (`AGPL-3.0-only`), the same licence as upstream Astatine. See
[LICENSE.md](LICENSE.md). Third-party parts built into the native library keep their own licences; see each folder's
`THIRD-PARTY.txt`.

Copyright (C) 2026 Ren Karuizawa (Astatine). Modifications copyright (C) 2026 luka.
