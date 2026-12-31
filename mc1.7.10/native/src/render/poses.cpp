#include "render/poses.h"

#include "core/flags.h"
#include "render/renderer.h"
#include "core/crash.h"
#include "core/error.h"
#include "core/log.h"
#include "core/prof.h"
#include "render/geometry.h"
#include "render/pipeline_key.h"
#include "render/pipelines.h"
#include "render/targets.h"
#include "render/texture.h"
#include "backend/backend.h"
#include "terrain/terrain.h"
#include "vulkan/descriptors.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"
#include "vulkan/instance.h"
#include "vulkan/memory.h"
#include "vulkan/render_pass.h"
#include "vulkan/dxgi_presenter.h"
#include "vulkan/offscreen_presenter.h"
#include "vulkan/swapchain.h"
#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <optional>
#include <algorithm>
#include <cmath>

namespace at {
    namespace {
        // The part of an environment that belongs to the body and not to the frame.
        void keepOwn(EnvironmentBlock &block) {
            std::memset(block.projection, 0, sizeof(block.projection));
            std::memset(block.lightPosition, 0, sizeof(block.lightPosition));
            std::memset(block.fogColor, 0, sizeof(block.fogColor));
            std::memset(block.fogParams, 0, sizeof(block.fogParams));
            block.flags[2] = 0;
        }

        u64 keyOf(const EnvironmentBlock &block) {
            u64 hash = 0xcbf29ce484222325ull;
            u64 words[sizeof(EnvironmentBlock) / 8];
            std::memcpy(words, &block, sizeof(block));
            for (u64 word: words) hash = (hash ^ word) * 0x9E3779B97F4A7C15ull, hash ^= hash >> 29;
            return hash | 1;
        }

        struct Parts {
            float turn[4], place[3], size[3];
        };

        // Takes a matrix apart into place, turn and size. False when it leans, which these three cannot say.
        bool takeApart(const float *m, Parts &out) {
            float axis[3][3];
            for (int c = 0; c < 3; c++) {
                const float *column = m + c * 4;
                float length = std::sqrt(column[0] * column[0] + column[1] * column[1] + column[2] * column[2]);
                if (!(length > 1e-9f)) return false;
                out.size[c] = length;
                for (int r = 0; r < 3; r++) axis[c][r] = column[r] / length;
                out.place[c] = m[12 + c];
            }
            auto dot = [&](int a, int b) { return axis[a][0] * axis[b][0] + axis[a][1] * axis[b][1] + axis[a][2] * axis[b][2]; };
            if (std::fabs(dot(0, 1)) > 1e-3f || std::fabs(dot(0, 2)) > 1e-3f || std::fabs(dot(1, 2)) > 1e-3f) return false;
            float determinant = axis[0][0] * (axis[1][1] * axis[2][2] - axis[2][1] * axis[1][2]) -
                                axis[1][0] * (axis[0][1] * axis[2][2] - axis[2][1] * axis[0][2]) +
                                axis[2][0] * (axis[0][1] * axis[1][2] - axis[1][1] * axis[0][2]);
            if (determinant < 0.0f) { // mirrored
                out.size[0] = -out.size[0];
                for (float &v: axis[0]) v = -v;
            }
            float xx = axis[0][0], yy = axis[1][1], zz = axis[2][2], trace = xx + yy + zz;
            float *q = out.turn;
            if (trace > 0.0f) {
                float s = std::sqrt(std::max(trace + 1.0f, 0.0f)) * 2.0f;
                q[3] = 0.25f * s, q[0] = (axis[1][2] - axis[2][1]) / s, q[1] = (axis[2][0] - axis[0][2]) / s, q[2] = (axis[0][1] - axis[1][0]) / s;
            } else if (xx > yy && xx > zz) {
                float s = std::sqrt(std::max(1.0f + xx - yy - zz, 0.0f)) * 2.0f;
                q[3] = (axis[1][2] - axis[2][1]) / s, q[0] = 0.25f * s, q[1] = (axis[1][0] + axis[0][1]) / s, q[2] = (axis[2][0] + axis[0][2]) / s;
            } else if (yy > zz) {
                float s = std::sqrt(std::max(1.0f + yy - xx - zz, 0.0f)) * 2.0f;
                q[3] = (axis[2][0] - axis[0][2]) / s, q[0] = (axis[1][0] + axis[0][1]) / s, q[1] = 0.25f * s, q[2] = (axis[2][1] + axis[1][2]) / s;
            } else {
                float s = std::sqrt(std::max(1.0f + zz - xx - yy, 0.0f)) * 2.0f;
                q[3] = (axis[0][1] - axis[1][0]) / s, q[0] = (axis[2][0] + axis[0][2]) / s, q[1] = (axis[2][1] + axis[1][2]) / s, q[2] = 0.25f * s;
            }
            float length = std::sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            for (int i = 0; i < 4; i++) q[i] /= length;
            return true;
        }

