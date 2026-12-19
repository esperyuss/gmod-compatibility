package com.gmodmodels.source.mdl;

import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.source.model.CanonicalValveBipedBind;
import com.gmodmodels.source.model.JiggleBoneParams;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vtf.VtfParser;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Little-endian binary parser for Source Engine StudioMDL ({@code .mdl}) v44 through v49.
 *
 * <p>All positions, orientations, inverse-bind matrices ({@code poseToBone}), attachment transforms,
 * flex deltas, and animation keyframes are returned in Source-space (Z-up) so bind-pose skinning
 * obeys {@code worldBone * poseToBone == I}.
 */
public final class MdlParser {
    public static final int MDL_MAGIC = 0x54534449; // "IDST"
    public static final int ANI_MAGIC = 0x47414449; // "IDAG"
    private static final int STUDIOHDR_FLAGS_VERT_ANIM_FIXED_POINT_SCALE = 0x00400000;

    private static final int BONE_STRIDE = 216;
    private static final int PROC_JIGGLE = 5;
    private static final int ATTACHMENT_STRIDE = 92;
    private static final int TEXTURE_STRIDE = 64;
    private static final int BODYPART_STRIDE = 16;
    private static final int MODEL_STRIDE = 148;
    private static final int MESH_STRIDE = 116;
    private static final int EYEBALL_STRIDE = 172;
    public static final int STUDIO_MESH_MATERIALTYPE_EYEBALL = 1;
    private static final int FLEX_STRIDE = 60;
    private static final int MODELGROUP_STRIDE = 8;
    private static final int ANIMBLOCK_STRIDE = 8;
    private static final int ANIMDESC_STRIDE = 100;
    private static final int SEQDESC_STRIDE = 212;
    private static final int EVENT_STRIDE = 84;
    private static final int MAX_SINGLE_SECTION_FRAMES = 16384;

    private static final int STUDIO_SNAP = 0x0002;
    private static final int STUDIO_DELTA = 0x0004;
    private static final int STUDIO_ALLZEROS = 0x0020;
    private static final int STUDIO_FRAMEANIM = 0x0040;

    private static final int STUDIO_ANIM_RAWPOS = 0x01;
    private static final int STUDIO_ANIM_RAWROT = 0x02;
    private static final int STUDIO_ANIM_ANIMPOS = 0x04;
    private static final int STUDIO_ANIM_ANIMROT = 0x08;
    private static final int STUDIO_ANIM_DELTA = 0x10;
    private static final int STUDIO_ANIM_RAWROT2 = 0x20;

    // Valve studio.h mstudio_frame_anim_t bone flags
    private static final int STUDIO_FRAME_RAWPOS = 0x01;
    private static final int STUDIO_FRAME_RAWROT = 0x02;
    private static final int STUDIO_FRAME_ANIMPOS = 0x04;
    private static final int STUDIO_FRAME_ANIMROT = 0x08;
    private static final int STUDIO_FRAME_FULLANIMPOS = 0x10;
    private static final int STUDIO_FRAME_CONST_POS2 = 0x20;
    private static final int STUDIO_FRAME_CONST_ROT2 = 0x40;
    private static final int STUDIO_FRAME_ANIM_ROT2 = 0x80;
    private static final float QUAT48S_SCALE = (float) (Math.sqrt(0.5) / 16384.0);

    public record MdlVertAnim(
            int origMeshVertId,
            float dx,
            float dy,
            float dz,
            float ndx,
            float ndy,
            float ndz,
            float wrinkleDelta
    ) {
    }

    public record MdlFlex(
            String name,
            List<MdlVertAnim> vertAnims
    ) {
    }

    public record MdlEyeball(
            String name,
            int bone,
            Vector3f origin,
            float zOffset,
            float radius,
            Vector3f up,
            Vector3f forward,
            int texture,
            float irisScale
    ) {
    }

    public record MdlMesh(
            int materialIndex,
            int numVertices,
            int vertexOffset,
            int materialType,
            int materialParam,
            List<MdlFlex> flexes
    ) {
    }

    public record MdlModel(
            String name,
            int numVertices,
            int vertexBaseIndex,
            int tangentBaseIndex,
            List<MdlMesh> meshes,
            List<MdlEyeball> eyeballs
    ) {
    }

    public record MdlBodyPart(
            String name,
            int base,
            List<MdlModel> models
    ) {
    }

    public record BoneScaleInfo(
            Vector3f basePos,
            Vector3f baseRot,
            Vector3f posScale,
            Vector3f rotScale
    ) {
    }

    /**
     * External {@code .ani} ({@code IDAG}) animation block byte range ({@code mstudioanimblock_t}).
     */
    public record AnimBlockRange(
            int dataStart,
            int dataEnd
    ) {
    }

    /**
     * Lightweight animation descriptor metadata parsed from {@code mstudioanimdesc_t} without decoding frames.
     */
    public record AnimDescIndex(
            int index,
            int offset,
            String name,
            float fps,
            int flags,
            int numFrames,
            int animBlock,
            int animIndex,
            int sectionIndex,
            int sectionFrames
    ) {
    }

    /**
     * Lightweight sequence entry parsed from {@code mstudioseqdesc_t} without decoding frames.
     */
    public record SequenceIndexEntry(
            String name,
            String activityName,
            int flags,
            int animDescIndex,
            float fps,
            int numFrames
    ) {
    }

    /**
     * Lightweight skeleton + external {@code .ani} block table + sequence index parsed from an MDL header
     * without decoding any keyframe data.
     */
    public record AnimationMdlIndex(
            int version,
            int checksum,
            String name,
            int flags,
            Vector3f eyePosition,
            Vector3f hullMin,
            Vector3f hullMax,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales,
            String animBlockPath,
            List<AnimBlockRange> animBlocks,
            List<AnimDescIndex> animDescs,
            List<SequenceIndexEntry> sequences,
            Map<String, SequenceIndexEntry> sequencesByLower,
            List<String> includeModels
    ) {
        public AnimationMdlIndex {
            name = name != null ? name : "";
            eyePosition = eyePosition != null ? new Vector3f(eyePosition) : new Vector3f();
            hullMin = hullMin != null ? new Vector3f(hullMin) : new Vector3f();
            hullMax = hullMax != null ? new Vector3f(hullMax) : new Vector3f();
            bones = bones != null ? List.copyOf(bones) : List.of();
            boneScales = boneScales != null ? List.copyOf(boneScales) : List.of();
            animBlockPath = animBlockPath != null ? animBlockPath : "";
            animBlocks = animBlocks != null ? List.copyOf(animBlocks) : List.of();
            animDescs = animDescs != null ? List.copyOf(animDescs) : List.of();
            sequences = sequences != null ? List.copyOf(sequences) : List.of();
            sequencesByLower = sequencesByLower != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(sequencesByLower))
                    : Map.of();
            includeModels = includeModels != null ? List.copyOf(includeModels) : List.of();
        }

        public AnimationMdlIndex(
                int version,
                int checksum,
                String name,
                int flags,
                Vector3f eyePosition,
                Vector3f hullMin,
                Vector3f hullMax,
                List<SourceBone> bones,
                List<BoneScaleInfo> boneScales,
                String animBlockPath,
                List<AnimBlockRange> animBlocks,
                List<AnimDescIndex> animDescs,
                List<SequenceIndexEntry> sequences,
                Map<String, SequenceIndexEntry> sequencesByLower
        ) {
            this(version, checksum, name, flags, eyePosition, hullMin, hullMax, bones, boneScales,
                    animBlockPath, animBlocks, animDescs, sequences, sequencesByLower, List.of());
        }

        public boolean hasExternalAnimBlocks() {
            return !animBlockPath.isEmpty() && animBlocks.size() > 1;
        }

