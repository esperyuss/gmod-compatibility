package com.gmodmodels.common.weapon;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.config.WeaponSettingsStore;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceAttachment;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic 6-layer melee-vs-ranged weapon classifier, viewmodel/worldmodel pairer,
 * Source soundscript-to-VFS resolver, and default {@link GModWeaponConfig} builder.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class WeaponClassifier {

    public record ClassificationResult(
            WeaponCategory category,
            int meleeScore,
            int rangedScore,
            List<String> reasons
    ) {
        public ClassificationResult {
            category = category != null ? category : WeaponCategory.MELEE;
            reasons = reasons != null ? List.copyOf(reasons) : List.of();
        }
    }

    private static final Set<String> MELEE_HOLD_TYPES = Set.of(
            "melee", "melee2", "knife", "crowbar", "fist", "fists", "slam", "sword", "axe"
    );
    private static final Set<String> RANGED_HOLD_TYPES = Set.of(
            "pistol", "revolver", "smg", "ar2", "rifle", "shotgun", "crossbow", "rpg", "duel", "sniper", "physgun", "magic"
    );

    private static final List<String> RANGED_ATTACHMENT_KEYS = List.of(
            "muzzle", "eject", "shell", "brass", "scope", "silencer", "suppressor", "laser", "magazine", "mag", "barrel"
    );
    private static final List<String> MELEE_ATTACHMENT_KEYS = List.of(
            "blade", "edge", "tip", "slash", "hilt", "pommel"
    );

    private static final List<String> RANGED_BONE_KEYS = List.of(
            "trigger", "slide", "bolt", "magazine", "barrel", "receiver", "chamber", "cylinder",
            "muzzle", "eject", "charging", "scope", "sight", "shell", "bullet", "clip"
    );
    private static final List<String> MELEE_BONE_KEYS = List.of(
            "blade", "hilt", "pommel", "sword", "knife", "crowbar", "axe", "katana",
            "dagger", "scythe", "spear", "hammer", "bat", "club", "machete", "handle"
    );

    private static final List<String> RANGED_SEQ_KEYS = List.of(
            "reload", "dryfire", "pump", "chamber", "iron", "ads", "shoot", "recoil", "silencer", "bolt"
    );
    private static final List<String> MELEE_SEQ_KEYS = List.of(
            "slash", "swing", "stab", "misscenter", "hitcenter", "hitkill", "backstab",
            "lunge", "block", "parry", "crowbar", "melee", "heavy"
    );

    private static final Pattern RANGED_NAME_PATTERN = Pattern.compile(
            "(^|[^a-z0-9])(pistol|rifle|smg|shotgun|sniper|revolver|gun|ak47|ak74|akm|m4a1|m4|m16|glock|deagle|usp|"
                    + "mp5|mp7|ar2|rpg|crossbow|carbine|lmg|minigun|launcher|blaster|plasma|railgun|awp|famas|aug|"
                    + "p90|mac10|ump|spas|357|scar|fiveseven|p228|galil|sg552|g3sg1|m249|scout|xm1014|tmp|bow)([^a-z0-9]|$)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MELEE_NAME_PATTERN = Pattern.compile(
            "(^|[^a-z0-9])(sword|blade|knife|crowbar|axe|katana|dagger|machete|hammer|bat|club|spear|scythe|"
                    + "wrench|pipe|shovel|melee|saber|lightsaber|fists|claws|pan|stick|cleaver|halberd|glaive|rapier|kunai)([^a-z0-9]|$)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern FIRE_SEQ_WORD = Pattern.compile("(^|[_\\-])fire($|[_\\-\\d])", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOUND_PREFIX_CHARS = Pattern.compile("^[*#^@)!<>+]+");

    private WeaponClassifier() {
    }

    /**
     * Classifies a model via {@link ISourceModelManager} using its loaded model, MDL metadata,
     * optional Lua hints, and GMA header metadata.
     */
    public static ClassificationResult classify(@Nullable ISourceModelManager manager, @Nullable String modelId) {
        if (manager == null || modelId == null || modelId.isBlank()) {
            return new ClassificationResult(WeaponCategory.MELEE, 0, 0, List.of("empty-model-default-melee"));
        }
        LoadedSourceModel model = manager.getOrLoad(modelId);
        SourceModelMetadata meta = manager.getMetadata(modelId);
        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId);
        SourceVfs vfs = manager.getVfs();
        SourceVfs.GmaHeaderInfo gmaHeader = vfs != null ? vfs.getGmaHeaderForPath(modelId) : null;
        return classify(model, meta, hints, gmaHeader);
    }

    /**
     * Deterministic 6-layer weighted classifier (tie resolves to {@link WeaponCategory#MELEE}).
     */
    public static ClassificationResult classify(
            @Nullable LoadedSourceModel model,
            @Nullable SourceModelMetadata metadata,
            @Nullable WeaponLuaHints luaHints,
            @Nullable SourceVfs.GmaHeaderInfo gmaHeader
    ) {
        int meleeScore = 0;
        int rangedScore = 0;
        List<String> reasons = new ArrayList<>();

        // Layer 1: Lua SWEP hints (highest semantic authority when present)
        if (luaHints != null && luaHints.isPresent()) {
            String holdType = luaHints.holdType();
            if (MELEE_HOLD_TYPES.contains(holdType)) {
                meleeScore += 50;
                reasons.add("lua:holdType=" + holdType + "(+50M)");
            } else if (RANGED_HOLD_TYPES.contains(holdType)) {
                rangedScore += 50;
                reasons.add("lua:holdType=" + holdType + "(+50R)");
            }

            boolean ammoNone = luaHints.primaryAmmo().isEmpty() || luaHints.primaryAmmo().equals("none");
            if (luaHints.primaryClipSize() < 0 && ammoNone) {
                meleeScore += 40;
                reasons.add("lua:noClipNoAmmo(+40M)");
            } else if (luaHints.primaryClipSize() > 0 || !ammoNone) {
                rangedScore += 45;
                reasons.add("lua:clipOrAmmo(+45R)");
            }

            if (luaHints.hitDistance() > 0.0f) {
                meleeScore += 20;
                reasons.add("lua:hitDistance(+20M)");
            }
            if (luaHints.usesMeleeDamageType()) {
                meleeScore += 25;
                reasons.add("lua:meleeDmgType(+25M)");
            }
            if (luaHints.usesTraceHull()) {
                meleeScore += 15;
                reasons.add("lua:traceHull(+15M)");
            }
            boolean meleeFireBulletsTrap = luaHints.usesMeleeDamageType()
                    || luaHints.hitDistance() > 0.0f
                    || (luaHints.primaryClipSize() < 0 && ammoNone)
                    || luaHints.tfa().isMeleeFlag()
                    || !luaHints.tfa().meleeAttacks().isEmpty();
            if (luaHints.usesFireBullets() && !meleeFireBulletsTrap) {
                rangedScore += 25;
                reasons.add("lua:fireBullets(+25R)");
            }

            if (luaHints.tfa().isMeleeFlag() || !luaHints.tfa().meleeAttacks().isEmpty()) {
                meleeScore += 45;
                reasons.add("lua:tfaMelee(+45M)");
            } else if (luaHints.tfa().isRangedBase()) {
                rangedScore += 30;
                reasons.add("lua:tfaRangedBase(+30R)");
            }

            if (!luaHints.swepBase().isEmpty()) {
                String base = luaHints.swepBase();
                if (base.contains("melee")) {
                    meleeScore += 25;
                    reasons.add("lua:base=" + base + "(+25M)");
                } else if (base.contains("gun") || base.contains("arccw") || base.contains("arc9")
                        || base.contains("cw_base") || base.contains("tfa_gun") || base.contains("mg_base")) {
                    rangedScore += 20;
                    reasons.add("lua:base=" + base + "(+20R)");
                }
            }
        }

        // Layer 2: MDL attachments
        if (model != null && !model.attachments().isEmpty()) {
            int attRanged = 0;
            int attMelee = 0;
            for (SourceAttachment att : model.attachments()) {
                String lower = att.name().toLowerCase(Locale.ROOT);
                if (lower.equals("1") || containsAny(lower, RANGED_ATTACHMENT_KEYS)) {
                    attRanged = Math.min(45, attRanged + 30);
                }
                if (containsAny(lower, MELEE_ATTACHMENT_KEYS)) {
                    attMelee = Math.min(35, attMelee + 25);
                }
            }
            if (attRanged > 0) {
                rangedScore += attRanged;
                reasons.add("mdl:attachments(+" + attRanged + "R)");
            }
            if (attMelee > 0) {
                meleeScore += attMelee;
                reasons.add("mdl:attachments(+" + attMelee + "M)");
            }
        }

        // Layer 3: MDL sequences, activities, and animation events
        if (model != null && !model.sequences().isEmpty()) {
            int seqRanged = 0;
            int seqMelee = 0;
            boolean hasMuzzleOrShellEvent = false;
            boolean hasMeleeAct = false;
            boolean hasRangedAct = false;

            for (SourceSequence seq : model.sequences()) {
                String lower = seq.name().toLowerCase(Locale.ROOT);
                if (containsAny(lower, RANGED_SEQ_KEYS) || FIRE_SEQ_WORD.matcher(lower).find()) {
                    seqRanged = Math.min(30, seqRanged + 10);
                }
                if (containsAny(lower, MELEE_SEQ_KEYS)) {
                    seqMelee = Math.min(30, seqMelee + 10);
                }
                if (metadata != null) {
                    SourceSequenceMeta sm = metadata.findSequenceMeta(seq.name());
                    if (sm != null) {
                        String act = sm.activityName().toLowerCase(Locale.ROOT);
                        if (act.startsWith("act_vm_reload") || act.startsWith("act_vm_dryfire")
                                || act.startsWith("act_vm_recoil")) {
                            hasRangedAct = true;
                        } else if (act.startsWith("act_vm_misscenter") || act.startsWith("act_vm_hitcenter")
                                || act.startsWith("act_vm_missleft") || act.startsWith("act_vm_missright")
                                || act.startsWith("act_vm_hitleft") || act.startsWith("act_vm_hitright")
                                || act.startsWith("act_vm_hitkill") || act.startsWith("act_vm_swing")) {
                            hasMeleeAct = true;
                        }
                        for (SourceSequenceEvent ev : sm.events()) {
                            if (ev.isMuzzleFlashEvent() || ev.isShellEjectEvent()) {
                                hasMuzzleOrShellEvent = true;
                            }
                        }
                    }
                }
            }
            if (hasMuzzleOrShellEvent) {
                rangedScore += 35;
                reasons.add("mdl:muzzle/shellEvent(+35R)");
            }
            if (hasRangedAct) {
                rangedScore += 25;
                reasons.add("mdl:rangedActivity(+25R)");
            }
            if (hasMeleeAct) {
                meleeScore += 25;
                reasons.add("mdl:meleeActivity(+25M)");
            }
            if (seqRanged > 0) {
                rangedScore += seqRanged;
                reasons.add("mdl:seqNames(+" + seqRanged + "R)");
            }
            if (seqMelee > 0) {
                meleeScore += seqMelee;
                reasons.add("mdl:seqNames(+" + seqMelee + "M)");
            }
        }

        // Layer 4: MDL bone names (ignoring ValveBiped c_arms bones)
        if (model != null && !model.bones().isEmpty()) {
            int boneRanged = 0;
            int boneMelee = 0;
            for (SourceBone bone : model.bones()) {
                String lower = bone.name().toLowerCase(Locale.ROOT);
                if (lower.startsWith("valvebiped.") || lower.startsWith("bip01_") || lower.startsWith("v_weapon.bip")) {
                    continue;
                }
                if (containsAny(lower, RANGED_BONE_KEYS)) {
                    boneRanged = Math.min(35, boneRanged + 12);
                }
                if (containsAny(lower, MELEE_BONE_KEYS)) {
                    boneMelee = Math.min(35, boneMelee + 12);
                }
            }
            if (boneRanged > 0) {
                rangedScore += boneRanged;
                reasons.add("mdl:bones(+" + boneRanged + "R)");
            }
            if (boneMelee > 0) {
                meleeScore += boneMelee;
                reasons.add("mdl:bones(+" + boneMelee + "M)");
            }
        }

        // Layer 5: Model path, display name, surfaceProp, and GMA header metadata
        StringBuilder textBag = new StringBuilder();
        if (model != null) {
            textBag.append(model.modelId()).append(' ').append(model.displayName()).append(' ');
        }
        if (metadata != null) {
            textBag.append(metadata.mdlVirtualPath()).append(' ');
            String sp = metadata.surfaceProp().toLowerCase(Locale.ROOT);
            if (sp.contains("crowbar") || sp.contains("knife") || sp.contains("sword") || sp.contains("blade")) {
                meleeScore += 25;
                reasons.add("mdl:surfaceProp=" + sp + "(+25M)");
            }
        }
        if (luaHints != null && !luaHints.printName().isBlank()) {
            textBag.append(luaHints.printName()).append(' ');
        }
        if (gmaHeader != null && !gmaHeader.name().isBlank()) {
            textBag.append(gmaHeader.name()).append(' ');
        }
        String combinedText = textBag.toString();
        if (MELEE_NAME_PATTERN.matcher(combinedText).find()) {
            meleeScore += 25;
            reasons.add("name:meleeKeyword(+25M)");
        }
        if (RANGED_NAME_PATTERN.matcher(combinedText).find()) {
            rangedScore += 25;
            reasons.add("name:rangedKeyword(+25R)");
        }

        // Layer 6: Geometry / aspect-ratio tie-breaker
        Vector3f min = (metadata != null && hasNonZeroSpan(metadata.sourceHullMin(), metadata.sourceHullMax()))
                ? metadata.sourceHullMin()
                : (model != null ? model.hullMin() : null);
        Vector3f max = (metadata != null && hasNonZeroSpan(metadata.sourceHullMin(), metadata.sourceHullMax()))
                ? metadata.sourceHullMax()
                : (model != null ? model.hullMax() : null);
        if (min != null && max != null && hasNonZeroSpan(min, max)) {
            float dx = Math.abs(max.x - min.x);
            float dy = Math.abs(max.y - min.y);
            float dz = Math.abs(max.z - min.z);
            float longest = Math.max(dx, Math.max(dy, dz));
            float shortest = Math.max(1e-4f, Math.min(dx, Math.min(dy, dz)));
            float aspect = longest / shortest;
            if (aspect >= 5.5f && (model == null || model.attachments().isEmpty())) {
                meleeScore += 5;
                reasons.add("geom:thinElongated(+5M)");
            }
        }

        WeaponCategory resolved = rangedScore > meleeScore ? WeaponCategory.RANGED : WeaponCategory.MELEE;
        return new ClassificationResult(resolved, meleeScore, rangedScore, reasons);
    }

    /**
     * Pairs a viewmodel/primary model ID with its corresponding worldmodel ({@code w_*.mdl}) ID,
     * preferring Lua {@code SWEP.WorldModel} and falling back to naming conventions in the same mount.
     *
     * @return Paired worldmodel {@code modelId}, or {@code ""} if none exists.
     */
    public static String pairWorldModel(@Nullable ISourceModelManager manager, @Nullable String modelId) {
        if (manager == null || modelId == null || modelId.isBlank()) {
            return "";
        }
        SourceVfs vfs = manager.getVfs();
        if (vfs == null) {
            return "";
        }
        String selfPath = vfs.findMdlVirtualPath(modelId);
        if (isLikelyWorldModel(modelId, selfPath)) {
            return modelId;
        }

        // 1. Lua SWEP.WorldModel hint
        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId);
        if (hints != null && !hints.worldModel().isBlank()) {
            SourceVfs.ModelEntry resolved = vfs.findModel(hints.worldModel());
            if (resolved != null && !resolved.descriptor().modelId().equalsIgnoreCase(modelId)) {
                return resolved.descriptor().modelId();
            }
        }

        // 2. Naming convention within same mount (e.g. dh2_sword.mdl -> w_dh2_sword.mdl, c_pistol -> w_pistol)
        String stem = WeaponLuaHints.extractWeaponStem(selfPath != null ? selfPath : modelId);
        if (stem.isEmpty()) {
            return "";
        }
        String targetFile = "w_" + stem + ".mdl";
        for (SourceModelDescriptor desc : vfs.listModelsInSameMount(modelId)) {
            if (desc.modelId().equalsIgnoreCase(modelId)) {
                continue;
            }
            String candPath = vfs.findMdlVirtualPath(desc.modelId());
            if (candPath != null && candPath.endsWith("/" + targetFile)) {
                return desc.modelId();
            }
        }
        // Fallback: same-stem w_ anywhere in same mount
        for (SourceModelDescriptor desc : vfs.listModelsInSameMount(modelId)) {
            if (desc.modelId().equalsIgnoreCase(modelId)) {
                continue;
            }
            String candPath = vfs.findMdlVirtualPath(desc.modelId());
            if (isLikelyWorldModel(desc.modelId(), candPath)
                    && stem.equals(WeaponLuaHints.extractWeaponStem(candPath != null ? candPath : desc.modelId()))) {
                return desc.modelId();
            }
        }
        return "";
    }

    /**
     * Pairs a worldmodel ({@code w_*.mdl}) ID back to its animated viewmodel ({@code c_*}/{@code v_*}/unprefixed).
     *
     * @return Paired viewmodel {@code modelId}, or {@code ""} if none exists.
     */
    public static String pairViewModel(@Nullable ISourceModelManager manager, @Nullable String worldModelId) {
        if (manager == null || worldModelId == null || worldModelId.isBlank()) {
            return "";
        }
        SourceVfs vfs = manager.getVfs();
        if (vfs == null) {
            return "";
        }
        String selfPath = vfs.findMdlVirtualPath(worldModelId);
        if (!isLikelyWorldModel(worldModelId, selfPath)) {
            return worldModelId;
        }

        // 1. Lua SWEP.ViewModel hint
        WeaponLuaHints hints = manager.getWeaponLuaHints(worldModelId);
        if (hints != null && !hints.viewModel().isBlank()) {
            SourceVfs.ModelEntry resolved = vfs.findModel(hints.viewModel());
            if (resolved != null && !resolved.descriptor().modelId().equalsIgnoreCase(worldModelId)) {
                return resolved.descriptor().modelId();
            }
        }

        // 2. Naming convention in same mount: try c_<stem>, v_<stem>, <stem>
        String stem = WeaponLuaHints.extractWeaponStem(selfPath != null ? selfPath : worldModelId);
        if (stem.isEmpty()) {
            return "";
        }
        List<String> preferredFiles = List.of("c_" + stem + ".mdl", "v_" + stem + ".mdl", stem + ".mdl");
        List<SourceModelDescriptor> sameMount = vfs.listModelsInSameMount(worldModelId);
        for (String wantFile : preferredFiles) {
            for (SourceModelDescriptor desc : sameMount) {
                if (desc.modelId().equalsIgnoreCase(worldModelId)) {
                    continue;
                }
                String candPath = vfs.findMdlVirtualPath(desc.modelId());
                if (candPath != null && candPath.endsWith("/" + wantFile)) {
                    return desc.modelId();
                }
            }
        }
        return "";
    }

    /** A spawned figure has no item type. Check its Source asset, including SWEPs outside models/weapons. */
    public static boolean isWeaponAsset(@Nullable ISourceModelManager manager, String modelId) {
        SourceVfs vfs = manager != null ? manager.getVfs() : null;
        String path = vfs != null ? vfs.findMdlVirtualPath(modelId) : null;
        String norm = "/" + SourceVfs.normalize(path != null ? path : modelId);
        String file = norm.substring(norm.lastIndexOf('/') + 1);
        if (norm.contains("/weapons/") || norm.contains("/weapon/") || file.startsWith("weapon_")
                || file.startsWith("w_") || file.startsWith("v_") || file.startsWith("c_")) {
            return true;
        }
        if (norm.contains("/player/") || norm.contains("/players/")) {
            return false;
        }
        if (RANGED_NAME_PATTERN.matcher(file).find() || MELEE_NAME_PATTERN.matcher(file).find()) {
            return true;
        }
        WeaponLuaHints hints = manager != null ? manager.getWeaponLuaHints(modelId) : null;
        return hints != null && hints.isPresent();
    }

    public static boolean isLikelyWorldModel(@Nullable String modelId, @Nullable String mdlVirtualPath) {
        String candidate = (mdlVirtualPath != null && !mdlVirtualPath.isBlank()) ? mdlVirtualPath : modelId;
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String norm = SourceVfs.normalize(candidate);
        int slash = norm.lastIndexOf('/');
        String file = slash >= 0 ? norm.substring(slash + 1) : norm;
        return file.startsWith("w_");
    }

    /**
     * Resolves an MDL animation event's {@code options} payload (e.g. {@code "DH2_Blade.Equip"} from
     * {@code ev=5004}, or a direct {@code .wav} path) into existing VFS {@code sound/...} paths.
     */
    public static List<String> resolveSoundPaths(
            @Nullable SourceVfs vfs,
            @Nullable String modelId,
            @Nullable String eventOptions
    ) {
        if (vfs == null || eventOptions == null || eventOptions.isBlank()) {
            return List.of();
        }
        WeaponLuaHints hints = WeaponLuaHints.discoverForModel(vfs, modelId);
        return resolveSoundPathsInternal(vfs, modelId, hints, eventOptions);
    }

    public static List<String> resolveSoundPaths(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String eventOptions
    ) {
        return resolveSoundPaths(manager, modelId, null, eventOptions);
    }

    public static List<String> resolveSoundPaths(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId,
            @Nullable String eventOptions
    ) {
        if (manager == null || eventOptions == null || eventOptions.isBlank()) {
            return List.of();
        }
        SourceVfs vfs = manager.getVfs();
        if (vfs == null) {
            return List.of();
        }
        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId, worldModelId);
        return resolveSoundPathsInternal(vfs, modelId, hints, eventOptions);
    }

    private static List<String> resolveSoundPathsInternal(
            SourceVfs vfs,
            @Nullable String modelId,
            @Nullable WeaponLuaHints hints,
            String eventOptions
    ) {
        SourceVfs.Mount preferredMount = vfs.findMountForPath(modelId);
        List<String> candidates = new ArrayList<>();
        if (hints != null) {
            candidates.addAll(hints.resolveSoundScript(eventOptions));
        }
        if (candidates.isEmpty()) {
            candidates.add(eventOptions);
        }

        Set<String> resolved = new LinkedHashSet<>();
        for (String raw : candidates) {
            String cleaned = cleanSoundPath(raw);
            if (cleaned.isEmpty()) {
                continue;
            }
            if (vfs.exists(cleaned, preferredMount)) {
                resolved.add(cleaned);
            } else if (!cleaned.startsWith("sound/") && vfs.exists("sound/" + cleaned, preferredMount)) {
                resolved.add("sound/" + cleaned);
            }
        }
        return List.copyOf(resolved);
    }

    private static String cleanSoundPath(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = SOUND_PREFIX_CHARS.matcher(raw.trim()).replaceFirst("");
        String norm = SourceVfs.normalize(trimmed);
        if (norm.isEmpty()) {
            return "";
        }
        return norm.startsWith("sound/") ? norm : "sound/" + norm;
    }

    /**
     * Builds a default {@link GModWeaponConfig} for {@code modelId}, combining auto-classification,
     * viewmodel/worldmodel pairing, Lua RPM/delay hints, and persisted {@link WeaponSettingsStore} overrides.
     */
    public static GModWeaponConfig buildDefaultConfig(@Nullable ISourceModelManager manager, @Nullable String modelId) {
        return buildDefaultConfig(manager, modelId, WeaponSettingsStore.getInstance());
    }

    public static GModWeaponConfig buildDefaultConfig(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable WeaponSettingsStore store
    ) {
        if (modelId == null || modelId.isBlank()) {
            return GModWeaponConfig.DEFAULT;
        }
        String primaryModelId = modelId.trim();
        String pairedWorldId = "";
        if (manager != null) {
            SourceVfs vfs = manager.getVfs();
            String selfPath = vfs != null ? vfs.findMdlVirtualPath(primaryModelId) : null;
            if (isLikelyWorldModel(primaryModelId, selfPath)) {
                String pairedVm = pairViewModel(manager, primaryModelId);
                if (!pairedVm.isBlank()) {
                    pairedWorldId = primaryModelId;
                    primaryModelId = pairedVm;
                } else {
                    pairedWorldId = primaryModelId;
                }
            } else {
                pairedWorldId = pairWorldModel(manager, primaryModelId);
            }
        }

        LoadedSourceModel primaryModel = manager != null ? manager.getOrLoad(primaryModelId) : null;
        SourceModelMetadata primaryMeta = manager != null ? manager.getMetadata(primaryModelId) : null;
        WeaponLuaHints hints = manager != null ? manager.getWeaponLuaHints(primaryModelId, pairedWorldId) : null;
        SourceVfs vfs = manager != null ? manager.getVfs() : null;
        SourceVfs.GmaHeaderInfo gmaHeader = vfs != null ? vfs.getGmaHeaderForPath(primaryModelId) : null;
        ClassificationResult classification = classify(primaryModel, primaryMeta, hints, gmaHeader);

        float fireRateRps = GModWeaponConfig.DEFAULT_FIRE_RATE_RPS;
        int defaultSkin = 0;
        if (hints != null) {
            if (hints.primaryRpm() > 0.0f) {
                fireRateRps = GModWeaponConfig.clampFireRateRps(hints.primaryRpm() / 60.0f);
            } else if (hints.primaryDelay() > 0.0f) {
                fireRateRps = GModWeaponConfig.clampFireRateRps(1.0f / hints.primaryDelay());
            }
            if (hints.tfa().skin() > 0) {
                defaultSkin = hints.tfa().skin();
            }
        }

        GModWeaponConfig base = GModWeaponConfig.DEFAULT
                .withModelId(primaryModelId)
                .withWorldModelId(pairedWorldId)
                .withAutoCategory(classification.category())
                .withFireRateRps(fireRateRps)
                .withSkin(defaultSkin);

        return store != null ? store.applyOverrides(base) : base;
    }

    private static boolean containsAny(String haystack, List<String> needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonZeroSpan(Vector3f min, Vector3f max) {
        return Math.abs(max.x - min.x) > 1e-3f
                || Math.abs(max.y - min.y) > 1e-3f
                || Math.abs(max.z - min.z) > 1e-3f;
    }
}