        // One part as the vertex shader reads it (fixed_function.vert): start and end in the places of the two matrices.
        void pack(DrawRecord &record, const DrawRecord &start) {
            Parts a, b;
            float *to = record.modelView; // 16 floats, then 8 of the normal matrix
            float data[24];
            bool leans = !takeApart(start.modelView, a) || !takeApart(record.modelView, b);
            if (leans) {
                for (int row = 0; row < 3; row++) {
                    for (int c = 0; c < 4; c++) {
                        data[row * 4 + c] = start.modelView[c * 4 + row];
                        data[12 + row * 4 + c] = record.modelView[c * 4 + row];
                    }
                }
            } else {
                float dot = a.turn[0] * b.turn[0] + a.turn[1] * b.turn[1] + a.turn[2] * b.turn[2] + a.turn[3] * b.turn[3];
                for (int i = 0; i < 4; i++) {
                    data[i] = a.turn[i];
                    data[4 + i] = dot < 0.0f ? -b.turn[i] : b.turn[i]; // the short way round
                }
                for (int i = 0; i < 3; i++) {
                    data[8 + i] = a.place[i];
                    data[12 + i] = b.place[i];
                    data[16 + i] = a.size[i];
                    data[20 + i] = b.size[i];
                }
                data[11] = data[15] = data[19] = data[23] = 0.0f;
            }
            float factorA = start.normalMatrix[0][3], factorB = record.normalMatrix[0][3];
            std::memcpy(to, data, 64);
            std::memcpy(&record.normalMatrix[0][0], data + 16, 32);
            record.normalMatrix[2][0] = factorA;
            record.normalMatrix[2][1] = factorB;
            record.normalMatrix[2][2] = 0.0f;
            record.normalMatrix[2][3] = leans ? 1.0f : 0.0f;
        }

        void dropMesh(Renderer &renderer, Mesh *mesh) {
            if (--mesh->recorded == 0 && mesh->released) renderer.releaseMesh(mesh);
        }
    }

    void Renderer::poseBegin(u32 id) {
        if (poses.bodies.size() <= id) poses.bodies.resize(id + 1);
        poses.recording = &poses.bodies[id];
        poses.recording->live = true;
        poses.taken.clear();
        poses.failed = !capturing;
        poses.environmentKnown = false;
    }