        public @Nullable SequenceIndexEntry findSequence(@Nullable String sequenceName) {
            if (sequenceName == null || sequenceName.isBlank()) {
                return null;
            }
            for (SequenceIndexEntry entry : sequences) {
                if (entry.name().equals(sequenceName)) {
                    return entry;
                }
            }
            return sequencesByLower.get(sequenceName.trim().toLowerCase(Locale.ROOT));
        }
    }

    private record ParsedAnimDesc(
            String name,
            float fps,
            int flags,
            List<SourceBoneKeyframe> frames
    ) {
    }

    public record ParsedMdl(
            int version,
            int checksum,
            String name,
            int flags,
            Vector3f eyePosition,
            Vector3f hullMin,
            Vector3f hullMax,
            List<SourceBone> bones,
            List<MdlBodyPart> bodyParts,
            List<String> flexDescNames,
            List<String> textureNames,
            List<String> textureDirs,
            int[][] skinFamilies,
            List<SourceAttachment> attachments,
            List<String> includeModels,
            List<SourceSequence> sequences,
            SourceModelMetadata metadata
    ) {
        public ParsedMdl {
            metadata = metadata != null ? metadata : SourceModelMetadata.EMPTY;
        }

        public ParsedMdl(
                int version,
                int checksum,
                String name,
                int flags,
                Vector3f eyePosition,
                Vector3f hullMin,
                Vector3f hullMax,
                List<SourceBone> bones,
                List<MdlBodyPart> bodyParts,
                List<String> flexDescNames,
                List<String> textureNames,
                List<String> textureDirs,
                int[][] skinFamilies,
                List<SourceAttachment> attachments,
                List<String> includeModels,
                List<SourceSequence> sequences
        ) {
            this(version, checksum, name, flags, eyePosition, hullMin, hullMax, bones, bodyParts,
                    flexDescNames, textureNames, textureDirs, skinFamilies, attachments, includeModels,
                    sequences, SourceModelMetadata.EMPTY);
        }
    }

    private record ParsedSequencesResult(
            List<SourceSequence> sequences,
            List<SourceSequenceMeta> sequenceMetas
    ) {
    }

    private MdlParser() {
    }

    public static ParsedMdl parse(byte[] bytes) throws IOException {
        return parse(bytes, false);
    }

    /** Reads the visual layout without decoding animation clips or resolving includes. */
    public static ParsedMdl parseAppearance(byte[] bytes) throws IOException {
        return parse(bytes, true);
    }

    private static ParsedMdl parse(byte[] bytes, boolean appearanceOnly) throws IOException {
        if (bytes == null || bytes.length < 408) {
            throw new IOException("MDL file too small");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt(0);
        if (id != MDL_MAGIC) {
            throw new IOException("Invalid MDL magic: 0x" + Integer.toHexString(id));
        }
        int version = buf.getInt(4);
        if (version < 44 || version > 49) {
            throw new IOException("Unsupported MDL version: " + version);
        }
        int checksum = buf.getInt(8);
        String modelName = readFixedString(bytes, 12, 64);

        Vector3f eyePosition = readVec3(buf, 80);
        Vector3f hullMin = readVec3(buf, 104);
        Vector3f hullMax = readVec3(buf, 116);
        int flags = buf.getInt(152);

        int numBones = buf.getInt(156);
        int boneIndex = buf.getInt(160);
        int numLocalAnim = buf.getInt(180);
        int localAnimIndex = buf.getInt(184);
        int numLocalSeq = buf.getInt(188);
        int localSeqIndex = buf.getInt(192);
        int numTextures = buf.getInt(204);
        int textureIndex = buf.getInt(208);
        int numCdTextures = buf.getInt(212);
        int cdTextureIndex = buf.getInt(216);
        int numSkinRef = buf.getInt(220);
        int numSkinFamilies = buf.getInt(224);
        int skinIndex = buf.getInt(228);
        int numBodyParts = buf.getInt(232);
        int bodyPartIndex = buf.getInt(236);
        int numLocalAttachments = buf.getInt(240);
        int localAttachmentIndex = buf.getInt(244);
        int numFlexDesc = buf.getInt(260);
        int flexDescIndex = buf.getInt(264);
        if (appearanceOnly && (numBones < 0 || numBones > bytes.length / BONE_STRIDE
                || numTextures <= 0 || numTextures > bytes.length / TEXTURE_STRIDE
                || numCdTextures < 0 || numCdTextures > bytes.length / 4
                || numSkinRef <= 0 || numSkinFamilies <= 0 || (long) numSkinRef * numSkinFamilies > bytes.length / 2
                || numBodyParts <= 0 || numBodyParts > bytes.length / BODYPART_STRIDE
                || numFlexDesc < 0 || numFlexDesc > bytes.length / 4)) {
            throw new IOException("Invalid MDL appearance table sizes");
        }
        String surfaceProp = readRelativeCString(bytes, buf, 0, 308);
        int keyValueIndex = buf.getInt(312);
        int keyValueSize = buf.getInt(316);
        String keyValues = "";
        if (keyValueSize > 0 && keyValueIndex > 0 && keyValueIndex + keyValueSize <= bytes.length) {
            keyValues = readFixedString(bytes, keyValueIndex, keyValueSize);
        }
        int numIncludeModels = buf.getInt(336);
        int includeModelIndex = buf.getInt(340);

        float fixedPointScale = 0.0f;
        if (version >= 49 && (flags & STUDIOHDR_FLAGS_VERT_ANIM_FIXED_POINT_SCALE) != 0) {
            fixedPointScale = buf.getFloat(392);
        }

        // Bones
        List<SourceBone> bones = new ArrayList<>(Math.max(0, numBones));
        List<BoneScaleInfo> boneScales = new ArrayList<>(Math.max(0, numBones));
        for (int i = 0; i < numBones; i++) {
            int off = boneIndex + i * BONE_STRIDE;
            if (off < 0 || off + BONE_STRIDE > bytes.length) {
                break;
            }
            String boneName = readRelativeCString(bytes, buf, off, off);
            int parent = buf.getInt(off + 4);
            Vector3f pos = readVec3(buf, off + 32);
            Quaternionf quat = readQuat(buf, off + 44);
            Vector3f rot = readVec3(buf, off + 60);
            Vector3f posScale = readVec3(buf, off + 72);
            Vector3f rotScale = readVec3(buf, off + 84);
            Matrix4f poseToBone = readMatrix3x4(buf, off + 96);
            int boneFlags = buf.getInt(off + 160);
            int procType = buf.getInt(off + 164);
            int procIndex = buf.getInt(off + 168);

            JiggleBoneParams jiggle = null;
            if (procType == PROC_JIGGLE && procIndex != 0) {
                int jOff = off + procIndex;
                if (jOff >= 0 && jOff + 120 <= bytes.length) {
                    jiggle = readJiggleBone(buf, jOff);
                }
            }

            bones.add(new SourceBone(i, boneName, parent, pos, quat, poseToBone, boneFlags, jiggle));
            boneScales.add(new BoneScaleInfo(pos, rot, posScale, rotScale));
        }

        // Flex descriptors
        List<String> flexDescNames = new ArrayList<>(Math.max(0, numFlexDesc));
        for (int i = 0; i < numFlexDesc; i++) {
            int off = flexDescIndex + i * 4;
            if (off < 0 || off + 4 > bytes.length) {
                flexDescNames.add("flex_" + i);
            } else {
                flexDescNames.add(readRelativeCString(bytes, buf, off, off));
            }
        }

        // Bodyparts -> Models -> Meshes -> Flexes
        List<MdlBodyPart> bodyParts = new ArrayList<>(Math.max(0, numBodyParts));
        for (int bp = 0; bp < numBodyParts; bp++) {
            int bpOff = bodyPartIndex + bp * BODYPART_STRIDE;
            if (bpOff < 0 || bpOff + BODYPART_STRIDE > bytes.length) {
                break;
            }
            String bpName = readRelativeCString(bytes, buf, bpOff, bpOff);
            int numModels = buf.getInt(bpOff + 4);
            int base = buf.getInt(bpOff + 8);
            int modelOffset = buf.getInt(bpOff + 12);
            if (appearanceOnly && (numModels < 0 || numModels > bytes.length / MODEL_STRIDE)) {
                throw new IOException("Invalid MDL model count");
            }

            List<MdlModel> models = new ArrayList<>(Math.max(0, numModels));
            for (int m = 0; m < numModels; m++) {
                int mOff = bpOff + modelOffset + m * MODEL_STRIDE;
                if (mOff < 0 || mOff + MODEL_STRIDE > bytes.length) {
                    break;
                }
                String mName = readFixedString(bytes, mOff, 64);
                int numMeshes = buf.getInt(mOff + 72);
                int meshIndex = buf.getInt(mOff + 76);
                int numVertices = buf.getInt(mOff + 80);
                int vertexByteOffset = buf.getInt(mOff + 84);
                int tangentByteOffset = buf.getInt(mOff + 88);
                int numEyeballs = buf.getInt(mOff + 100);
                int eyeballIndex = buf.getInt(mOff + 104);
                if (appearanceOnly && (numMeshes < 0 || numMeshes > bytes.length / MESH_STRIDE
                        || numEyeballs < 0 || numEyeballs > bytes.length / EYEBALL_STRIDE)) {
                    throw new IOException("Invalid MDL mesh or eye count");
                }

                int vertexBaseIndex = vertexByteOffset / 48;
                int tangentBaseIndex = tangentByteOffset / 16;

                List<MdlEyeball> eyeballs = new ArrayList<>(Math.max(0, numEyeballs));
                if (numEyeballs > 0 && eyeballIndex != 0) {
                    for (int ebIdx = 0; ebIdx < numEyeballs; ebIdx++) {
                        int ebOff = mOff + eyeballIndex + ebIdx * EYEBALL_STRIDE;
                        if (ebOff < 0 || ebOff + EYEBALL_STRIDE > bytes.length) {
                            break;
                        }
                        String ebName = readRelativeCString(bytes, buf, ebOff, ebOff);
                        int ebBone = buf.getInt(ebOff + 4);
                        Vector3f ebOrg = readVec3(buf, ebOff + 8);
                        float ebZOffset = buf.getFloat(ebOff + 20);
                        float ebRadius = buf.getFloat(ebOff + 24);
                        Vector3f ebUp = readVec3(buf, ebOff + 28);
                        Vector3f ebForward = readVec3(buf, ebOff + 40);
                        int ebTexture = buf.getInt(ebOff + 52);
                        float ebIrisScale = buf.getFloat(ebOff + 60);
                        eyeballs.add(new MdlEyeball(
                                ebName, ebBone, ebOrg, ebZOffset, ebRadius, ebUp, ebForward, ebTexture, ebIrisScale
                        ));
                    }
                }

                List<MdlMesh> meshes = new ArrayList<>(Math.max(0, numMeshes));
                for (int meshIdx = 0; meshIdx < numMeshes; meshIdx++) {
                    int meshOff = mOff + meshIndex + meshIdx * MESH_STRIDE;
                    if (meshOff < 0 || meshOff + MESH_STRIDE > bytes.length) {
                        break;
                    }
                    int material = buf.getInt(meshOff);
                    int meshNumVerts = buf.getInt(meshOff + 8);
                    int meshVertOffset = buf.getInt(meshOff + 12);
                    int numFlexes = buf.getInt(meshOff + 16);
                    int flexIndex = buf.getInt(meshOff + 20);
                    int materialType = buf.getInt(meshOff + 24);
                    int materialParam = buf.getInt(meshOff + 28);

                    List<MdlFlex> meshFlexes = parseMeshFlexes(
                            bytes, buf, meshOff + flexIndex, numFlexes, flexDescNames, fixedPointScale);
                    meshes.add(new MdlMesh(material, meshNumVerts, meshVertOffset, materialType, materialParam, meshFlexes));
                }
                models.add(new MdlModel(mName, numVertices, vertexBaseIndex, tangentBaseIndex, meshes, eyeballs));
            }
            bodyParts.add(new MdlBodyPart(bpName, base, models));
        }

        // Textures & TextureDirs
        List<String> textureNames = new ArrayList<>(Math.max(0, numTextures));
        for (int i = 0; i < numTextures; i++) {
            int off = textureIndex + i * TEXTURE_STRIDE;
            if (off < 0 || off + TEXTURE_STRIDE > bytes.length) {
                break;
            }
            textureNames.add(readRelativeCString(bytes, buf, off, off));
        }

        List<String> textureDirs = new ArrayList<>(Math.max(0, numCdTextures));
        for (int i = 0; i < numCdTextures; i++) {
            int off = cdTextureIndex + i * 4;
            if (off < 0 || off + 4 > bytes.length) {
                break;
            }
            int dirOffset = buf.getInt(off);
            textureDirs.add(readCStringAt(bytes, dirOffset));
        }

        // Skin table
        int[][] skinFamilies = new int[Math.max(0, numSkinFamilies)][Math.max(0, numSkinRef)];
        if (numSkinFamilies > 0 && numSkinRef > 0 && skinIndex > 0) {
            for (int f = 0; f < numSkinFamilies; f++) {
                for (int r = 0; r < numSkinRef; r++) {
                    int sOff = skinIndex + (f * numSkinRef + r) * 2;
                    if (sOff >= 0 && sOff + 2 <= bytes.length) {
                        skinFamilies[f][r] = buf.getShort(sOff) & 0xFFFF;
                    }
                }
            }
        }

        if (appearanceOnly) {
            if (bodyParts.size() != numBodyParts || textureNames.size() != numTextures
                    || textureDirs.size() != numCdTextures || skinIndex <= 0
                    || skinIndex + 2L * numSkinFamilies * numSkinRef > bytes.length) {
                throw new IOException("Incomplete MDL appearance tables");
            }
            return new ParsedMdl(version, checksum, modelName, flags, eyePosition, hullMin, hullMax,
                    bones, bodyParts, flexDescNames, textureNames, textureDirs, skinFamilies,
                    List.of(), List.of(), List.of());
        }

        // Attachments
        List<SourceAttachment> attachments = new ArrayList<>(Math.max(0, numLocalAttachments));
        for (int i = 0; i < numLocalAttachments; i++) {
            int off = localAttachmentIndex + i * ATTACHMENT_STRIDE;
            if (off < 0 || off + ATTACHMENT_STRIDE > bytes.length) {
                break;
            }
            String attName = readRelativeCString(bytes, buf, off, off);
            int localBone = buf.getInt(off + 8);
            Matrix4f localTransform = readMatrix3x4(buf, off + 12);
            attachments.add(new SourceAttachment(attName, localBone, localTransform));
        }

        // $includemodel
        List<String> includeModels = new ArrayList<>(Math.max(0, numIncludeModels));
        for (int i = 0; i < numIncludeModels; i++) {
            int off = includeModelIndex + i * MODELGROUP_STRIDE;
            if (off < 0 || off + MODELGROUP_STRIDE > bytes.length) {
                break;
            }
            String incName = readRelativeCString(bytes, buf, off, off + 4);
            if (!incName.isBlank()) {
                includeModels.add(incName);
            }
        }

        // Animations & Sequences
        List<ParsedAnimDesc> animDescs = parseAnimDescs(bytes, buf, localAnimIndex, numLocalAnim, bones, boneScales);
        ParsedSequencesResult seqResult = parseSequences(bytes, buf, localSeqIndex, numLocalSeq, animDescs);
        SourceModelMetadata metadata = SourceModelMetadata.create(
                surfaceProp,
                keyValues,
                modelName,
                hullMin,
                hullMax,
                seqResult.sequenceMetas()
        );

        return new ParsedMdl(
                version,
                checksum,
                modelName,
                flags,
                eyePosition,
                hullMin,
                hullMax,
                bones,
                bodyParts,
                flexDescNames,
                textureNames,
                textureDirs,
                skinFamilies,
                attachments,
                includeModels,
                seqResult.sequences(),
                metadata
        );
    }

    /**
     * Parses only the MDL header, skeleton, external {@code .ani} block table, and sequence descriptors
     * without decoding any animation keyframes.
     */
    public static AnimationMdlIndex parseAnimationIndex(byte[] mdlBytes) throws IOException {
        if (mdlBytes == null || mdlBytes.length < 408) {
            throw new IOException("MDL file too small");
        }
        ByteBuffer buf = ByteBuffer.wrap(mdlBytes).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt(0);
        if (id != MDL_MAGIC) {
            throw new IOException("Invalid MDL magic: 0x" + Integer.toHexString(id));
        }
        int version = buf.getInt(4);
        if (version < 44 || version > 49) {
            throw new IOException("Unsupported MDL version: " + version);
        }
        int checksum = buf.getInt(8);
        String modelName = readFixedString(mdlBytes, 12, 64);

        Vector3f eyePosition = readVec3(buf, 80);
        Vector3f hullMin = readVec3(buf, 104);
        Vector3f hullMax = readVec3(buf, 116);
        int flags = buf.getInt(152);

        int numBones = buf.getInt(156);
        int boneIndex = buf.getInt(160);
        int numLocalAnim = buf.getInt(180);
        int localAnimIndex = buf.getInt(184);
        int numLocalSeq = buf.getInt(188);
        int localSeqIndex = buf.getInt(192);

        int numIncludeModels = buf.getInt(336);
        int includeModelIndex = buf.getInt(340);

        String animBlockPath = readRelativeCString(mdlBytes, buf, 0, 348);
        int numAnimBlocks = buf.getInt(352);
        int animBlockIndex = buf.getInt(356);

        List<String> includeModels = new ArrayList<>(Math.max(0, numIncludeModels));
        if (numIncludeModels > 0 && includeModelIndex > 0) {
            for (int i = 0; i < numIncludeModels; i++) {
                int off = includeModelIndex + i * MODELGROUP_STRIDE;
                if (off < 0 || off + MODELGROUP_STRIDE > mdlBytes.length) {
                    break;
                }
                String incName = readRelativeCString(mdlBytes, buf, off, off + 4);
                String normalizedInc = normalizeIncludeModelPath(incName);
                if (!normalizedInc.isEmpty()) {
                    includeModels.add(normalizedInc);
                }
            }
        }

        List<SourceBone> bones = new ArrayList<>(Math.max(0, numBones));
        List<BoneScaleInfo> boneScales = new ArrayList<>(Math.max(0, numBones));
        for (int i = 0; i < numBones; i++) {
            int off = boneIndex + i * BONE_STRIDE;
            if (off < 0 || off + BONE_STRIDE > mdlBytes.length) {
                break;
            }
            String boneName = readRelativeCString(mdlBytes, buf, off, off);
            int parent = buf.getInt(off + 4);
            Vector3f pos = readVec3(buf, off + 32);
            Quaternionf quat = readQuat(buf, off + 44);
            Vector3f rot = readVec3(buf, off + 60);
            Vector3f posScale = readVec3(buf, off + 72);
            Vector3f rotScale = readVec3(buf, off + 84);
            Matrix4f poseToBone = readMatrix3x4(buf, off + 96);
            int boneFlags = buf.getInt(off + 160);
            int procType = buf.getInt(off + 164);
            int procIndex = buf.getInt(off + 168);

            JiggleBoneParams jiggle = null;
            if (procType == PROC_JIGGLE && procIndex != 0) {
                int jOff = off + procIndex;
                if (jOff >= 0 && jOff + 120 <= mdlBytes.length) {
                    jiggle = readJiggleBone(buf, jOff);
                }
            }

            bones.add(new SourceBone(i, boneName, parent, pos, quat, poseToBone, boneFlags, jiggle));
            boneScales.add(new BoneScaleInfo(pos, rot, posScale, rotScale));
        }

        List<AnimBlockRange> animBlocks = new ArrayList<>(Math.max(0, numAnimBlocks));
        if (numAnimBlocks > 0 && animBlockIndex > 0) {
            for (int i = 0; i < numAnimBlocks; i++) {
                int off = animBlockIndex + i * ANIMBLOCK_STRIDE;
                if (off < 0 || off + ANIMBLOCK_STRIDE > mdlBytes.length) {
                    break;
                }
                int dataStart = buf.getInt(off);
                int dataEnd = buf.getInt(off + 4);
                animBlocks.add(new AnimBlockRange(dataStart, dataEnd));
            }
        }

        List<AnimDescIndex> animDescs = new ArrayList<>(Math.max(0, numLocalAnim));
        for (int i = 0; i < numLocalAnim; i++) {
            int off = localAnimIndex + i * ANIMDESC_STRIDE;
            if (off < 0 || off + ANIMDESC_STRIDE > mdlBytes.length) {
                break;
            }
            String name = readRelativeCString(mdlBytes, buf, off, off + 4);
            float fps = buf.getFloat(off + 8);
            int animFlags = buf.getInt(off + 12);
            int numFrames = buf.getInt(off + 16);
            int animBlock = buf.getInt(off + 52);
            int animIndex = buf.getInt(off + 56);
            int sectionIndex = buf.getInt(off + 80);
            int sectionFrames = buf.getInt(off + 84);
            animDescs.add(new AnimDescIndex(
                    i, off, name, fps, animFlags, numFrames, animBlock, animIndex, sectionIndex, sectionFrames
            ));
        }

        List<SequenceIndexEntry> sequences = new ArrayList<>(Math.max(0, numLocalSeq));
        Map<String, SequenceIndexEntry> sequencesByLower = new LinkedHashMap<>(Math.max(0, numLocalSeq));
        for (int i = 0; i < numLocalSeq; i++) {
            int seqOff = localSeqIndex + i * SEQDESC_STRIDE;
            if (seqOff < 0 || seqOff + SEQDESC_STRIDE > mdlBytes.length) {
                break;
            }
            String seqName = readRelativeCString(mdlBytes, buf, seqOff, seqOff + 4);
            String activityName = readRelativeCString(mdlBytes, buf, seqOff, seqOff + 8);
            int seqFlags = buf.getInt(seqOff + 12);
            int animIndexIndex = buf.getInt(seqOff + 60);
            int groupSize0 = buf.getInt(seqOff + 68);
            int groupSize1 = buf.getInt(seqOff + 72);
            if (animIndexIndex == 0 || groupSize0 <= 0 || groupSize1 <= 0) {
                continue;
            }
            int blendOff = seqOff + animIndexIndex;
            if (blendOff < 0 || blendOff + 2 > mdlBytes.length) {
                continue;
            }
            int animDescIdx = buf.getShort(blendOff);
            if (animDescIdx < 0 || animDescIdx >= animDescs.size()) {
                continue;
            }
            AnimDescIndex anim = animDescs.get(animDescIdx);
            int combinedFlags = seqFlags | (anim.flags() & (SourceSequence.STUDIO_LOOPING | STUDIO_SNAP | STUDIO_DELTA));
            SequenceIndexEntry entry = new SequenceIndexEntry(
                    seqName,
                    activityName,
                    combinedFlags,
                    animDescIdx,
                    anim.fps(),
                    anim.numFrames()
            );
            sequences.add(entry);
            if (!seqName.isBlank()) {
                sequencesByLower.putIfAbsent(seqName.toLowerCase(Locale.ROOT), entry);
            }
        }

        return new AnimationMdlIndex(
                version,
                checksum,
                modelName,
                flags,
                eyePosition,
                hullMin,
                hullMax,
                bones,
                boneScales,
                animBlockPath,
                animBlocks,
                animDescs,
                sequences,
                sequencesByLower,
                includeModels
        );
    }

    private static String normalizeIncludeModelPath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String s = rawPath.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        if (s.isEmpty()) {
            return "";
        }
        if (!s.startsWith("models/") && !s.startsWith("data/")) {
            s = "models/" + s;
        }
        return s;
    }

    /**
     * Lazily decodes a single named sequence from an indexed MDL and its optional external {@code .ani} payload.
     */
    public static @Nullable SourceSequence decodeSingleSequence(
            byte[] mdlBytes,
            @Nullable byte[] aniBytes,
            AnimationMdlIndex index,
            String sequenceName
    ) {
        if (mdlBytes == null || index == null || sequenceName == null || sequenceName.isBlank()) {
            return null;
        }
        SequenceIndexEntry seqEntry = index.findSequence(sequenceName);
        if (seqEntry == null) {
            return null;
        }
        int animIdx = seqEntry.animDescIndex();
        if (animIdx < 0 || animIdx >= index.animDescs().size()) {
            return null;
        }
        AnimDescIndex anim = index.animDescs().get(animIdx);
        ByteBuffer mdlBuf = ByteBuffer.wrap(mdlBytes).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer aniBuf = (aniBytes != null && aniBytes.length > 0)
                ? ByteBuffer.wrap(aniBytes).order(ByteOrder.LITTLE_ENDIAN)
                : null;

        List<SourceBoneKeyframe> frames = decodeAnimDescFrames(
                mdlBytes,
                mdlBuf,
                aniBytes,
                aniBuf,
                anim,
                index.animBlocks(),
                index.bones(),
                index.boneScales()
        );
        if (frames.isEmpty()) {
            return null;
        }
        return new SourceSequence(seqEntry.name(), anim.fps(), seqEntry.flags(), frames);
    }

    /**
     * Builds a meshless {@link LoadedSourceModel} carrying the full skeleton from an animation-only MDL
     * so retargeting can operate without requiring {@code .vvd}/{@code .vtx} mesh files.
     */
    public static LoadedSourceModel buildAnimationOnlyRig(String modelId, AnimationMdlIndex index) {
        List<SourceBone> bones = CanonicalValveBipedBind.repairBonesIfDegenerate(index.bones());
        float recommendedScale = computeAnimRigScale(bones, index.hullMin(), index.hullMax());
        float rootYawOffsetDeg = detectAnimRigYawOffsetDeg(bones);

        Matrix4f basis = new Matrix4f()
                .rotateY((float) Math.toRadians(rootYawOffsetDeg))
                .rotateX((float) (-Math.PI / 2.0))
                .scale(recommendedScale);

        Vector3f mcEye = basis.transformPosition(new Vector3f(index.eyePosition()));
        if (!Float.isFinite(mcEye.y) || mcEye.y < 0.25f) {
            mcEye = new Vector3f(0.0f, 1.62f, 0.0f);
        }
        Vector3f mcMin = new Vector3f(-0.35f, 0.0f, -0.35f);
        Vector3f mcMax = new Vector3f(0.35f, 1.80f, 0.35f);

        return new LoadedSourceModel(
                modelId,
                index.name(),
                bones,
                List.of(),
                List.of(),
                new int[0][],
                List.of(),
                List.of(),
                List.of(),
                recommendedScale,
                rootYawOffsetDeg,
                mcEye,
                mcMin,
                mcMax
        );
    }

    private static List<SourceBoneKeyframe> decodeAnimDescFrames(
            byte[] mdlBytes,
            ByteBuffer mdlBuf,
            @Nullable byte[] aniBytes,
            @Nullable ByteBuffer aniBuf,
            AnimDescIndex anim,
            List<AnimBlockRange> animBlocks,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales
    ) {
        int numFrames = anim.numFrames();
        if (numFrames <= 0) {
            return List.of();
        }
        if ((anim.flags() & STUDIO_ALLZEROS) != 0) {
            return List.of(new SourceBoneKeyframe(Map.of(), Map.of()));
        }
        if (anim.sectionFrames() > 0 && anim.sectionIndex() != 0) {
            return decodeSectionedAnimWithExternal(
                    mdlBytes,
                    mdlBuf,
                    aniBytes,
                    aniBuf,
                    anim.offset(),
                    anim.flags(),
                    numFrames,
                    anim.sectionIndex(),
                    anim.sectionFrames(),
                    animBlocks,
                    bones,
                    boneScales
            );
        }

        byte[] srcBytes;
        ByteBuffer srcBuf;
        int startOff;
        if (anim.animBlock() == 0) {
            if (anim.animIndex() <= 0) {
                return List.of();
            }
            srcBytes = mdlBytes;
            srcBuf = mdlBuf;
            startOff = anim.offset() + anim.animIndex();
        } else {
            if (aniBytes == null || aniBuf == null
                    || anim.animBlock() < 0 || anim.animBlock() >= animBlocks.size()
                    || anim.animIndex() < 0) {
                return List.of();
            }
            AnimBlockRange range = animBlocks.get(anim.animBlock());
            if (range.dataStart() < 0) {
                return List.of();
            }
            srcBytes = aniBytes;
            srcBuf = aniBuf;
            startOff = range.dataStart() + anim.animIndex();
        }

        if ((anim.flags() & STUDIO_FRAMEANIM) != 0) {
            return decodeFrameAnim(srcBytes, srcBuf, startOff, numFrames, bones);
        }
        return decodeSingleSectionAnim(srcBytes, srcBuf, startOff, anim.flags(), numFrames, bones, boneScales);
    }

    private static List<SourceBoneKeyframe> decodeSectionedAnimWithExternal(
            byte[] mdlBytes,
            ByteBuffer mdlBuf,
            @Nullable byte[] aniBytes,
            @Nullable ByteBuffer aniBuf,
            int animDescOff,
            int animFlags,
            int numFrames,
            int sectionIndex,
            int sectionFrames,
            List<AnimBlockRange> animBlocks,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales
    ) {
        int numSections = ((numFrames - 1) / sectionFrames) + 1;
        List<SourceBoneKeyframe> allFrames = new ArrayList<>(Math.min(numFrames, MAX_SINGLE_SECTION_FRAMES));
        for (int sec = 0; sec < numSections; sec++) {
            int secHeaderOff = animDescOff + sectionIndex + sec * 8;
            if (secHeaderOff < 0 || secHeaderOff + 8 > mdlBytes.length) {
                break;
            }
            int secAnimBlock = mdlBuf.getInt(secHeaderOff);
            int secAnimIndex = mdlBuf.getInt(secHeaderOff + 4);
            int startFrame = sec * sectionFrames;
            int framesInSection = Math.min(sectionFrames, numFrames - startFrame);
            if (framesInSection <= 0) {
                break;
            }

            byte[] srcBytes;
            ByteBuffer srcBuf;
            int absStart;
            if (secAnimBlock == 0) {
                if (secAnimIndex <= 0) {
                    return List.of();
                }
                srcBytes = mdlBytes;
                srcBuf = mdlBuf;
                absStart = animDescOff + secAnimIndex;
            } else {
                if (aniBytes == null || aniBuf == null
                        || secAnimBlock < 0 || secAnimBlock >= animBlocks.size()
                        || secAnimIndex < 0) {
                    return List.of();
                }
                AnimBlockRange range = animBlocks.get(secAnimBlock);
                if (range.dataStart() < 0) {
                    return List.of();
                }
                srcBytes = aniBytes;
                srcBuf = aniBuf;
                absStart = range.dataStart() + secAnimIndex;
            }

            List<SourceBoneKeyframe> secFrames = (animFlags & STUDIO_FRAMEANIM) != 0
                    ? decodeFrameAnim(srcBytes, srcBuf, absStart, framesInSection, bones)
                    : decodeSingleSectionAnim(srcBytes, srcBuf, absStart, animFlags, framesInSection, bones, boneScales);
            allFrames.addAll(secFrames);
        }
        return allFrames;
    }

    private static float computeAnimRigScale(List<SourceBone> bones, Vector3f hullMin, Vector3f hullMax) {
        float height = hullMax.z - hullMin.z;
        if (!Float.isFinite(height) || height < 2.0f) {
            List<Vector3f> worldPos = computeBoneWorldPositions(bones);
            float minZ = Float.POSITIVE_INFINITY;
            float maxZ = Float.NEGATIVE_INFINITY;
            for (Vector3f p : worldPos) {
                if (Float.isFinite(p.z)) {
                    minZ = Math.min(minZ, p.z);
                    maxZ = Math.max(maxZ, p.z);
                }
            }
            if (Float.isFinite(minZ) && Float.isFinite(maxZ) && maxZ - minZ >= 2.0f) {
                height = maxZ - minZ;
            }
        }
        if (!Float.isFinite(height) || height < 2.0f) {
            return 0.025f;
        }
        return Math.max(0.005f, Math.min(0.25f, 1.80f / height));
    }

    private static float detectAnimRigYawOffsetDeg(List<SourceBone> bones) {
        if (bones.isEmpty()) {
            return -90.0f;
        }
        List<Vector3f> worldPos = computeBoneWorldPositions(bones);
        Vector3f left = findBoneWorldPos(bones, worldPos, "l_thigh", "l_upperarm", "l_foot");
        Vector3f right = findBoneWorldPos(bones, worldPos, "r_thigh", "r_upperarm", "r_foot");
        if (left == null || right == null) {
            return -90.0f;
        }
        float lx = left.x - right.x;
        float ly = left.y - right.y;
        float lenSq = lx * lx + ly * ly;
        if (lenSq < 1e-4f) {
            return -90.0f;
        }
        float invLen = (float) (1.0 / Math.sqrt(lenSq));
        lx *= invLen;
        ly *= invLen;
        float fx = ly;
        float fy = -lx;
        return (float) Math.toDegrees(Math.atan2(-fx, -fy));
    }

    private static List<Vector3f> computeBoneWorldPositions(List<SourceBone> bones) {
        List<Matrix4f> worldMats = new ArrayList<>(bones.size());
        List<Vector3f> positions = new ArrayList<>(bones.size());
        for (int i = 0; i < bones.size(); i++) {
            SourceBone bone = bones.get(i);
            Matrix4f local = new Matrix4f().translation(bone.restPos()).rotate(bone.restQuat());
            Matrix4f world = (bone.parentIndex() >= 0 && bone.parentIndex() < i)
                    ? new Matrix4f(worldMats.get(bone.parentIndex())).mul(local)
                    : local;
            worldMats.add(world);
            positions.add(world.getTranslation(new Vector3f()));
        }
        return positions;
    }

    private static @Nullable Vector3f findBoneWorldPos(List<SourceBone> bones, List<Vector3f> worldPos, String... suffixes) {
        for (String suffix : suffixes) {
            for (int i = 0; i < bones.size(); i++) {
                if (bones.get(i).name().toLowerCase(Locale.ROOT).endsWith(suffix)) {
                    return worldPos.get(i);
                }
            }
        }
        return null;
    }

    private static List<MdlFlex> parseMeshFlexes(
            byte[] bytes,
            ByteBuffer buf,
            int flexStart,
            int numFlexes,
            List<String> flexDescNames,
            float fixedPointScale
    ) {
        if (numFlexes <= 0 || flexStart <= 0) {
            return List.of();
        }
        Map<String, List<MdlVertAnim>> grouped = new LinkedHashMap<>();
        for (int f = 0; f < numFlexes; f++) {
            int fOff = flexStart + f * FLEX_STRIDE;
            if (fOff < 0 || fOff + FLEX_STRIDE > bytes.length) {
                break;
            }
            int flexDescIdx = buf.getInt(fOff);
            int numVerts = buf.getInt(fOff + 20);
            int vertIndex = buf.getInt(fOff + 24);
            int vertAnimType = buf.get(fOff + 32) & 0xFF;

            String flexName = (flexDescIdx >= 0 && flexDescIdx < flexDescNames.size())
                    ? flexDescNames.get(flexDescIdx)
                    : "flex_" + flexDescIdx;

            if (numVerts <= 0 || vertIndex == 0) {
                continue;
            }
            int stride = (vertAnimType == 1) ? 18 : 16;
            int vStart = fOff + vertIndex;
            List<MdlVertAnim> list = grouped.computeIfAbsent(flexName, k -> new ArrayList<>(numVerts));
            for (int v = 0; v < numVerts; v++) {
                int vOff = vStart + v * stride;
                if (vOff < 0 || vOff + stride > bytes.length) {
                    break;
                }
                int origVertIdx = buf.getShort(vOff) & 0xFFFF;
                short sdx = buf.getShort(vOff + 4);
                short sdy = buf.getShort(vOff + 6);
                short sdz = buf.getShort(vOff + 8);
                short sndx = buf.getShort(vOff + 10);
                short sndy = buf.getShort(vOff + 12);
                short sndz = buf.getShort(vOff + 14);

                float dx, dy, dz, ndx, ndy, ndz;
                if (fixedPointScale != 0.0f) {
                    dx = sdx * fixedPointScale;
                    dy = sdy * fixedPointScale;
                    dz = sdz * fixedPointScale;
                    ndx = sndx / 4096.0f;
                    ndy = sndy / 4096.0f;
                    ndz = sndz / 4096.0f;
                } else {
                    dx = VtfParser.float16ToFloat(sdx & 0xFFFF);
                    dy = VtfParser.float16ToFloat(sdy & 0xFFFF);
                    dz = VtfParser.float16ToFloat(sdz & 0xFFFF);
                    ndx = VtfParser.float16ToFloat(sndx & 0xFFFF);
                    ndy = VtfParser.float16ToFloat(sndy & 0xFFFF);
                    ndz = VtfParser.float16ToFloat(sndz & 0xFFFF);
                }

                float wrinkle = 0.0f;
                if (vertAnimType == 1) {
                    short sw = buf.getShort(vOff + 16);
                    wrinkle = (fixedPointScale != 0.0f)
                            ? sw * fixedPointScale
                            : VtfParser.float16ToFloat(sw & 0xFFFF);
                }
                list.add(new MdlVertAnim(origVertIdx, dx, dy, dz, ndx, ndy, ndz, wrinkle));
            }
        }

        List<MdlFlex> result = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<MdlVertAnim>> entry : grouped.entrySet()) {
            result.add(new MdlFlex(entry.getKey(), entry.getValue()));
        }
        return result;
    }

    private static List<ParsedAnimDesc> parseAnimDescs(
            byte[] bytes,
            ByteBuffer buf,
            int localAnimIndex,
            int numLocalAnim,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales
    ) {
        List<ParsedAnimDesc> result = new ArrayList<>(Math.max(0, numLocalAnim));
        for (int i = 0; i < numLocalAnim; i++) {
            int off = localAnimIndex + i * ANIMDESC_STRIDE;
            if (off < 0 || off + ANIMDESC_STRIDE > bytes.length) {
                break;
            }
            String name = readRelativeCString(bytes, buf, off, off + 4);
            float fps = buf.getFloat(off + 8);
            int animFlags = buf.getInt(off + 12);
            int numFrames = buf.getInt(off + 16);
            int animBlock = buf.getInt(off + 52);
            int animIndex = buf.getInt(off + 56);
            int sectionIndex = buf.getInt(off + 80);
            int sectionFrames = buf.getInt(off + 84);

            List<SourceBoneKeyframe> frames;
            if (numFrames <= 0) {
                frames = List.of();
            } else if ((animFlags & STUDIO_ALLZEROS) != 0) {
                frames = List.of(new SourceBoneKeyframe(Map.of(), Map.of()));
            } else if (sectionFrames > 0 && sectionIndex != 0) {
                frames = decodeSectionedAnim(
                        bytes, buf, off, animFlags, numFrames, sectionIndex, sectionFrames, bones, boneScales);
            } else if (animBlock != 0 || animIndex <= 0) {
                // External .ani block or missing embedded data — skip safely
                frames = List.of();
            } else if ((animFlags & STUDIO_FRAMEANIM) != 0) {
                frames = decodeFrameAnim(bytes, buf, off + animIndex, numFrames, bones);
            } else {
                frames = decodeSingleSectionAnim(
                        bytes, buf, off + animIndex, animFlags, numFrames, bones, boneScales);
            }

            result.add(new ParsedAnimDesc(name, fps, animFlags, frames));
        }
        return result;
    }

    private static List<SourceBoneKeyframe> decodeSectionedAnim(
            byte[] bytes,
            ByteBuffer buf,
            int animDescOff,
            int animFlags,
            int numFrames,
            int sectionIndex,
            int sectionFrames,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales
    ) {
        int numSections = ((numFrames - 1) / sectionFrames) + 1;
        List<SourceBoneKeyframe> allFrames = new ArrayList<>(numFrames);
        for (int sec = 0; sec < numSections; sec++) {
            int secHeaderOff = animDescOff + sectionIndex + sec * 8;
            if (secHeaderOff < 0 || secHeaderOff + 8 > bytes.length) {
                break;
            }
            int secAnimBlock = buf.getInt(secHeaderOff);
            int secAnimIndex = buf.getInt(secHeaderOff + 4);
            int startFrame = sec * sectionFrames;
            int framesInSection = Math.min(sectionFrames, numFrames - startFrame);
            if (secAnimBlock != 0 || secAnimIndex <= 0) {
                return List.of();
            }
            List<SourceBoneKeyframe> secFrames = (animFlags & STUDIO_FRAMEANIM) != 0
                    ? decodeFrameAnim(bytes, buf, animDescOff + secAnimIndex, framesInSection, bones)
                    : decodeSingleSectionAnim(
                            bytes, buf, animDescOff + secAnimIndex, animFlags, framesInSection, bones, boneScales);
            allFrames.addAll(secFrames);
        }
        return allFrames;
    }

    private static List<SourceBoneKeyframe> decodeSingleSectionAnim(
            byte[] bytes,
            ByteBuffer buf,
            int animStart,
            int animDescFlags,
            int numFrames,
            List<SourceBone> bones,
            List<BoneScaleInfo> boneScales
    ) {
        if (animStart <= 0 || animStart >= bytes.length || numFrames <= 0) {
            return List.of();
        }
        boolean isDescDelta = (animDescFlags & STUDIO_DELTA) != 0;
        int cappedFrames = Math.min(numFrames, MAX_SINGLE_SECTION_FRAMES);

        List<Map<Integer, Vector3f>> framePos = new ArrayList<>(cappedFrames);
        List<Map<Integer, Quaternionf>> frameRot = new ArrayList<>(cappedFrames);
        for (int f = 0; f < cappedFrames; f++) {
            framePos.add(new LinkedHashMap<>());
            frameRot.add(new LinkedHashMap<>());
        }

        int cur = animStart;
        int guard = 0;
        while (cur >= 0 && cur + 4 <= bytes.length && guard++ < bones.size() + 4) {
            int boneIdx = buf.get(cur) & 0xFF;
            if (boneIdx == 255) {
                break;
            }
            int flags = buf.get(cur + 1) & 0xFF;
            int nextOffset = buf.getShort(cur + 2) & 0xFFFF;

            if (boneIdx < bones.size()) {
                BoneScaleInfo bInfo = boneScales.get(boneIdx);
                boolean isDelta = isDescDelta || (flags & STUDIO_ANIM_DELTA) != 0;
                int ptr = cur + 4;

                Quaternionf rawQuat = null;
                if ((flags & STUDIO_ANIM_RAWROT2) != 0) {
                    if (ptr + 8 <= bytes.length) {
                        rawQuat = readQuat64(buf, ptr);
                    }
                    ptr += 8;
                } else if ((flags & STUDIO_ANIM_RAWROT) != 0) {
                    if (ptr + 6 <= bytes.length) {
                        rawQuat = readQuat48(buf, ptr);
                    }
                    ptr += 6;
                }

                Vector3f rawPos = null;
                if ((flags & STUDIO_ANIM_RAWPOS) != 0) {
                    if (ptr + 6 <= bytes.length) {
                        rawPos = readVec48(buf, ptr);
                    }
                    ptr += 6;
                }

                int rotPtr = -1;
                if ((flags & STUDIO_ANIM_ANIMROT) != 0) {
                    rotPtr = ptr;
                    ptr += 6;
                }
                int posPtr = -1;
                if ((flags & STUDIO_ANIM_ANIMPOS) != 0) {
                    posPtr = ptr;
                }

                for (int f = 0; f < cappedFrames; f++) {
                    if (rawQuat != null) {
                        frameRot.get(f).put(boneIdx, new Quaternionf(rawQuat));
                    } else if (rotPtr >= 0 && rotPtr + 6 <= bytes.length) {
                        float rx = decodeRleChannel(bytes, buf, rotPtr, 0, f,
                                isDelta ? 0.0f : bInfo.baseRot().x, bInfo.rotScale().x);
                        float ry = decodeRleChannel(bytes, buf, rotPtr, 1, f,
                                isDelta ? 0.0f : bInfo.baseRot().y, bInfo.rotScale().y);
                        float rz = decodeRleChannel(bytes, buf, rotPtr, 2, f,
                                isDelta ? 0.0f : bInfo.baseRot().z, bInfo.rotScale().z);
                        Quaternionf q = new Quaternionf().rotationZYX(rz, ry, rx).normalize();
                        frameRot.get(f).put(boneIdx, q);
                    }

                    if (rawPos != null) {
                        framePos.get(f).put(boneIdx, new Vector3f(rawPos));
                    } else if (posPtr >= 0 && posPtr + 6 <= bytes.length) {
                        float px = decodeRleChannel(bytes, buf, posPtr, 0, f,
                                isDelta ? 0.0f : bInfo.basePos().x, bInfo.posScale().x);
                        float py = decodeRleChannel(bytes, buf, posPtr, 1, f,
                                isDelta ? 0.0f : bInfo.basePos().y, bInfo.posScale().y);
                        float pz = decodeRleChannel(bytes, buf, posPtr, 2, f,
                                isDelta ? 0.0f : bInfo.basePos().z, bInfo.posScale().z);
                        framePos.get(f).put(boneIdx, new Vector3f(px, py, pz));
                    }
                }
            }

            if (nextOffset == 0) {
                break;
            }
            cur += nextOffset;
        }

        List<SourceBoneKeyframe> frames = new ArrayList<>(cappedFrames);
        for (int f = 0; f < cappedFrames; f++) {
            frames.add(new SourceBoneKeyframe(framePos.get(f), frameRot.get(f)));
        }
        return frames;
    }

    private static List<SourceBoneKeyframe> decodeFrameAnim(
            byte[] bytes,
            ByteBuffer buf,
            int frameAnimOff,
            int numFrames,
            List<SourceBone> bones
    ) {
        if (frameAnimOff <= 0 || frameAnimOff + 24 > bytes.length || numFrames <= 0) {
            return List.of();
        }
        int constantsOff = buf.getInt(frameAnimOff);
        int frameOff = buf.getInt(frameAnimOff + 4);
        int frameLength = buf.getInt(frameAnimOff + 8);
        int boneFlagsOff = frameAnimOff + 24;
        int boneCount = bones.size();
        if (boneFlagsOff + boneCount > bytes.length || frameLength <= 0) {
            return List.of();
        }

        int cappedFrames = Math.min(numFrames, MAX_SINGLE_SECTION_FRAMES);
        Map<Integer, Quaternionf> constRots = new LinkedHashMap<>();
        Map<Integer, Vector3f> constPos = new LinkedHashMap<>();

        if (constantsOff > 0) {
            int cPtr = frameAnimOff + constantsOff;
            for (int b = 0; b < boneCount; b++) {
                int bf = bytes[boneFlagsOff + b] & 0xFF;
                if ((bf & STUDIO_FRAME_RAWROT) != 0) {
                    if (cPtr + 6 <= bytes.length) {
                        constRots.put(b, readQuat48(buf, cPtr));
                    }
                    cPtr += 6;
                }
                if ((bf & STUDIO_FRAME_CONST_ROT2) != 0) {
                    if (cPtr + 6 <= bytes.length) {
                        constRots.put(b, readQuat48S(buf, cPtr));
                    }
                    cPtr += 6;
                }
                if ((bf & STUDIO_FRAME_RAWPOS) != 0) {
                    if (cPtr + 6 <= bytes.length) {
                        constPos.put(b, readVec48(buf, cPtr));
                    }
                    cPtr += 6;
                }
                if ((bf & STUDIO_FRAME_CONST_POS2) != 0) {
                    if (cPtr + 12 <= bytes.length) {
                        constPos.put(b, readVec3(buf, cPtr));
                    }
                    cPtr += 12;
                }
            }
        }

        List<SourceBoneKeyframe> frames = new ArrayList<>(cappedFrames);
        for (int f = 0; f < cappedFrames; f++) {
            Map<Integer, Vector3f> posMap = new LinkedHashMap<>(constPos);
            Map<Integer, Quaternionf> rotMap = new LinkedHashMap<>(constRots);
            if (frameOff > 0) {
                int fPtr = frameAnimOff + frameOff + f * frameLength;
                for (int b = 0; b < boneCount; b++) {
                    int bf = bytes[boneFlagsOff + b] & 0xFF;
                    if ((bf & STUDIO_FRAME_ANIMROT) != 0) {
                        if (fPtr + 6 <= bytes.length) {
                            rotMap.put(b, readQuat48(buf, fPtr));
                        }
                        fPtr += 6;
                    }
                    if ((bf & STUDIO_FRAME_ANIM_ROT2) != 0) {
                        if (fPtr + 6 <= bytes.length) {
                            rotMap.put(b, readQuat48S(buf, fPtr));
                        }
                        fPtr += 6;
                    }
                    if ((bf & STUDIO_FRAME_ANIMPOS) != 0) {
                        if (fPtr + 6 <= bytes.length) {
                            posMap.put(b, readVec48(buf, fPtr));
                        }
                        fPtr += 6;
                    }
                    if ((bf & STUDIO_FRAME_FULLANIMPOS) != 0) {
                        if (fPtr + 12 <= bytes.length) {
                            posMap.put(b, readVec3(buf, fPtr));
                        }
                        fPtr += 12;
                    }
                }
            }
            frames.add(new SourceBoneKeyframe(posMap, rotMap));
        }
        return frames;
    }

    private static float decodeRleChannel(
            byte[] bytes,
            ByteBuffer buf,
            int valuePtrStart,
            int axis,
            int frame,
            float baseValue,
            float scale
    ) {
        int relOffset = buf.getShort(valuePtrStart + axis * 2) & 0xFFFF;
        if (relOffset == 0) {
            return baseValue;
        }
        int ptr = valuePtrStart + relOffset;
        int remaining = frame;
        while (ptr >= 0 && ptr + 2 <= bytes.length) {
            int valid = bytes[ptr] & 0xFF;
            int total = bytes[ptr + 1] & 0xFF;
            if (total == 0) {
                break;
            }
            if (remaining < total) {
                int sampleIdx = Math.min(remaining, Math.max(0, valid - 1));
                int valOff = ptr + 2 + sampleIdx * 2;
                if (valid == 0 || valOff + 2 > bytes.length) {
                    return baseValue;
                }
                short raw = buf.getShort(valOff);
                return baseValue + raw * scale;
            }
            remaining -= total;
            ptr += (1 + valid) * 2;
        }
        return baseValue;
    }

    private static ParsedSequencesResult parseSequences(
            byte[] bytes,
            ByteBuffer buf,
            int localSeqIndex,
            int numLocalSeq,
            List<ParsedAnimDesc> animDescs
    ) {
        List<SourceSequence> sequences = new ArrayList<>(Math.max(0, numLocalSeq));
        List<SourceSequenceMeta> sequenceMetas = new ArrayList<>(Math.max(0, numLocalSeq));
        for (int i = 0; i < numLocalSeq; i++) {
            int seqOff = localSeqIndex + i * SEQDESC_STRIDE;
            if (seqOff < 0 || seqOff + SEQDESC_STRIDE > bytes.length) {
                break;
            }
            String seqName = readRelativeCString(bytes, buf, seqOff, seqOff + 4);
            String activityName = readRelativeCString(bytes, buf, seqOff, seqOff + 8);
            int seqFlags = buf.getInt(seqOff + 12);
            int activityId = buf.getInt(seqOff + 16);
            int actWeight = buf.getInt(seqOff + 20);
            int numEvents = buf.getInt(seqOff + 24);
            int eventIndex = buf.getInt(seqOff + 28);
            int animIndexIndex = buf.getInt(seqOff + 60);
            int groupSize0 = buf.getInt(seqOff + 68);
            int groupSize1 = buf.getInt(seqOff + 72);
            float fadeInTime = buf.getFloat(seqOff + 104);
            float fadeOutTime = buf.getFloat(seqOff + 108);

            if (animIndexIndex == 0 || groupSize0 <= 0 || groupSize1 <= 0) {
                continue;
            }
            int blendOff = seqOff + animIndexIndex;
            if (blendOff < 0 || blendOff + 2 > bytes.length) {
                continue;
            }
            int animDescIdx = buf.getShort(blendOff);
            if (animDescIdx < 0 || animDescIdx >= animDescs.size()) {
                continue;
            }
            ParsedAnimDesc anim = animDescs.get(animDescIdx);
            if (anim.frames().isEmpty()) {
                continue;
            }
            int combinedFlags = seqFlags | (anim.flags() & (SourceSequence.STUDIO_LOOPING | STUDIO_SNAP | STUDIO_DELTA));
            int lastFrameIdx = Math.max(0, anim.frames().size() - 1);

            List<SourceSequenceEvent> events = new ArrayList<>(Math.max(0, numEvents));
            if (numEvents > 0 && eventIndex != 0) {
                for (int e = 0; e < numEvents; e++) {
                    int evOff = seqOff + eventIndex + e * EVENT_STRIDE;
                    if (evOff < 0 || evOff + EVENT_STRIDE > bytes.length) {
                        break;
                    }
                    float cycle = buf.getFloat(evOff);
                    float safeCycle = Float.isFinite(cycle) ? Math.max(0.0f, Math.min(1.0f, cycle)) : 0.0f;
                    int eventId = buf.getInt(evOff + 4);
                    int eventType = buf.getInt(evOff + 8);
                    String options = readFixedString(bytes, evOff + 12, 64);
                    String eventName = readRelativeCString(bytes, buf, evOff, evOff + 76);
                    int frame = Math.round(safeCycle * lastFrameIdx);
                    events.add(new SourceSequenceEvent(frame, safeCycle, eventId, eventType, options, eventName));
                }
            }

            sequences.add(new SourceSequence(seqName, anim.fps(), combinedFlags, anim.frames()));
            sequenceMetas.add(new SourceSequenceMeta(
                    seqName,
                    activityName,
                    activityId,
                    actWeight,
                    combinedFlags,
                    fadeInTime,
                    fadeOutTime,
                    (combinedFlags & STUDIO_SNAP) != 0,
                    (combinedFlags & STUDIO_DELTA) != 0,
                    events
            ));
        }
        return new ParsedSequencesResult(sequences, sequenceMetas);
    }

    private static JiggleBoneParams readJiggleBone(ByteBuffer buf, int off) {
        return new JiggleBoneParams(
                buf.getInt(off),
                buf.getFloat(off + 4),
                buf.getFloat(off + 8),
                buf.getFloat(off + 12),
                buf.getFloat(off + 16),
                buf.getFloat(off + 20),
                buf.getFloat(off + 24),
                buf.getFloat(off + 28),
                buf.getFloat(off + 32),
                buf.getFloat(off + 36),
                buf.getFloat(off + 40),
                buf.getFloat(off + 44),
                buf.getFloat(off + 48),
                buf.getFloat(off + 52),
                buf.getFloat(off + 56),
                buf.getFloat(off + 60),
                buf.getFloat(off + 64),
                buf.getFloat(off + 68),
                buf.getFloat(off + 72),
                buf.getFloat(off + 76),
                buf.getFloat(off + 80),
                buf.getFloat(off + 84),
                buf.getFloat(off + 88),
                buf.getFloat(off + 92),
                buf.getFloat(off + 96),
                buf.getFloat(off + 100),
                buf.getFloat(off + 104),
                buf.getFloat(off + 108),
                buf.getFloat(off + 112),
                buf.getFloat(off + 116)
        );
    }

    private static Vector3f readVec3(ByteBuffer buf, int off) {
        return new Vector3f(buf.getFloat(off), buf.getFloat(off + 4), buf.getFloat(off + 8));
    }

    private static Quaternionf readQuat(ByteBuffer buf, int off) {
        Quaternionf q = new Quaternionf(
                buf.getFloat(off),
                buf.getFloat(off + 4),
                buf.getFloat(off + 8),
                buf.getFloat(off + 12)
        );
        if (q.lengthSquared() < 1e-10f) {
            return new Quaternionf();
        }
        return q.normalize();
    }

    private static Quaternionf readQuat48(ByteBuffer buf, int off) {
        int rawX = buf.getShort(off) & 0xFFFF;
        int rawY = buf.getShort(off + 2) & 0xFFFF;
        int rawZAndW = buf.getShort(off + 4) & 0xFFFF;
        int rawZ = rawZAndW & 0x7FFF;
        boolean wNeg = (rawZAndW & 0x8000) != 0;

        float x = (rawX - 32768) * (1.0f / 32768.0f);
        float y = (rawY - 32768) * (1.0f / 32768.0f);
        float z = (rawZ - 16384) * (1.0f / 16384.0f);
        float wSq = Math.max(0.0f, 1.0f - x * x - y * y - z * z);
        float w = (float) Math.sqrt(wSq);
        if (wNeg) {
            w = -w;
        }
        Quaternionf q = new Quaternionf(x, y, z, w);
        return q.lengthSquared() > 1e-8f ? q.normalize() : new Quaternionf();
    }

    private static Quaternionf readQuat48S(ByteBuffer buf, int off) {
        int s0 = buf.getShort(off) & 0xFFFF;
        int s1 = buf.getShort(off + 2) & 0xFFFF;
        int s2 = buf.getShort(off + 4) & 0xFFFF;

        int rawA = s0 & 0x7FFF;
        int rawB = s1 & 0x7FFF;
        int rawC = s2 & 0x7FFF;
        int missingIdx = ((s0 >>> 15) & 1) | (((s1 >>> 15) & 1) << 1);
        boolean neg = ((s2 >>> 15) & 1) != 0;

        float fa = (rawA - 16384) * QUAT48S_SCALE;
        float fb = (rawB - 16384) * QUAT48S_SCALE;
        float fc = (rawC - 16384) * QUAT48S_SCALE;
        float missing = (float) Math.sqrt(Math.max(0.0f, 1.0f - fa * fa - fb * fb - fc * fc));
        if (neg) {
            missing = -missing;
        }

        Quaternionf q = switch (missingIdx) {
            case 0 -> new Quaternionf(missing, fa, fb, fc);
            case 1 -> new Quaternionf(fa, missing, fb, fc);
            case 2 -> new Quaternionf(fa, fb, missing, fc);
            default -> new Quaternionf(fa, fb, fc, missing);
        };
        return q.lengthSquared() > 1e-8f ? q.normalize() : new Quaternionf();
    }

    private static Quaternionf readQuat64(ByteBuffer buf, int off) {
        long bits = buf.getLong(off);
        long rawX = bits & 0x1FFFFFL;
        long rawY = (bits >>> 21) & 0x1FFFFFL;
        long rawZ = (bits >>> 42) & 0x1FFFFFL;
        boolean wNeg = ((bits >>> 63) & 1L) != 0;

        float x = (rawX - 1048576L) * (1.0f / 1048576.5f);
        float y = (rawY - 1048576L) * (1.0f / 1048576.5f);
        float z = (rawZ - 1048576L) * (1.0f / 1048576.5f);
        float wSq = Math.max(0.0f, 1.0f - x * x - y * y - z * z);
        float w = (float) Math.sqrt(wSq);
        if (wNeg) {
            w = -w;
        }
        Quaternionf q = new Quaternionf(x, y, z, w);
        return q.lengthSquared() > 1e-8f ? q.normalize() : new Quaternionf();
    }

    private static Vector3f readVec48(ByteBuffer buf, int off) {
        float x = VtfParser.float16ToFloat(buf.getShort(off) & 0xFFFF);
        float y = VtfParser.float16ToFloat(buf.getShort(off + 2) & 0xFFFF);
        float z = VtfParser.float16ToFloat(buf.getShort(off + 4) & 0xFFFF);
        return new Vector3f(x, y, z);
    }

    private static Matrix4f readMatrix3x4(ByteBuffer buf, int off) {
        float r0c0 = buf.getFloat(off);
        float r0c1 = buf.getFloat(off + 4);
        float r0c2 = buf.getFloat(off + 8);
        float r0c3 = buf.getFloat(off + 12);

        float r1c0 = buf.getFloat(off + 16);
        float r1c1 = buf.getFloat(off + 20);
        float r1c2 = buf.getFloat(off + 24);
        float r1c3 = buf.getFloat(off + 28);

        float r2c0 = buf.getFloat(off + 32);
        float r2c1 = buf.getFloat(off + 36);
        float r2c2 = buf.getFloat(off + 40);
        float r2c3 = buf.getFloat(off + 44);

        return new Matrix4f(
                r0c0, r1c0, r2c0, 0.0f,
                r0c1, r1c1, r2c1, 0.0f,
                r0c2, r1c2, r2c2, 0.0f,
                r0c3, r1c3, r2c3, 1.0f
        );
    }

    private static String readFixedString(byte[] bytes, int offset, int maxLen) {
        int end = offset;
        int limit = Math.min(bytes.length, offset + maxLen);
        while (end < limit && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, offset, Math.max(0, end - offset), StandardCharsets.UTF_8);
    }

    private static String readRelativeCString(byte[] bytes, ByteBuffer buf, int baseOffset, int ptrOffset) {
        if (ptrOffset < 0 || ptrOffset + 4 > bytes.length) {
            return "";
        }
        int rel = buf.getInt(ptrOffset);
        if (rel == 0) {
            return "";
        }
        return readCStringAt(bytes, baseOffset + rel);
    }

    private static String readCStringAt(byte[] bytes, int offset) {
        if (offset < 0 || offset >= bytes.length) {
            return "";
        }
        int end = offset;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, offset, end - offset, StandardCharsets.UTF_8);
    }
}
