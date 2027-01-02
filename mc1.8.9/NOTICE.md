# luka Vulkan renderer (Minecraft 1.8.9)

This is luka's fork of **Astatine** by Ren Karuizawa (https://github.com/yeahhren/astatine), a Vulkan renderer for
Minecraft 1.8.9, based on upstream's `shaders` branch at `8a05b66` (2026-10-20). It is licensed under the GNU Affero
General Public License v3.0 only, like upstream; see `LICENSE.md`.

Copyright (C) 2026 Ren Karuizawa. Modifications copyright (C) 2026 luka.

Source code: https://github.com/lukalul/luka-vulkan

## Changes from upstream

- Presenting: the plain Vulkan swapchain is the default on Windows. Upstream presents through a DXGI swapchain, which in
  testing on an RTX 3070 cost a fixed ~0.8 ms per frame. `ASTATINE_PRESENTER=dxgi` selects the DXGI path, which now
  draws straight into the D3D12 back buffers and presents on its own thread.
- Optional profiler (`ASTATINE_PROFILE=1`): render-thread time per step and GPU time per kind of work every 2 seconds.
- Draws with alpha test off use a fragment shader without `discard`, with early depth testing.
- OpenGL compatibility layer (`src/main/java/yt/ren/astatine/compat`): LWJGL's GL11-GL33 classes are rewritten at load
  time so other mods' direct OpenGL calls work or do nothing instead of aborting the JVM. It covers state, matrices,
  immediate mode, display lists, scissor, textures, framebuffers (including RGBA16F, colour renderbuffers and split
  read/draw framebuffers), `glBlitFramebuffer`, `glReadPixels` with asynchronous read-back, `glPushAttrib` masks, and
  mods' own GLSL programs (compiled at run time with glslang).
- Built-in Vulkan ports of three of luka's GLSL programs (`native/shaders/program.frag`): an entity outline and the
  accumulate/resolve passes of a frame-blending renderer.
- Support for overlays made for the original game and OpenGL (`native/src/compat`, `native/src/overlay`,
  `compat/host`): off unless `ASTATINE_COMPAT=1` is set; luka's launcher sets it for 1.8.9 on Windows.
- Terrain: a lightweight terrain shader for bindless GPUs (`native/shaders/terrain_fast.*`), connected textures
  (`terrain/Ctm.kt`, tiles swapped in the native mesher), chests, ender chests and signs baked into the chunk mesh
  (`terrain/BakedBlockEntities.kt`), chunk build pacing from the `luka.chunkPace` system property, and render types
  -1/-2 honoured for hidden blocks.
- Entities and items: held and dropped item models drawn from cached meshes (`render/geometry/ItemMeshes.kt`), and a
  single transform op for model parts (`PART_TRANSFORM`).
- Faster immediate-mode vertex copies (tangents only in a shader-pack pass).
- Shader packs (since luka 1.8.0): Ren Karuizawa's Iris port (`src/iris`, `src/renderpearl`, `src/vendored`, the
  native `shaderpack/compiler` and `backend/`) is part of the build again, with luka's changes: inert without a pack,
  `shaderpack/ShaderpackApi` for luka's Shaders screen, packs in replay renders (growing descriptor pools, shader passes
  kept across mid-frame submits, terrain room reserved before a pack binds its pipeline), the enchantment glint with the
  pack's glint program, mods' immediate-mode drawing and luka's block outline through the pack, bounded GPU waits.
  Iris is under the GNU LGPL v3 (`third_party_licenses/LGPL.txt`). The Sodium-derived
  settings screen is not part of this fork.

## Connected textures

`src/main/kotlin/yt/ren/astatine/terrain/Ctm.kt` is luka's own implementation, written from OptiFine's public format
documentation (`doc/ctm.properties` and its template images) without reference to other implementations.

## Licence notice

This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General
Public License as published by the Free Software Foundation, version 3 of the License. It is distributed WITHOUT ANY
WARRANTY; see `LICENSE.md` for details.

## Third-party code

See `THIRD-PARTY.txt`.
