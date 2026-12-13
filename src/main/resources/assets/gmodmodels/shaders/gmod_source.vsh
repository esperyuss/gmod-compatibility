#version 330 core

layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aTangent;
layout(location = 3) in vec2 aUV;
layout(location = 4) in ivec4 aBoneIds;
layout(location = 5) in vec4 aBoneWeights;

uniform mat4 uModelView;
uniform mat4 uProjection;
uniform mat3 uNormalMatrix;
uniform sampler2D uBoneTex;
uniform int uBoneCount;
uniform int uUseIrisProj;
uniform vec4 uIrisProjU;
uniform vec4 uIrisProjV;
uniform vec4 uIrisProjFwd;

out vec3 vViewPos;
out vec3 vNormal;
out vec3 vTangent;
out vec3 vBitangent;
out vec2 vUV;
out vec2 vIrisUV;
out float vIrisFront;
out float vFogDist;

mat4 fetchBoneMatrix(int boneId) {
    int id = clamp(boneId, 0, 511);
    return mat4(
        texelFetch(uBoneTex, ivec2(id, 0), 0),
        texelFetch(uBoneTex, ivec2(id, 1), 0),
        texelFetch(uBoneTex, ivec2(id, 2), 0),
        texelFetch(uBoneTex, ivec2(id, 3), 0)
    );
}

mat4 computeSkinMatrix() {
    if (uBoneCount <= 0) {
        return mat4(1.0);
    }

    float w0 = max(aBoneWeights.x, 0.0);
    float w1 = max(aBoneWeights.y, 0.0);
    float w2 = max(aBoneWeights.z, 0.0);
    float w3 = max(aBoneWeights.w, 0.0);
    float totalWeight = w0 + w1 + w2 + w3;

    if (totalWeight <= 1e-5) {
        return mat4(1.0);
    }

    float invWeight = 1.0 / totalWeight;
    mat4 skin = mat4(0.0);
    if (w0 > 0.0 && aBoneIds.x >= 0 && aBoneIds.x < uBoneCount) {
        skin += fetchBoneMatrix(aBoneIds.x) * (w0 * invWeight);
    }
    if (w1 > 0.0 && aBoneIds.y >= 0 && aBoneIds.y < uBoneCount) {
        skin += fetchBoneMatrix(aBoneIds.y) * (w1 * invWeight);
    }
    if (w2 > 0.0 && aBoneIds.z >= 0 && aBoneIds.z < uBoneCount) {
        skin += fetchBoneMatrix(aBoneIds.z) * (w2 * invWeight);
    }
    if (w3 > 0.0 && aBoneIds.w >= 0 && aBoneIds.w < uBoneCount) {
        skin += fetchBoneMatrix(aBoneIds.w) * (w3 * invWeight);
    }
    return skin;
}

void main() {
    mat4 skinMat = computeSkinMatrix();

    vec4 skinnedPos = skinMat * vec4(aPos, 1.0);
    mat3 skinRot = mat3(skinMat);

    vec3 skinnedNormal = skinRot * aNormal;
    if (dot(skinnedNormal, skinnedNormal) > 1e-8) {
        skinnedNormal = normalize(skinnedNormal);
    } else {
        skinnedNormal = vec3(0.0, 1.0, 0.0);
    }

    vec3 skinnedTangent = skinRot * aTangent.xyz;
    if (dot(skinnedTangent, skinnedTangent) > 1e-8) {
        skinnedTangent = normalize(skinnedTangent);
    } else {
        skinnedTangent = vec3(1.0, 0.0, 0.0);
    }

    vec4 viewPos4 = uModelView * skinnedPos;
    vViewPos = viewPos4.xyz;
    vFogDist = length(vViewPos);

    vec3 viewN = uNormalMatrix * skinnedNormal;
    vNormal = dot(viewN, viewN) > 1e-8 ? normalize(viewN) : vec3(0.0, 1.0, 0.0);

    vec3 viewT = uNormalMatrix * skinnedTangent;
    // Gram-Schmidt orthogonalize tangent against view-space normal
    viewT = viewT - vNormal * dot(vNormal, viewT);
    vTangent = dot(viewT, viewT) > 1e-8 ? normalize(viewT) : vec3(1.0, 0.0, 0.0);

    float handedness = aTangent.w < 0.0 ? -1.0 : 1.0;
    vBitangent = normalize(cross(vNormal, vTangent)) * handedness;

    vUV = aUV;
    if (uUseIrisProj != 0) {
        vec4 bindPos = vec4(aPos, 1.0);
        vIrisUV = vec2(dot(bindPos, uIrisProjU), dot(bindPos, uIrisProjV));
        vIrisFront = dot(bindPos, uIrisProjFwd);
    } else {
        vIrisUV = aUV;
        vIrisFront = 1.0;
    }
    gl_Position = uProjection * viewPos4;
}