    // A mesh drawn while a body is being recorded.
    void Renderer::poseDraw(Mesh *mesh, u32 topology, u32 vertices, bool flat) {
        Poses::Recording &taken = poses.taken;
        if (poses.failed || taken.draws.size() == Poses::MAX_DRAWS || state.customProgramValue != 0) {
            poses.failed = true;
            return;
        }
        if (state.dirty & RenderState::TEXTURES) resolveTextures();
        if (!poses.environmentKnown || (state.dirty & RenderState::ENVIRONMENT)) {
            EnvironmentBlock block{};
            writeEnvironment(&block, target->pass.flipY());
            for (int i = 1; i < 4; i++) block.alphaReference[i] = 0.0f;
            keepOwn(block);
            size_t at = 0;
            while (at < taken.environments.size() && std::memcmp(&taken.environments[at], &block, sizeof(block)) != 0) at++;
            if (at == taken.environments.size()) {
                if (at == Poses::MAX_ENVIRONMENTS) {
                    poses.failed = true;
                    return;
                }
                taken.environments.push_back(block);
            }
            currentEnvironment = static_cast<i32>(at);
            poses.environmentKnown = true;
            state.dirty &= ~RenderState::ENVIRONMENT;
        }
        const GeometryPool *pool = mesh->pool;
        Device &device = *contextValue->device;
        Poses::State wanted{};
        wanted.pipelineState = state.pipelineState();
        wanted.layout = mesh->layout;
        wanted.topology = topology;
        wanted.buffers[0] = pool->positions ? pool->positions->handle : pool->attributes->handle;
        wanted.buffers[1] = pool->positions && pool->attributes ? pool->attributes->handle : VK_NULL_HANDLE;
        wanted.flat = flat;
        drawOrder(wanted.pipelineState, wanted.ordered, wanted.addsLight);
        wanted.lineWidth = device.wideLines ? std::clamp(state.lineWidthValue, 1.0f, device.lineWidthMax) : 1.0f;
        wanted.biasUnits = state.offsetUnits;
        wanted.biasFactor = state.offsetFactor;
        size_t at = 0;
        while (at < poses.states.size() && !(poses.states[at] == wanted)) at++;
        if (at == poses.states.size()) {
            poses.states.push_back(wanted);
            poses.resolved.push_back(0);
            poses.resolvedAge.push_back(0);
        }
        auto bound = [&](int unit) {
            Texture *texture = state.boundTexture(unit);
            return texture && state.textureEnabled(unit) ? texture : nullptr;
        };
        taken.draws.push_back({mesh, static_cast<u32>(at), vertices, {bound(0), bound(1)}});
        DrawRecord &record = taken.records.emplace_back();
        writeRecord(&record, textureFlags, static_cast<i32>(textureHandles[0]), static_cast<i32>(textureHandles[1]));
        if (!state.lighting) record.normalMatrix[0][3] = 1.0f;
    }

    /** which: 0 = as the tick starts, 1 = as it ends, the last end becoming the start, 2 = as it ends, the start stays. */
    void Renderer::poseEnd(i32 which, bool good) {
        Poses::Body *body = poses.recording;
        poses.recording = nullptr;
        // what was set while recording was never written into a frame
        state.dirty |= RenderState::ALL;
        recordIndex = -1;
        lastCapture.valid = false;
        if (!body || !good || poses.failed) return;
        Poses::Recording &taken = poses.taken;
        size_t count = taken.records.size(), environmentCount = taken.environments.size();
        auto sameParts = [&](const std::vector<Poses::Draw> &other) {
            if (other.size() != count) return false;
            for (size_t i = 0; i < count; i++) if (other[i].mesh != taken.draws[i].mesh) return false;
            return true;
        };
        if (which == 0) {
            if (!body->ready || !sameParts(body->end.draws) || environmentCount != body->end.environments.size()) return;
            body->start = taken.records;
            body->startEnvironments = taken.environments;
        } else {
            bool same = body->ready && sameParts(body->end.draws) && environmentCount == body->end.environments.size();
            if (!same) {
                body->start = taken.records;
                body->startEnvironments = taken.environments;
            } else if (which == 1) {
                body->start.swap(body->end.records);
                body->startEnvironments.swap(body->end.environments);
            }
            for (Poses::Draw &draw: taken.draws) draw.mesh->recorded++;
            for (Poses::Draw &draw: body->end.draws) dropMesh(*this, draw.mesh);
            body->end.draws.swap(taken.draws);
            body->end.records.swap(taken.records);
            body->end.environments.swap(taken.environments);
            body->ready = true;
        }
        body->environmentKeys.assign(environmentCount, 0);
        for (size_t i = 0; i < environmentCount; i++) {
            const EnvironmentBlock &end = body->end.environments[i];
            EnvironmentBlock &start = body->startEnvironments[i];
            float moved[2] = {end.textureMatrix0[12] - start.textureMatrix0[12], end.textureMatrix0[13] - start.textureMatrix0[13]};
            if (std::fabs(moved[0]) > 0.5f || std::fabs(moved[1]) > 0.5f) {
                // a pattern that began again from its other end: go on as over the last tick
                std::memcpy(start.textureMatrix0, end.textureMatrix0, 64);
                start.textureMatrix0[12] -= body->slide[i][0];
                start.textureMatrix0[13] -= body->slide[i][1];
            } else {
                body->slide[i][0] = moved[0], body->slide[i][1] = moved[1];
            }
            if (std::memcmp(start.textureMatrix0, end.textureMatrix0, 64) == 0) body->environmentKeys[i] = keyOf(end);
        }
        poseLeaveTable(*body);
        body->packed = body->end.records;
        for (size_t i = 0; i < body->packed.size(); i++) pack(body->packed[i], body->start[i]);
    }

