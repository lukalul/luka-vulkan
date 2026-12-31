#version 450
#extension GL_GOOGLE_include_directive : require

invariant gl_Position;

#include "fixed_function.glsl"

layout(location = 0) in vec3 inPosition;
#ifdef HAS_COLOR
layout(location = 1) in vec4 inColor;
#endif
#ifdef HAS_UV0
layout(location = 2) in vec2 inTexCoord0;
#endif
#ifdef HAS_UV1
layout(location = 3) in ivec2 inTexCoord1;
#endif
#ifdef HAS_NORMAL
layout(location = 4) in vec3 inNormal;
#endif

#ifdef FLAT
layout(location = 0) flat out vec4 vColor;
#else
layout(location = 0) out vec4 vColor;
#endif
layout(location = 1) out vec4 vTexCoord0;
layout(location = 2) out vec4 vTexCoord1;
layout(location = 3) out vec3 vEye;
layout(location = 4) flat out ivec4 vTextures;

vec4 lit(vec3 normal, vec3 eye, vec4 color, int flags) {
    int mode = (flags >> COLOR_MATERIAL_SHIFT) & 7;
    bool tracks = (flags & COLOR_MATERIAL) != 0;
    vec4 ambient = tracks && (mode == MATERIAL_AMBIENT_AND_DIFFUSE || mode == MATERIAL_AMBIENT) ? color : environment.materialAmbient;
    vec4 diffuse = tracks && (mode == MATERIAL_AMBIENT_AND_DIFFUSE || mode == MATERIAL_DIFFUSE) ? color : environment.materialDiffuse;
    vec4 emission = tracks && mode == MATERIAL_EMISSION ? color : environment.materialEmission;
    vec3 result = emission.rgb + ambient.rgb * environment.sceneAmbient.rgb;
    for (int i = 0; i < 2; i++) {
        if ((flags & (LIGHT0 << i)) == 0) {
            continue;
        }
        vec4 position = environment.lightPosition[i];
        vec3 direction = position.w == 0.0 ? normalize(position.xyz) : normalize(position.xyz / position.w - eye);
        result += max(dot(normal, direction), 0.0) * diffuse.rgb * environment.lightDiffuse[i].rgb;
    }
    return vec4(result, diffuse.a);
}

float generate(int coordinate, vec4 object, vec4 eye, float current, int flags, int modes) {
    if ((flags & (TEXGEN_S << coordinate)) == 0) {
        return current;
    }
    vec4 plane = environment.texGenPlanes[coordinate];
    return ((modes >> (coordinate * 2)) & 3) == TEXGEN_EYE_LINEAR ? dot(plane, eye) : dot(plane, object);
}

// luka: a part of a body recorded once per tick (render/poses.h): moved from where it was at the tick's start to where it is
// at its end. turn = quaternion, both ends on the same side.
vec3 turned(vec4 turn, vec3 v) {
    return v + 2.0 * cross(turn.xyz, cross(turn.xyz, v) + turn.w * v);
}

void main() {
    vec4 object = vec4(inPosition, 1.0);
#ifdef HAS_NORMAL
    vec3 normal = inNormal;
#endif
    int number = gl_InstanceIndex;
    bool body = (number & (1 << 30)) != 0;
    int at = number, frame = 0;
    if (body) {
        frame = number & 0x7FFFFF;
        at = draws[frame].ids.x + ((number >> 23) & 127);
    }
    Draw draw = draws[at];
    vec4 eye;
#ifndef HAS_NORMAL
    vec3 normal = draw.normal.xyz;
#endif
    mat3 normalMatrix = mat3(draw.normalMatrix[0].xyz, draw.normalMatrix[1].xyz, draw.normalMatrix[2].xyz);
    float normalFactor = draw.normalMatrix[0].w;
    if (body) {
        float share = draws[frame].color.x;
        vec3 place;
        normalFactor = mix(draw.normalMatrix[2].x, draw.normalMatrix[2].y, share);
        if (draw.normalMatrix[2].w == 0.0) {
            vec4 turn = normalize(mix(draw.modelView[0], draw.modelView[1], share));
            vec3 size = mix(draw.normalMatrix[0].xyz, draw.normalMatrix[1].xyz, share);
            place = turned(turn, inPosition * size) + mix(draw.modelView[2].xyz, draw.modelView[3].xyz, share);
            normal = turned(turn, normal / size);
        } else {
            vec4 x = mix(draw.modelView[0], draw.modelView[3], share);
            vec4 y = mix(draw.modelView[1], draw.normalMatrix[0], share);
            vec4 z = mix(draw.modelView[2], draw.normalMatrix[1], share);
            place = vec3(dot(x, object), dot(y, object), dot(z, object));
            vec3 a = cross(y.xyz, z.xyz), b = cross(z.xyz, x.xyz), c = cross(x.xyz, y.xyz);
            normal = vec3(dot(a, normal), dot(b, normal), dot(c, normal)) / dot(x.xyz, a);
        }
        normalMatrix = mat3(draws[frame].normalMatrix[0].xyz, draws[frame].normalMatrix[1].xyz, draws[frame].normalMatrix[2].xyz);
        eye = draws[frame].modelView * vec4(place, 1.0);
        int which = draw.textures.w;
        draw.textures.w = which < 4 ? draws[frame].textures[which] : draws[frame].pbr[which - 4];
    } else {
        eye = draw.modelView * object;
    }
    environmentIndex = draw.textures.w;
    gl_Position = environment.projection * eye;
    gl_PointSize = 1.0;
    vEye = eye.xyz;
    vTextures = draw.textures;

    int flags = environment.flags.x;
#ifdef HAS_COLOR
    vec4 color = inColor;
#else
    vec4 color = draw.color;
#endif
    if ((flags & LIGHTING) != 0) {
        normal = normalMatrix * normal * normalFactor;
        if ((flags & NORMALIZE) != 0) {
            normal = normalize(normal);
        }
        color = lit(normal, eye.xyz, color, flags);
    }
    vColor = clamp(color, 0.0, 1.0);

#ifdef HAS_UV0
    vec4 texCoord0 = vec4(inTexCoord0, 0.0, 1.0);
#else
    vec4 texCoord0 = draw.texCoord0;
#endif
    int modes = environment.flags.w;
    texCoord0 = vec4(
        generate(0, object, eye, texCoord0.s, flags, modes),
        generate(1, object, eye, texCoord0.t, flags, modes),
        generate(2, object, eye, texCoord0.p, flags, modes),
        generate(3, object, eye, texCoord0.q, flags, modes)
    );
    vTexCoord0 = environment.textureMatrix0 * texCoord0;

#ifdef HAS_UV1
    vec4 texCoord1 = vec4(vec2(inTexCoord1), 0.0, 1.0);
#else
    vec4 texCoord1 = draw.texCoord1;
#endif
    vTexCoord1 = environment.textureMatrix1 * texCoord1;
}
