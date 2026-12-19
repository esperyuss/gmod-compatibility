package com.gmodmodels.source;

import com.gmodmodels.animation.ValveBipedMapper;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.physics.ModelPhysicsAnalyzer;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBodyPart;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceBoneKeyframe;
import com.gmodmodels.source.model.SourceEyeballProjection;
import com.gmodmodels.source.model.SourceFlex;
import com.gmodmodels.source.model.SourceFlexVertAnim;
import com.gmodmodels.source.model.SourceMaterial;
import com.gmodmodels.source.model.SourceMesh;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.model.SourceSubModel;
import com.gmodmodels.source.model.SourceTextureData;
import com.gmodmodels.source.vfs.SourceVfs;
import com.gmodmodels.source.vmt.VmtParser;
import com.gmodmodels.source.vtf.SourceStockTextures;
import com.gmodmodels.source.vtf.VtfParser;
import com.gmodmodels.source.vvd.VvdParser;
import com.gmodmodels.source.vtx.VtxParser;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Discovers, loads, assembles, and caches {@link LoadedSourceModel} instances from {@link SourceVfs}.
 *
 * <h2>Coordinate-Space Invariant</h2>
 * <p>All skeletal bind data ({@link SourceBone#restPos()}, {@link SourceBone#restQuat()},
 * {@link SourceBone#poseToBone()}), mesh geometry ({@link SourceMesh#positions()},
 * {@link SourceMesh#normals()}, {@link SourceMesh#tangents()}), facial morph deltas
 * ({@link SourceFlexVertAnim}), attachment transforms, and sequence keyframes
 * ({@link SourceBoneKeyframe}) are preserved in <b>consistent Source-space</b> (Z-up) so that at
 * bind pose {@code worldBone[i] * poseToBone[i] == I} holds identically.
 *
 * <p>The animation engine ({@code SkeletonSolver}) applies the Source Z-up to Minecraft Y-up basis
 * conversion ({@code rotateX(-90 deg) * rotateY(rootYawOffsetDeg) * scale(recommendedScale * config.scale)})
 * at root bones, transforming skinned geometry and attachments cleanly into Minecraft space.
 * Metadata bounds ({@link LoadedSourceModel#eyePosition()}, {@code hullMin}, {@code hullMax}) are
 * pre-converted into Minecraft space at {@code recommendedScale}.
 */
public final class SourceModelManager implements ISourceModelManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(SourceModelManager.class);
    private static final int MAX_INCLUDE_DEPTH = 4;

    private final SourceVfs vfs;
    private final Map<String, LoadedSourceModel> modelCache = new ConcurrentHashMap<>();
    private final Map<String, SourceModelMetadata> metadataCache = new ConcurrentHashMap<>();
    private final Map<String, Optional<WeaponLuaHints>> luaHintsCache = new ConcurrentHashMap<>();
    private final Map<String, WeaponAnimationMap> weaponAnimMapCache = new ConcurrentHashMap<>();
    private final Set<String> failedModelIds = ConcurrentHashMap.newKeySet();
    private final Map<String, SourceTextureData> textureCache = new ConcurrentHashMap<>();
    private final Object loadLock = new Object();
    private volatile String lastDirectoryFingerprint;

    public SourceModelManager() {
        this(new SourceVfs());
    }

    public SourceModelManager(SourceVfs vfs) {
        this.vfs = vfs;
        this.lastDirectoryFingerprint = vfs.computeModelsDirectoryFingerprint();
        if (!EmoteCatalog.getInstance().hasActiveVfs()) {
            EmoteCatalog.getInstance().reload(vfs);
        }
        if (!NextbotCatalog.getInstance().hasActiveVfs()) {
            NextbotCatalog.getInstance().reload(vfs);
        }
    }

    @Override
    public void reloadAll() {
        synchronized (loadLock) {
            modelCache.clear();
            metadataCache.clear();
            luaHintsCache.clear();
            weaponAnimMapCache.clear();
            failedModelIds.clear();
            textureCache.clear();
            ModelPhysicsAnalyzer.clearCache();
            vfs.rescan();
            EmoteCatalog.getInstance().reload(vfs);
            NextbotCatalog.getInstance().reload(vfs);
            this.lastDirectoryFingerprint = vfs.computeModelsDirectoryFingerprint();
        }
    }

    @Override
    public boolean reloadIfDirectoryChanged() {
        String current = vfs.computeModelsDirectoryFingerprint();
        if (current.equals(lastDirectoryFingerprint)) {
            return false;
        }
        synchronized (loadLock) {
            String recheck = vfs.computeModelsDirectoryFingerprint();
            if (recheck.equals(lastDirectoryFingerprint)) {
                return false;
            }
            reloadAll();
            return true;
        }
    }

    @Override
    public List<SourceModelDescriptor> listModels() {
        return vfs.listModels();
    }

    @Override
    public @Nullable LoadedSourceModel getOrLoad(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        SourceVfs.ModelEntry entry = vfs.findModel(modelId);
        if (entry == null) {
            return null;
        }
        String canonicalId = entry.descriptor().modelId();
        LoadedSourceModel cached = modelCache.get(canonicalId);
        if (cached != null) {
            return cached;
        }
        if (failedModelIds.contains(canonicalId)) {
            return null;
        }

        synchronized (loadLock) {
            cached = modelCache.get(canonicalId);
            if (cached != null) {
                return cached;
            }
            if (failedModelIds.contains(canonicalId)) {
                return null;
            }
            try {
                LoadedSourceModel loaded = loadModel(entry);
                modelCache.put(canonicalId, loaded);
                return loaded;
            } catch (Exception e) {
                LOGGER.warn("Failed loading Source model '{}' ({}): {}", canonicalId, entry.mdlVirtualPath(), e.getMessage());
                failedModelIds.add(canonicalId);
                return null;
            }
        }
    }

    @Override
    public Path getModelsDirectory() {
        return vfs.getModelsDirectory();
    }

    @Override
    public @Nullable SourceModelMetadata getMetadata(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        SourceVfs.ModelEntry entry = vfs.findModel(modelId);
        if (entry == null) {
            return null;
        }
        String canonicalId = entry.descriptor().modelId();
        SourceModelMetadata cached = metadataCache.get(canonicalId);
        if (cached != null) {
            return cached;
        }
        getOrLoad(canonicalId);
        return metadataCache.get(canonicalId);
    }

    @Override
    public @Nullable WeaponLuaHints getWeaponLuaHints(String modelId) {
        return getWeaponLuaHints(modelId, null);
    }

    @Override
    public @Nullable WeaponLuaHints getWeaponLuaHints(String modelId, @Nullable String worldModelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        SourceVfs.ModelEntry entry = vfs.findModel(modelId);
        if (entry == null) {
            return null;
        }
        String canonicalVm = entry.descriptor().modelId();
        String canonicalWm = "";
        if (worldModelId != null && !worldModelId.isBlank()) {
            SourceVfs.ModelEntry wmEntry = vfs.findModel(worldModelId);
            if (wmEntry != null) {
                canonicalWm = wmEntry.descriptor().modelId();
            } else {
                canonicalWm = worldModelId.trim();
            }
            if (canonicalWm.equalsIgnoreCase(canonicalVm)) {
                canonicalWm = "";
            }
        }

        final String vmKey = canonicalVm;
        final String wmKey = canonicalWm;
        String cacheKey = wmKey.isEmpty() ? vmKey : (vmKey + "||" + wmKey);
        Optional<WeaponLuaHints> cached = luaHintsCache.computeIfAbsent(
                cacheKey,
                k -> Optional.ofNullable(WeaponLuaHints.discoverForWeapon(vfs, vmKey, wmKey.isEmpty() ? null : wmKey))
        );
        return cached.orElse(null);
    }

    @Override
    public @Nullable WeaponAnimationMap getWeaponAnimationMap(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        SourceVfs.ModelEntry entry = vfs.findModel(modelId);
        if (entry == null) {
            return null;
        }
        String canonicalId = entry.descriptor().modelId();
        WeaponAnimationMap cached = weaponAnimMapCache.get(canonicalId);
        if (cached != null) {
            return cached;
        }
        LoadedSourceModel loaded = getOrLoad(canonicalId);
        if (loaded == null) {
            return null;
        }
        SourceModelMetadata meta = metadataCache.get(canonicalId);
        WeaponAnimationMap computed = WeaponAnimationMap.analyze(loaded, meta);
        weaponAnimMapCache.put(canonicalId, computed);
        return computed;
    }

    @Override
    public SourceVfs getVfs() {
        return vfs;
    }

    @Override
    public byte @Nullable [] readAssetBytes(String modelId, String virtualPath) {
        if (virtualPath == null || virtualPath.isBlank()) {
            return null;
        }
        return vfs.readBytesInSameMount(modelId, virtualPath);
    }

    @Override
    public List<String> listMountPaths(String modelId, String suffix) {
        return vfs.listPathsInSameMount(modelId, suffix);
    }

    private LoadedSourceModel loadModel(SourceVfs.ModelEntry entry) throws IOException {
        SourceVfs.Mount mount = entry.primaryMount();
        String mdlPath = entry.mdlVirtualPath();
        byte[] mdlBytes = vfs.readBytes(mdlPath, mount);
        if (mdlBytes == null) {
            throw new IOException("Missing MDL file: " + mdlPath);
        }
        MdlParser.ParsedMdl mdl = MdlParser.parse(mdlBytes);

        String basePath = mdlPath.substring(0, mdlPath.length() - 4);
        byte[] vvdBytes = vfs.readBytes(basePath + ".vvd", mount);
        if (vvdBytes == null) {
            throw new IOException("Missing VVD file for " + mdlPath);
        }
        VvdParser.VvdData vvd = VvdParser.parse(vvdBytes);

        VtxParser.VtxData vtx = null;
        for (String ext : new String[]{".dx90.vtx", ".dx80.vtx", ".vtx"}) {
            byte[] vtxBytes = vfs.readBytes(basePath + ext, mount);
            if (vtxBytes != null) {
                vtx = VtxParser.parse(vtxBytes, mdl.version());
                break;
            }
        }

        List<SourceBodyPart> bodyParts = assembleBodyParts(mdl, vvd, vtx);
        List<String> distinctFlexNames = collectFlexNames(mdl, bodyParts);
        List<SourceMaterial> materials = resolveMaterials(mdl, mdlPath, mount);
        Map<String, SourceSequenceMeta> seqMetaByLower = new LinkedHashMap<>();
        List<SourceSequence> sequences = resolveSequencesWithIncludes(mdl, mount, seqMetaByLower);

        Vector3f rawHullMin = new Vector3f(mdl.hullMin());
        Vector3f rawHullMax = new Vector3f(mdl.hullMax());
        if (rawHullMax.x - rawHullMin.x < 1.0e-2f
                || rawHullMax.y - rawHullMin.y < 1.0e-2f
                || rawHullMax.z - rawHullMin.z < 1.0e-2f) {
            Vector3f[] derivedHull = computeSourceMeshBounds(bodyParts);
            if (derivedHull != null) {
                rawHullMin.set(derivedHull[0]);
                rawHullMax.set(derivedHull[1]);
            }
        }

        float recommendedScale = computeRecommendedScale(mdl, rawHullMin, rawHullMax);
        float rootYawOffsetDeg = detectRootYawOffsetDeg(mdl.bones());

        Matrix4f basis = new Matrix4f()
                .rotateY((float) Math.toRadians(rootYawOffsetDeg))
                .rotateX((float) (-Math.PI / 2.0))
                .scale(recommendedScale);

        SourceModelMetadata enrichedMeta = mdl.metadata().withVirtualPathAndBounds(
                mdlPath,
                rawHullMin,
                rawHullMax,
                List.copyOf(seqMetaByLower.values())
        );
        metadataCache.put(entry.descriptor().modelId(), enrichedMeta);

        Vector3f mcEye = basis.transformPosition(new Vector3f(mdl.eyePosition()));
        Vector3f[] mcHull = transformAabb(basis, rawHullMin, rawHullMax);
        if (mdl.eyePosition().lengthSquared() < 1.0f || mcEye.y < 0.25f) {
            List<Vector3f> sourceWorldPos = computeSourceWorldBonePositions(mdl.bones());
            Vector3f headPos = findBonePos(mdl.bones(), sourceWorldPos, "head1", "head");
            Vector3f derivedEye = headPos != null
                    ? basis.transformPosition(new Vector3f(headPos)).add(0.0f, 0.08f, 0.0f)
                    : null;
            if (derivedEye != null && Float.isFinite(derivedEye.y) && derivedEye.y >= 0.25f) {
                mcEye = derivedEye;
            } else {
                mcEye = new Vector3f(0.0f, Math.max(0.5f, mcHull[1].y * 0.88f), 0.0f);
            }
        }

        return new LoadedSourceModel(
                entry.descriptor().modelId(),
                entry.descriptor().displayName(),
                mdl.bones(),
                bodyParts,
                materials,
                mdl.skinFamilies(),
                mdl.attachments(),
                sequences,
                distinctFlexNames,
                recommendedScale,
                rootYawOffsetDeg,
                mcEye,
                mcHull[0],
                mcHull[1]
        );
    }

    private static List<SourceBodyPart> assembleBodyParts(
            MdlParser.ParsedMdl mdl,
            VvdParser.VvdData vvd,
            @Nullable VtxParser.VtxData vtx
    ) {
        List<SourceBodyPart> result = new ArrayList<>(mdl.bodyParts().size());
        for (int bpIdx = 0; bpIdx < mdl.bodyParts().size(); bpIdx++) {
            MdlParser.MdlBodyPart mdlBp = mdl.bodyParts().get(bpIdx);
            VtxParser.VtxBodyPartData vtxBp = (vtx != null && bpIdx < vtx.bodyParts().size())
                    ? vtx.bodyParts().get(bpIdx)
                    : null;

            List<SourceSubModel> subModels = new ArrayList<>(mdlBp.models().size());
            for (int mIdx = 0; mIdx < mdlBp.models().size(); mIdx++) {
                MdlParser.MdlModel mdlModel = mdlBp.models().get(mIdx);
                VtxParser.VtxModelData vtxModel = (vtxBp != null && mIdx < vtxBp.models().size())
                        ? vtxBp.models().get(mIdx)
                        : null;

                List<SourceMesh> meshes = new ArrayList<>(mdlModel.meshes().size());
                for (int meshIdx = 0; meshIdx < mdlModel.meshes().size(); meshIdx++) {
                    MdlParser.MdlMesh mdlMesh = mdlModel.meshes().get(meshIdx);
                    VtxParser.VtxMeshTopology vtxMesh = (vtxModel != null && meshIdx < vtxModel.meshes().size())
                            ? vtxModel.meshes().get(meshIdx)
                            : null;

                    if (vtxMesh == null || vtxMesh.indices().length == 0 || vtxMesh.origMeshVertIds().length == 0) {
                        continue;
                    }

                    int globalVertBase = mdlModel.vertexBaseIndex() + mdlMesh.vertexOffset();
                    int[] origIds = vtxMesh.origMeshVertIds();
                    int vertCount = origIds.length;

                    float[] positions = new float[vertCount * 3];
                    float[] normals = new float[vertCount * 3];
                    float[] tangents = new float[vertCount * 4];
                    float[] uvs = new float[vertCount * 2];
                    int[] boneIds = new int[vertCount * 4];
                    float[] boneWeights = new float[vertCount * 4];

                    for (int v = 0; v < vertCount; v++) {
                        int vvdIdx = globalVertBase + origIds[v];
                        if (vvdIdx < 0 || vvdIdx >= vvd.vertexCount()) {
                            continue;
                        }
                        System.arraycopy(vvd.positions(), vvdIdx * 3, positions, v * 3, 3);
                        System.arraycopy(vvd.normals(), vvdIdx * 3, normals, v * 3, 3);
                        System.arraycopy(vvd.tangents(), vvdIdx * 4, tangents, v * 4, 4);
                        System.arraycopy(vvd.uvs(), vvdIdx * 2, uvs, v * 2, 2);
                        System.arraycopy(vvd.boneIds(), vvdIdx * 4, boneIds, v * 4, 4);
                        System.arraycopy(vvd.boneWeights(), vvdIdx * 4, boneWeights, v * 4, 4);
                    }

                    // Remap flex vertex indices to compact [0, vertCount) mesh-local indices
                    Map<Integer, Integer> origToCompact = vtxMesh.origToCompact();
                    List<SourceFlex> remappedFlexes = new ArrayList<>(mdlMesh.flexes().size());
                    for (MdlParser.MdlFlex mFlex : mdlMesh.flexes()) {
                        List<SourceFlexVertAnim> anims = new ArrayList<>(mFlex.vertAnims().size());
                        for (MdlParser.MdlVertAnim va : mFlex.vertAnims()) {
                            Integer compactIdx = origToCompact.get(va.origMeshVertId());
                            if (compactIdx != null && compactIdx >= 0 && compactIdx < vertCount) {
                                anims.add(new SourceFlexVertAnim(
                                        compactIdx,
                                        va.dx(), va.dy(), va.dz(),
                                        va.ndx(), va.ndy(), va.ndz(),
                                        va.wrinkleDelta()
                                ));
                            }
                        }
                        if (!anims.isEmpty()) {
                            remappedFlexes.add(new SourceFlex(mFlex.name(), anims));
                        }
                    }

                    SourceEyeballProjection eyeballProjection = resolveEyeballProjection(
                            mdl.bones(),
                            mdlModel.eyeballs(),
                            mdlMesh,
                            positions
                    );

                    meshes.add(new SourceMesh(
                            mdlMesh.materialIndex(),
                            positions,
                            normals,
                            tangents,
                            uvs,
                            boneIds,
                            boneWeights,
                            vtxMesh.indices(),
                            remappedFlexes,
                            eyeballProjection
                    ));
                }
                subModels.add(new SourceSubModel(mdlModel.name(), meshes));
            }
            result.add(new SourceBodyPart(mdlBp.name(), mdlBp.base(), subModels));
        }
        return result;
    }

    private static @Nullable SourceEyeballProjection resolveEyeballProjection(
            List<SourceBone> bones,
            List<MdlParser.MdlEyeball> eyeballs,
            MdlParser.MdlMesh mdlMesh,
            float[] bindPositions
    ) {
        if (mdlMesh.materialType() != MdlParser.STUDIO_MESH_MATERIALTYPE_EYEBALL) {
            return null;
        }
        int eyeIdx = mdlMesh.materialParam();
        if (eyeIdx < 0 || eyeIdx >= eyeballs.size()) {
            return null;
        }
        MdlParser.MdlEyeball eb = eyeballs.get(eyeIdx);
        Matrix4f boneToModel = computeBoneToModelMatrix(bones, eb.bone());
        if (boneToModel == null) {
            return null;
        }
        return SourceEyeballProjection.fromBoneLocal(
                boneToModel,
                eb.origin(),
                eb.zOffset(),
                eb.up(),
                eb.forward(),
                eb.irisScale(),
                bindPositions
        );
    }

    private static @Nullable Matrix4f computeBoneToModelMatrix(List<SourceBone> bones, int boneIndex) {
        if (boneIndex < 0 || boneIndex >= bones.size()) {
            return null;
        }
        Matrix4f poseToBone = bones.get(boneIndex).poseToBone();
        if (poseToBone != null && Math.abs(poseToBone.determinant3x3()) > 1.0e-8f) {
            return new Matrix4f(poseToBone).invert();
        }
        List<Integer> chain = new ArrayList<>();
        int cur = boneIndex;
        int guard = bones.size() + 1;
        while (cur >= 0 && cur < bones.size() && guard-- > 0) {
            chain.add(cur);
            cur = bones.get(cur).parentIndex();
        }
        Matrix4f world = new Matrix4f();
        for (int i = chain.size() - 1; i >= 0; i--) {
            SourceBone b = bones.get(chain.get(i));
            world.translate(b.restPos()).rotate(b.restQuat());
        }
        return world;
    }

    private static List<String> collectFlexNames(MdlParser.ParsedMdl mdl, List<SourceBodyPart> bodyParts) {
        Set<String> names = new LinkedHashSet<>();
        for (SourceBodyPart bp : bodyParts) {
            for (SourceSubModel sub : bp.subModels()) {
                for (SourceMesh mesh : sub.meshes()) {
                    for (SourceFlex flex : mesh.flexes()) {
                        if (!flex.name().isBlank()) {
                            names.add(flex.name());
                        }
                    }
                }
            }
        }
        if (names.isEmpty()) {
            for (String desc : mdl.flexDescNames()) {
                if (!desc.isBlank()) {
                    names.add(desc);
                }
            }
        }
        return List.copyOf(names);
    }

    private List<SourceMaterial> resolveMaterials(
            MdlParser.ParsedMdl mdl,
            String mdlPath,
            SourceVfs.Mount mount
    ) {
        List<String> searchDirs = new ArrayList<>(mdl.textureDirs());
        int lastSlash = mdlPath.lastIndexOf('/');
        if (lastSlash > 0) {
            searchDirs.add(mdlPath.substring(0, lastSlash + 1));
        }
        searchDirs.add("");

        VmtParser.VmtTextResolver vmtResolver = VmtParser.vfsVmtResolver(vfs, mount);
        VmtParser.TextureResolver texResolver = rawTexPath -> loadVtfTexture(rawTexPath, mount);

        List<SourceMaterial> materials = new ArrayList<>(mdl.textureNames().size());
        for (String texName : mdl.textureNames()) {
            String cleanName = SourceVfs.normalize(texName);
            String vmtText = null;
            String resolvedName = cleanName;

            if (!cleanName.isEmpty()) {
                for (String dir : searchDirs) {
                    String cleanDir = SourceVfs.normalize(dir);
                    if (!cleanDir.isEmpty() && !cleanDir.endsWith("/")) {
                        cleanDir += "/";
                    }
                    String candidate = VmtParser.normalizeMaterialPath(cleanDir + cleanName, ".vmt");
                    byte[] vmtBytes = vfs.readBytes(candidate, mount);
                    if (vmtBytes != null) {
                        vmtText = new String(vmtBytes, StandardCharsets.UTF_8);
                        resolvedName = candidate;
                        break;
                    }
                }
                if (vmtText == null) {
                    String directCandidate = VmtParser.normalizeMaterialPath(cleanName, ".vmt");
                    byte[] vmtBytes = vfs.readBytes(directCandidate, mount);
                    if (vmtBytes != null) {
                        vmtText = new String(vmtBytes, StandardCharsets.UTF_8);
                        resolvedName = directCandidate;
                    }
                }
            }

            if (vmtText != null) {
                materials.add(VmtParser.parseMaterial(resolvedName, vmtText, vmtResolver, texResolver));
            } else {
                SourceTextureData fallbackTex = null;
                if (!cleanName.isEmpty()) {
                    for (String dir : searchDirs) {
                        String cleanDir = SourceVfs.normalize(dir);
                        if (!cleanDir.isEmpty() && !cleanDir.endsWith("/")) {
                            cleanDir += "/";
                        }
                        fallbackTex = loadVtfTexture(cleanDir + cleanName, mount);
                        if (fallbackTex != null) {
                            break;
                        }
                    }
                    if (fallbackTex == null) {
                        fallbackTex = loadVtfTexture(cleanName, mount);
                    }
                }
                SourceMaterial.Builder fallbackBuilder = SourceMaterial.builder(cleanName);
                if (fallbackTex != null) {
                    fallbackBuilder.baseTexture(fallbackTex);
                    if (SourceStockTextures.isTransparentStock(fallbackTex)) {
                        fallbackBuilder.noDraw(true);
                    }
                }
                materials.add(fallbackBuilder.build());
            }
        }
        return materials;
    }

    private @Nullable SourceTextureData loadVtfTexture(String rawTexPath, SourceVfs.Mount mount) {
        String normPath = VmtParser.normalizeMaterialPath(rawTexPath, ".vtf");
        String cacheKey = mount.label() + "::" + normPath;
        SourceTextureData cached = textureCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        byte[] vtfBytes = vfs.readBytes(normPath, mount);
        if (vtfBytes == null) {
            SourceTextureData stock = SourceStockTextures.resolve(normPath);
            if (stock != null) {
                textureCache.put(cacheKey, stock);
            }
            return stock;
        }
        try {
            SourceTextureData decoded = VtfParser.parse(normPath, vtfBytes);
            textureCache.put(cacheKey, decoded);
            return decoded;
        } catch (IOException e) {
            LOGGER.warn("Failed decoding VTF '{}': {}", normPath, e.getMessage());
            return null;
        }
    }

    private List<SourceSequence> resolveSequencesWithIncludes(
            MdlParser.ParsedMdl rootMdl,
            SourceVfs.Mount mount,
            Map<String, SourceSequenceMeta> outMetaByLower
    ) {
        Map<String, SourceSequence> byName = new LinkedHashMap<>();
        for (SourceSequence seq : rootMdl.sequences()) {
            if (!seq.name().isBlank()) {
                byName.putIfAbsent(seq.name().toLowerCase(Locale.ROOT), seq);
            }
        }
        for (SourceSequenceMeta sm : rootMdl.metadata().sequences()) {
            if (!sm.name().isBlank()) {
                outMetaByLower.putIfAbsent(sm.name().toLowerCase(Locale.ROOT), sm);
            }
        }

        if (!rootMdl.includeModels().isEmpty()) {
            Map<String, Integer> targetBoneIndexByName = new HashMap<>(rootMdl.bones().size());
            for (SourceBone bone : rootMdl.bones()) {
                targetBoneIndexByName.putIfAbsent(bone.name().toLowerCase(Locale.ROOT), bone.index());
            }
            Set<String> visited = new HashSet<>();
            collectIncludedSequences(rootMdl.includeModels(), targetBoneIndexByName, mount, byName, outMetaByLower, visited, 0);
        }

        return List.copyOf(byName.values());
    }

    private void collectIncludedSequences(
            List<String> includePaths,
            Map<String, Integer> targetBoneIndexByName,
            SourceVfs.Mount mount,
            Map<String, SourceSequence> outByName,
            Map<String, SourceSequenceMeta> outMetaByLower,
            Set<String> visited,
            int depth
    ) {
        if (depth >= MAX_INCLUDE_DEPTH) {
            return;
        }
        for (String inc : includePaths) {
            String norm = SourceVfs.normalize(inc);
            if (norm.isEmpty()) {
                continue;
            }
            if (!norm.startsWith("models/")) {
                if (vfs.exists("models/" + norm, mount)) {
                    norm = "models/" + norm;
                }
            }
            if (!visited.add(norm)) {
                continue;
            }
            byte[] bytes = vfs.readBytes(norm, mount);
            if (bytes == null) {
                continue;
            }
            try {
                MdlParser.ParsedMdl incMdl = MdlParser.parse(bytes);
                Map<Integer, Integer> boneRemap = new HashMap<>(incMdl.bones().size());
                for (SourceBone b : incMdl.bones()) {
                    Integer targetIdx = targetBoneIndexByName.get(b.name().toLowerCase(Locale.ROOT));
                    if (targetIdx != null) {
                        boneRemap.put(b.index(), targetIdx);
                    }
                }
                for (SourceSequence seq : incMdl.sequences()) {
                    if (seq.name().isBlank()) {
                        continue;
                    }
                    String key = seq.name().toLowerCase(Locale.ROOT);
                    if (!outByName.containsKey(key)) {
                        outByName.put(key, retargetSequence(seq, boneRemap));
                    }
                }
                for (SourceSequenceMeta sm : incMdl.metadata().sequences()) {
                    if (!sm.name().isBlank()) {
                        outMetaByLower.putIfAbsent(sm.name().toLowerCase(Locale.ROOT), sm);
                    }
                }
                if (!incMdl.includeModels().isEmpty()) {
                    collectIncludedSequences(incMdl.includeModels(), targetBoneIndexByName, mount, outByName, outMetaByLower, visited, depth + 1);
                }
            } catch (IOException e) {
                LOGGER.debug("Skipping unreadable $includemodel '{}': {}", norm, e.getMessage());
            }
        }
    }

    private static SourceSequence retargetSequence(SourceSequence seq, Map<Integer, Integer> boneRemap) {
        if (boneRemap.isEmpty()) {
            return seq;
        }
        List<SourceBoneKeyframe> retargetedFrames = new ArrayList<>(seq.frames().size());
        for (SourceBoneKeyframe kf : seq.frames()) {
            Map<Integer, Vector3f> newPos = new HashMap<>(kf.positions().size());
            for (Map.Entry<Integer, Vector3f> e : kf.positions().entrySet()) {
                Integer mapped = boneRemap.get(e.getKey());
                if (mapped != null) {
                    newPos.put(mapped, e.getValue());
                }
            }
            Map<Integer, Quaternionf> newRot = new HashMap<>(kf.rotations().size());
            for (Map.Entry<Integer, Quaternionf> e : kf.rotations().entrySet()) {
                Integer mapped = boneRemap.get(e.getKey());
                if (mapped != null) {
                    newRot.put(mapped, e.getValue());
                }
            }
            retargetedFrames.add(new SourceBoneKeyframe(newPos, newRot));
        }
        return new SourceSequence(seq.name(), seq.fps(), seq.flags(), retargetedFrames);
    }

    public static float computeRecommendedScale(MdlParser.ParsedMdl mdl) {
        return computeRecommendedScale(mdl, mdl.hullMin(), mdl.hullMax());
    }

    private static float computeRecommendedScale(MdlParser.ParsedMdl mdl, Vector3f hullMin, Vector3f hullMax) {
        ValveBipedMapper.MappedSkeleton rig = ValveBipedMapper.mapSkeleton(mdl.bones());
        boolean isHumanoid = rig.mappedCount() >= 6
                && rig.has(ValveBipedMapper.ValveBipedBone.PELVIS)
                && (rig.has(ValveBipedMapper.ValveBipedBone.HEAD)
                || rig.has(ValveBipedMapper.ValveBipedBone.SPINE)
                || rig.has(ValveBipedMapper.ValveBipedBone.SPINE2));

        if (!isHumanoid) {
            float dx = Math.max(0.0f, hullMax.x - hullMin.x);
            float dy = Math.max(0.0f, hullMax.y - hullMin.y);
            float dz = Math.max(0.0f, hullMax.z - hullMin.z);
            float maxSpan = Math.max(dx, Math.max(dy, dz));
            float baseScale = 0.025f;
            if (Float.isFinite(maxSpan) && maxSpan >= 1.0f) {
                float worldSpan = maxSpan * baseScale;
                if (worldSpan < 0.35f) {
                    return Math.max(0.001f, Math.min(2.0f, 0.35f / maxSpan));
                }
                if (worldSpan > 3.2f) {
                    return Math.max(0.001f, Math.min(2.0f, 3.2f / maxSpan));
                }
            }
            return baseScale;
        }

        float height = hullMax.z - hullMin.z;
        if (!Float.isFinite(height) || height < 2.0f) {
            List<Vector3f> worldPos = computeSourceWorldBonePositions(mdl.bones());
            float minZ = Float.POSITIVE_INFINITY;
            float maxZ = Float.NEGATIVE_INFINITY;
            for (Vector3f p : worldPos) {
                minZ = Math.min(minZ, p.z);
                maxZ = Math.max(maxZ, p.z);
            }
            if (Float.isFinite(minZ) && Float.isFinite(maxZ) && maxZ - minZ >= 2.0f) {
                height = maxZ - minZ;
            }
        }
        if (!Float.isFinite(height) || height < 1.0f) {
            return 0.025f;
        }
        float scale = 1.80f / height;
        return Math.max(0.001f, Math.min(2.0f, scale));
    }

    public static float detectRootYawOffsetDeg(List<SourceBone> bones) {
        if (bones.isEmpty()) {
            return -90.0f;
        }
        List<Vector3f> worldPos = computeSourceWorldBonePositions(bones);
        Vector3f left = findBonePos(bones, worldPos,
                "l_thigh", "bip_hip_l", "leftupleg",
                "l_upperarm", "bip_upperarm_l", "leftarm",
                "l_foot", "bip_foot_l", "leftfoot");
        Vector3f right = findBonePos(bones, worldPos,
                "r_thigh", "bip_hip_r", "rightupleg",
                "r_upperarm", "bip_upperarm_r", "rightarm",
                "r_foot", "bip_foot_r", "rightfoot");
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
        // Source Z-up right-handed: forward = left x up = (ly, -lx, 0)
        float fx = ly;
        float fy = -lx;
        // After rotateX(-90 deg), (fx, fy, 0) maps to (fx, 0, -fy) in Minecraft space.
        // We rotate around Y by yaw so (fx, 0, -fy) aligns with Minecraft +Z (0, 0, 1).
        double yawRad = Math.atan2(-fx, -fy);
        return (float) Math.toDegrees(yawRad);
    }

    private static List<Vector3f> computeSourceWorldBonePositions(List<SourceBone> bones) {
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

    private static @Nullable Vector3f findBonePos(List<SourceBone> bones, List<Vector3f> worldPos, String... suffixes) {
        for (String suffix : suffixes) {
            for (int i = 0; i < bones.size(); i++) {
                String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
                if (lower.endsWith(suffix)) {
                    return worldPos.get(i);
                }
            }
            for (int i = 0; i < bones.size(); i++) {
                String lower = bones.get(i).name().toLowerCase(Locale.ROOT);
                if (lower.contains(suffix)) {
                    return worldPos.get(i);
                }
            }
        }
        return null;
    }

    private static Vector3f[] transformAabb(Matrix4f basis, Vector3f min, Vector3f max) {
        Vector3f outMin = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        Vector3f outMax = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        Vector3f corner = new Vector3f();
        for (int mask = 0; mask < 8; mask++) {
            corner.set(
                    (mask & 1) == 0 ? min.x : max.x,
                    (mask & 2) == 0 ? min.y : max.y,
                    (mask & 4) == 0 ? min.z : max.z
            );
            basis.transformPosition(corner);
            outMin.min(corner);
            outMax.max(corner);
        }
        return new Vector3f[]{outMin, outMax};
    }

    private static Vector3f @Nullable [] computeSourceMeshBounds(List<SourceBodyPart> bodyParts) {
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        Vector3f tmp = new Vector3f();
        boolean any = false;
        for (SourceBodyPart bp : bodyParts) {
            for (SourceSubModel sub : bp.subModels()) {
                for (SourceMesh mesh : sub.meshes()) {
                    float[] p = mesh.positions();
                    for (int i = 0; i + 2 < p.length; i += 3) {
                        if (Float.isFinite(p[i]) && Float.isFinite(p[i + 1]) && Float.isFinite(p[i + 2])) {
                            tmp.set(p[i], p[i + 1], p[i + 2]);
                            min.min(tmp);
                            max.max(tmp);
                            any = true;
                        }
                    }
                }
            }
        }
        return any ? new Vector3f[]{min, max} : null;
    }
}