    void Renderer::poseLeaveTable(Poses::Body &body) {
        if (body.base == ~0u) return;
        u32 base = body.base, block = body.block, age = body.tableAge;
        body.base = ~0u;
        // frames on their way to the screen still read it
        defer([this, base, block, age] {
            if (age == poses.tableAge) poses.freeBlocks[block].push_back(base);
        });
    }

    void Renderer::poseFree(u32 id) {
        if (id >= poses.bodies.size()) return;
        Poses::Body &body = poses.bodies[id];
        poseLeaveTable(body);
        for (Poses::Draw &draw: body.end.draws) dropMesh(*this, draw.mesh);
        body = Poses::Body{};
    }

    // This picture goes away: what was recorded with it goes on without.
    void Renderer::poseForget(const Texture *texture) {
        for (Poses::Body &body: poses.bodies)
            for (Poses::Draw &draw: body.end.draws)
                for (Texture *&used: draw.textures) if (used == texture) used = nullptr;
    }

    // The tables were made anew: nothing recorded is in them any more.
    void Renderer::poseTableLost() {
        for (Poses::Body &body: poses.bodies) body.base = ~0u;
        for (auto &blocks: poses.freeBlocks) blocks.clear();
        poses.tableUsed = 0;
        poses.tableAge++;
    }

    bool Renderer::poseEnterTable(Poses::Body &body) {
        u32 count = static_cast<u32>(body.packed.size());
        int block = Poses::blockSize(count);
        u32 base;
        if (auto &blocks = poses.freeBlocks[block]; !blocks.empty()) {
            base = blocks.back();
            blocks.pop_back();
        } else if (u32 size = 8u << block; poses.tableUsed + size <= Poses::TABLE_RECORDS) {
            base = poses.tableUsed;
            poses.tableUsed += size;
        } else {
            return false;
        }
        std::memcpy(records->address((records->frameSize * FRAMES) + static_cast<u64>(base) * sizeof(DrawRecord)), body.packed.data(),
                    static_cast<size_t>(count) * sizeof(DrawRecord));
        body.base = base;
        body.block = static_cast<u32>(block);
        body.tableAge = poses.tableAge;
        return true;
    }

