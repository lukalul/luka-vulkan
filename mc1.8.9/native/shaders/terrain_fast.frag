#version 450
#extension GL_EXT_nonuniform_qualifier : require
#extension GL_GOOGLE_include_directive : require

// luka: see terrain_fast.vert.

layout(constant_id = 0) const int TEXTURE_CAPACITY = 1024;
layout(set = 1, binding = 0) uniform sampler2D textures[TEXTURE_CAPACITY];

layout(location = 0) in vec4 vColor;
layout(location = 1) in vec2 vTexCoord;
#include "blocks.glsl"
layout(location = 2) flat in uvec2 vPass;
#ifdef GREEDY
layout(location = 3) flat in uint vTile; // see terrain_fast.vert

const float UV_SCALE = 1.0 / 16384.0;
#endif

layout(location = 0) out vec4 outColor;

#ifdef NO_DISCARD
layout(early_fragment_tests) in;
#endif

void main() {
    environmentIndex = int(vPass.x);
    vec3 vFogColor = environment.fogColor.rgb;
#ifdef GREEDY
    // the sprite repeats over the joined face: the coordinate wraps inside the sprite, the gradients come from the
    // unwrapped position, so mipmaps do not jump at the seams
    vec2 corner = vec2(uvec2(vTile, vTile >> 14) & 0x3FFFu);
    float size = float(1u << (vTile >> 28));
    vec2 inside = clamp(fract(vTexCoord) * size, vec2(0.25), vec2(size - 0.25));
    vec2 scaled = vTexCoord * (size * UV_SCALE);
    vec4 texel = textureGrad(textures[vPass.y & 0xFFFFFFu], (corner + inside) * UV_SCALE, dFdx(scaled), dFdy(scaled));
#else
    vec4 texel = texture(textures[vPass.y & 0xFFFFFFu], vTexCoord); // one atlas for the whole pass
#endif
#ifndef NO_DISCARD
    int alphaFunction = int(vPass.y >> 24);
    float vAlphaReference = environment.alphaReference.x;
    if (alphaFunction == 4) {
        if (texel.a <= vAlphaReference) discard;
    } else if (alphaFunction != 7) {
        bool pass;
        switch (alphaFunction) {
            case 0: pass = false; break;
            case 1: pass = texel.a < vAlphaReference; break;
            case 2: pass = texel.a == vAlphaReference; break;
            case 3: pass = texel.a <= vAlphaReference; break;
            case 5: pass = texel.a != vAlphaReference; break;
            case 6: pass = texel.a >= vAlphaReference; break;
            default: pass = true; break;
        }
        if (!pass) discard;
    }
#endif
    outColor = vec4(mix(vFogColor, texel.rgb * vColor.rgb, vColor.a), texel.a);
}
