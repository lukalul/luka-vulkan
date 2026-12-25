#version 450
#extension GL_GOOGLE_include_directive : require
#extension GL_EXT_nonuniform_qualifier : require

// luka: the terrain path without the general fixed-function fragment shader. Light and fog are resolved per vertex, the
// way OpenGL's own fixed-function fog always worked, so the fragment shader only samples the atlas.

invariant gl_Position;

#include "fixed_function.glsl"

layout(constant_id = 0) const int TEXTURE_CAPACITY = 1024;
layout(set = 1, binding = 0) uniform sampler2D textures[TEXTURE_CAPACITY];

layout(location = 0) in uvec4 inVertex;

layout(location = 0) out vec4 vColor; // rgb is vertex colour times light, a is the fog factor
layout(location = 1) out vec2 vTexCoord;
// what is the same for the whole pass is read in the fragment shader: every value here costs each triangle
layout(location = 2) flat out uvec2 vPass; // environment, atlas index with the alpha function above bit 24
// luka: the GREEDY build draws only faces that were joined with their neighbours (layer MERGED, mesher.cpp emitMerged). Their
// corners sit on whole blocks, so the fraction bits of the position hold how often the sprite repeats and how big it is.
// vTexCoord is the position in repeats, vTile the sprite: its low corner in 1/16384 atlas units (14 bits each) and the
// size exponent in the top 4 bits.
#ifdef GREEDY
layout(location = 3) flat out uint vTile;
#endif

const float POSITION_SCALE = 1.0 / 1024.0;
const float POSITION_OFFSET = 8.0;
const float UV_SCALE = 1.0 / 16384.0;
const float UV_INSET = 0.75;

void main() {
    uvec3 position = uvec3(inVertex.x, inVertex.x >> 15, inVertex.y) & 0x7FFFu;
    uvec2 uv = uvec2(inVertex.y >> 15, inVertex.z) & 0x7FFFu;
    vec2 bias = mix(vec2(-UV_INSET), vec2(UV_INSET), equal(uv >> 14u, uvec2(1u)));
    vec2 texCoord = (vec2(uv & 0x3FFFu) + bias) * UV_SCALE;
    vec2 light = vec2(uvec2(inVertex.z >> 15, inVertex.z >> 21) & 63u) * 4.0;
    uint slot = (inVertex.x >> 30) | ((inVertex.y >> 30) << 2) | (((inVertex.z >> 27) & 31u) << 4) | ((inVertex.w >> 24) << 9);
    uvec4 section = sections[uint(gl_InstanceIndex) + slot];
    Draw draw = draws[section.w];
    environmentIndex = draw.textures.w;
#ifdef GREEDY
    vec3 local = vec3(position >> 10u) - POSITION_OFFSET;
#else
    vec3 local = vec3(position) * POSITION_SCALE - POSITION_OFFSET;
#endif
    vec4 eye = draw.modelView * vec4(local + uintBitsToFloat(section.xyz), 1.0);
#ifdef GREEDY
    // a hair (about 1/64 pixel) past the edge, else the background shows through where other faces end along it
    uvec3 way = uvec3(position.z, position.z >> 2u, position.z >> 4u) & 3u;
    eye.xyz += mat3(draw.modelView) * ((vec3(way & 1u) - vec3(way >> 1u)) * (abs(eye.z) * 2.0e-5));
#endif
    gl_Position = environment.projection * eye;

    int flags = environment.flags.x;
    int textureFlags = draw.textures.z;
    vec3 color = unpackUnorm4x8(inVertex.w).rgb;
    if ((textureFlags & TEXTURE1) != 0) {
        vec4 lightCoord = environment.textureMatrix1 * vec4(light, 0.0, 1.0);
        vec2 lightUv = lightCoord.xy / lightCoord.w;
        if ((textureFlags & TEXTURE1_CLAMP_S) != 0) lightUv.x = clamp(lightUv.x, 0.0, 1.0);
        if ((textureFlags & TEXTURE1_CLAMP_T) != 0) lightUv.y = clamp(lightUv.y, 0.0, 1.0);
        color *= textureLod(textures[draw.textures.y], lightUv, 0.0).rgb;
    }

    float fog = 1.0;
    if ((flags & FOG) != 0) {
        vec4 parameters = environment.fogParams;
        float distance = (flags & FOG_RADIAL) != 0 ? length(eye.xyz) : abs(eye.z);
        switch (environment.flags.z) {
            case FOG_LINEAR: fog = (parameters.y - distance) * parameters.w; break;
            case FOG_EXP: fog = exp(-parameters.z * distance); break;
            default: fog = exp(-(parameters.z * distance) * (parameters.z * distance)); break;
        }
        fog = clamp(fog, 0.0, 1.0);
    }

    vColor = vec4(color, fog);
#ifdef GREEDY
    uint exponent = (position.x >> 5u) & 15u;
    float size = float(1u << exponent);
    bvec2 high = equal(uv >> 14u, uvec2(1u));
    vec2 corner = vec2(uv & 0x3FFFu) + mix(vec2(-1.0), vec2(1.0), high);
    uvec2 low = uvec2(max(corner - mix(vec2(0.0), vec2(size), high), vec2(0.0)));
    vTile = low.x | (low.y << 14) | (exponent << 28);
    vTexCoord = mix(vec2(0.0), vec2(position.xy & 31u), high);
#else
    vec4 atlasCoord = environment.textureMatrix0 * vec4(texCoord, 0.0, 1.0);
    vTexCoord = atlasCoord.xy / atlasCoord.w;
#endif
    vPass = uvec2(uint(draw.textures.w), uint(draw.textures.x) | uint((flags & ALPHA_TEST) != 0 ? environment.flags.y : 7) << 24);
}