    u32 Renderer::posePacketState(u32 index) {
        if (poses.resolvedAge[index] == poses.packetAge) return poses.resolved[index];
        const Poses::State &wanted = poses.states[index];
        VkPipeline pipeline = contextValue->pipelines->get(
            key::draw(wanted.pipelineState, wanted.topology, target->pass.id, wanted.layout->id), *wanted.layout, target->pass);
        DynamicState dynamic{};
        dynamic.viewport = currentViewport();
        dynamic.scissor = currentScissor();
        dynamic.lineWidth = wanted.lineWidth;
        dynamic.biasUnits = wanted.biasUnits;
        dynamic.biasFactor = wanted.biasFactor;
        size_t at = 0;
        while (at < dynamicStates.size() && std::memcmp(&dynamicStates[at], &dynamic, sizeof(dynamic)) != 0) at++;
        if (at == dynamicStates.size()) {
            dynamicStates.push_back(dynamic);
            state.dirty |= RenderState::VIEWPORT; // the next plain draw looks at its own again
        }
        PacketState packetState{pipeline, {wanted.buffers[0], wanted.buffers[1]}, {0, 0}, static_cast<u32>(at), wanted.flat};
        size_t known = 0;
        while (known < packetStates.size() && !(packetStates[known] == packetState)) known++;
        if (known == packetStates.size()) packetStates.push_back(packetState);
        poses.resolved[index] = static_cast<u32>(known);
        poses.resolvedAge[index] = poses.packetAge;
        return static_cast<u32>(known);
    }

