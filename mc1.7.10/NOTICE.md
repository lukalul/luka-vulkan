# luka Vulkan renderer (Minecraft 1.7.10)

This is luka's port to Minecraft 1.7.10 of its fork of **Astatine** by Ren Karuizawa
(https://github.com/yeahhren/astatine), a Vulkan renderer for Minecraft 1.8.9. It is licensed under the GNU Affero
General Public License v3.0 only, like upstream; see `LICENSE.md`.

Copyright (C) 2026 Ren Karuizawa. Modifications copyright (C) 2026 luka.

Source code: https://github.com/lukalul/luka-vulkan

## Changes

Everything listed in `../mc1.8.9/NOTICE.md`, except baked block entities, item meshes and the 1.8.9 model-based
terrain path, plus:

- Mixins and terrain building retargeted to 1.7.10's block renderer and Tessellator.
- Threaded terrain meshing (`terrain/async`): min(3, cores - 2) worker threads with section snapshots and per-thread
  Tessellators; `compat/AsyncBoundsPlugin` rewrites block-bounds access so blocks can be meshed off the game thread.
  Off with `-Dluka.asyncTerrain=false` or `ASTATINE_ASYNC_TERRAIN=0`.
- Native terrain changes for 1.7.10 sections (`native/src/terrain`).
- Shader packs (since luka 1.8.0): Ren Karuizawa's Iris port (`src/iris`, `src/renderpearl`, `src/vendored`, the
  native `shaderpack/compiler` and `backend/`), ported by luka from the 1.8.9 tree to 1.7.10's renderers and
  Tessellator, inert without a pack, with the same `shaderpack/ShaderpackApi` and replay-render fixes. Iris is under the GNU LGPL v3 (`third_party_licenses/LGPL.txt`).

## Connected textures

`terrain/ConnectedTextures.kt` with `CtmPacks.kt`, `CtmParser.kt` and `CtmRule.kt` are luka's own implementation,
written from OptiFine's public format documentation (`doc/ctm.properties` and its template images) and luka's own
1.8.9 `Ctm.kt`, without reference to other implementations. Tiles join the block atlas as `luka_ctm:<path>` sprites.

## Licence notice

This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General
Public License as published by the Free Software Foundation, version 3 of the License. It is distributed WITHOUT ANY
WARRANTY; see `LICENSE.md` for details.

## Third-party code

See `THIRD-PARTY.txt`.