    // One recorded body in this frame, at x, y, z from the camera, a share of the tick after its start.
    void Renderer::poseShow(u32 id, float x, float y, float z, float share) {
        if (id >= poses.bodies.size() || !poses.bodies[id].ready || !capturing) return;
        Poses::Body &body = poses.bodies[id];
        u32 count = static_cast<u32>(body.packed.size());
        if (count == 0) return;
        ensureRecording();
        if (records->remaining(sizeof(DrawRecord)) < sizeof(DrawRecord) * (count + 2) ||
            environments->remaining(sizeof(EnvironmentBlock)) < sizeof(EnvironmentBlock) * (Poses::MAX_ENVIRONMENTS + 2)) {
            submitWhy = "flush:rings-full(poses)";
            growWanted = true;
            flush();
        }
        reserve(0);
        if (!beginPass()) return;

        // a picture can have been given a new image since (a skin that came in)
        bool changed = false;
        for (int unit = 0; unit < 2; unit++) {
            const i32 mask = unit == 0 ? 1 | 3 << 2 : 2 | 3 << 4;
            Texture *last = nullptr;
            i32 handle = static_cast<i32>(fallback->handle()), look = 0;
            for (u32 i = 0; i < count; i++) {
                if (Texture *texture = body.end.draws[i].textures[unit]; texture != last) {
                    last = texture;
                    if (texture && texture->complete()) {
                        texture->usedSerial = serial;
                        look = (1 << unit) | static_cast<i32>(texture->clampFlags() << (2 + unit * 2));
                        handle = static_cast<i32>(texture->handle());
                    } else {
                        look = 0;
                        handle = static_cast<i32>(fallback->handle());
                    }
                }
                DrawRecord &record = body.packed[i];
                if (record.textures[unit] == handle && (record.textures[2] & mask) == look) continue;
                record.textures[unit] = handle;
                record.textures[2] = (record.textures[2] & ~mask) | look;
                changed = true;
            }
        }
        if (changed) poseLeaveTable(body);

        u64 base;
        if (body.base != ~0u || poseEnterTable(body)) {
            base = records->frameSize * FRAMES / sizeof(DrawRecord) + body.base;
        } else {
            u64 offset = records->allocate(static_cast<u64>(count) * sizeof(DrawRecord), sizeof(DrawRecord));
            std::memcpy(records->address(offset), body.packed.data(), static_cast<size_t>(count) * sizeof(DrawRecord));
            base = offset / sizeof(DrawRecord);
        }

        // the frame's part of the environments, once for all bodies as long as nothing in it changes
        float range = state.fogEndValue - state.fogStartValue;
        const float fog[4] = {state.fogStartValue, state.fogEndValue, state.fogDensityValue, range != 0.0f ? 1.0f / range : 0.0f};
        float projection[16];
        std::memcpy(projection, state.projection.top(), 64);
        for (int column = 0; column < 4; column++) {
            float *c = projection + column * 4;
            if (target->pass.flipY()) c[1] = -c[1];
            c[2] = 0.5f * (c[2] + c[3]);
        }
        EnvironmentBlock &now = poses.now;
        if (poses.writtenAge != poses.packetAge || std::memcmp(now.projection, projection, 64) != 0 ||
            std::memcmp(now.lightPosition, state.lightPositions, 32) != 0 || std::memcmp(now.fogParams, fog, 16) != 0 ||
            std::memcmp(now.fogColor, state.fogColorValue, 16) != 0) {
            poses.written.clear();
            poses.writtenAge = poses.packetAge;
            std::memcpy(now.projection, projection, 64);
            std::memcpy(now.lightPosition, state.lightPositions, 32);
            std::memcpy(now.fogParams, fog, 16);
            std::memcpy(now.fogColor, state.fogColorValue, 16);
            now.flags[2] = state.fogModeValue == gl::LINEAR ? 0 : (state.fogModeValue == gl::EXP ? 1 : 2);
        }

        DrawRecord own{};
        std::memcpy(own.modelView, state.modelView.top(), 64);
        mat4::translate(own.modelView, x, y, z);
        mat4::normalMatrix(own.modelView, false, &own.normalMatrix[0][0]);
        own.color[0] = share;
        own.ids[0] = static_cast<i32>(base);
        i32 places[Poses::MAX_ENVIRONMENTS]{};
        for (size_t i = 0; i < body.environmentKeys.size(); i++) {
            u64 key = body.environmentKeys[i];
            size_t at = 0;
            if (key) while (at < poses.written.size() && poses.written[at].key != key) at++;
            if (key && at < poses.written.size()) {
                places[i] = poses.written[at].index;
                continue;
            }
            EnvironmentBlock local = body.end.environments[i];
            std::memcpy(local.projection, now.projection, 64);
            std::memcpy(local.lightPosition, now.lightPosition, 32);
            std::memcpy(local.fogColor, now.fogColor, 16);
            std::memcpy(local.fogParams, now.fogParams, 16);
            local.flags[2] = now.flags[2];
            if (!key) {
                const float *from = body.startEnvironments[i].textureMatrix0;
                for (int k = 0; k < 16; k++) local.textureMatrix0[k] = from[k] + (local.textureMatrix0[k] - from[k]) * share;
            }
            EnvironmentBlock *block;
            places[i] = allocateEnvironment(block, 0);
            std::memcpy(block, &local, sizeof(local));
            if (key) poses.written.push_back({key, places[i]});
        }
        std::memcpy(own.textures, places, 16);
        std::memcpy(own.pbr, places + 4, 16);
        u64 offset = records->allocate(sizeof(DrawRecord), sizeof(DrawRecord));
        std::memcpy(records->address(offset), &own, sizeof(own));

        u32 slot = static_cast<u32>(offset / sizeof(DrawRecord)) | Poses::BIT;
        for (u32 i = 0; i < count; i++) {
            const Poses::Draw &draw = body.end.draws[i];
            const Poses::State &wanted = poses.states[draw.state];
            u32 packetState = posePacketState(draw.state), instance = slot | i << Poses::ORDINAL_SHIFT;
            for (u32 quad = 0, quads = draw.vertices / 4; quad < quads;) {
                u32 run = std::min(MAX_QUADS, quads - quad);
                packets.push_back({packetState, run * 6, draw.mesh->firstVertex + quad * 4, instance, wanted.ordered, wanted.addsLight});
                quad += run;
            }
        }
        // the look-back of plain draws starts at the newest state
        lastCapture.valid = false;
    }
} // namespace at
