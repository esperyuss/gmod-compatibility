package com.gmodmodels.common.weapon;

import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java, server-safe TFA Base SWEP metadata parsed from Garry's Mod weapon Lua files
 * ({@code tfa_gun_base}, {@code tfa_melee_base}, {@code tfa_bash_base}, {@code tfa_knife_base},
 * {@code tfa_sword_advanced_base}, {@code tfa_shotty_base}, {@code tfa_scoped_base},
 * {@code tfa_3dscoped_base}, {@code tfa_bow_base}, {@code tfa_nade_base}, and custom subclasses).
 *
 * <p>Covers viewmodel positioning ({@code VMPos}, {@code VMAng}, {@code ViewModelFlip}),
 * bone modifications ({@code ViewModelBoneMods}), SCK/TFA attached sub-models
 * ({@code VElements} / {@code WElements}), worldmodel grip offsets ({@code SWEP.Offset}),
 * melee attack definitions ({@code Primary.Attacks} / {@code Secondary.Attacks} / custom attack tables),
 * timed sound events ({@code SWEP.EventTable}), and sequence speed/length overrides.</p>
 */
public record TfaSwepData(
        boolean isTfa,
        boolean isMeleeFlag,
        boolean isRangedBase,
        boolean spawnable,
        String baseClass,
        Vector3f vmPos,
        Vector3f vmAng,
        boolean hasExplicitVmPos,
        boolean hasExplicitVmAng,
        boolean viewModelFlip,
        boolean showViewModel,
        boolean showWorldModel,
        int skin,
        Map<Integer, Integer> viewBodygroups,
        Map<Integer, Integer> worldBodygroups,
        @Nullable WorldModelOffset worldOffset,
        Map<String, BoneMod> viewModelBoneMods,
        List<AttachedElement> vElements,
        List<AttachedElement> wElements,
        String primarySound,
        String secondarySound,
        List<MeleeAttackEntry> meleeAttacks,
        List<TimedSoundEvent> eventTable,
        Map<String, Float> sequenceRateOverrides,
        Map<String, Float> sequenceLengthOverrides
) {
    public static final float MAX_VMPOS_ABS = 40.0f;
    public static final float MAX_OFFSET_ABS = 64.0f;

    public static final TfaSwepData EMPTY = new TfaSwepData(
            false, false, false, true, "",
            new Vector3f(), new Vector3f(), false, false,
            false, true, true, 0,
            Map.of(), Map.of(), null, Map.of(),
            List.of(), List.of(), "", "",
            List.of(), List.of(), Map.of(), Map.of()
    );

    private static final Set<String> BUILTIN_TFA_MELEE_BASES = Set.of(
            "tfa_melee_base",
            "tfa_knife_base",
            "tfa_sword_advanced_base",
            "tfa_nmrih_base",
            "tfa_nmrih_melee_base"
    );

    private static final Set<String> BUILTIN_TFA_RANGED_BASES = Set.of(
            "tfa_gun_base",
            "tfa_bash_base",
            "tfa_shotty_base",
            "tfa_scoped_base",
            "tfa_3dscoped_base",
            "tfa_bow_base",
            "tfa_nade_base",
            "tfa_akimbo_base",
            "tfa_csgo_base",
            "tfa_ins2_base",
            "tfa_hybrid_base"
    );

    public record BoneMod(Vector3f scale, Vector3f pos, Vector3f angleDeg) {
        public BoneMod {
            scale = sanitizeVec(scale, 1.0f, 1.0f, 1.0f, 10.0f);
            pos = sanitizeVec(pos, 0.0f, 0.0f, 0.0f, MAX_OFFSET_ABS);
            angleDeg = sanitizeVec(angleDeg, 0.0f, 0.0f, 0.0f, 720.0f);
        }

        public Vector3f scaleCopy() {
            return new Vector3f(scale);
        }

        public Vector3f posCopy() {
            return new Vector3f(pos);
        }

        public Vector3f angleDegCopy() {
            return new Vector3f(angleDeg);
        }
    }

    public record AttachedElement(
            String name,
            String type,
            String modelPath,
            String bone,
            String rel,
            Vector3f pos,
            Vector3f angleDeg,
            Vector3f size,
            int skin,
            boolean active,
            boolean bonemerge,
            boolean hide,
            Map<Integer, Integer> bodygroups
    ) {
        public AttachedElement {
            name = name != null ? name.trim() : "";
            type = type != null ? type.trim() : "";
            modelPath = modelPath != null ? SourceVfs.normalize(modelPath) : "";
            bone = bone != null ? bone.trim() : "";
            rel = rel != null ? rel.trim() : "";
            pos = sanitizeVec(pos, 0.0f, 0.0f, 0.0f, MAX_OFFSET_ABS);
            angleDeg = sanitizeVec(angleDeg, 0.0f, 0.0f, 0.0f, 720.0f);
            size = sanitizeVec(size, 1.0f, 1.0f, 1.0f, 10.0f);
            skin = Math.max(0, skin);
            bodygroups = bodygroups != null && !bodygroups.isEmpty()
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(bodygroups))
                    : Map.of();
        }

        public boolean isRenderableModel() {
            return active && !hide && "model".equalsIgnoreCase(type) && !modelPath.isBlank();
        }
    }

    /**
     * TFA {@code SWEP.Offset} / {@code SWEP.WorldModelOffset} grip transform relative to
     * {@code ValveBiped.Bip01_R_Hand}: {@code pos = (Forward, Right, Up)} in Source inches,
     * {@code ang = (Up, Right, Forward)} in degrees, and uniform {@code scale}.
     */
    public record WorldModelOffset(
            float posForward,
            float posRight,
            float posUp,
            float angUp,
            float angRight,
            float angForward,
            float scale
    ) {
        public WorldModelOffset {
            posForward = clampFinite(posForward, 0.0f, -MAX_OFFSET_ABS, MAX_OFFSET_ABS);
            posRight = clampFinite(posRight, 0.0f, -MAX_OFFSET_ABS, MAX_OFFSET_ABS);
            posUp = clampFinite(posUp, 0.0f, -MAX_OFFSET_ABS, MAX_OFFSET_ABS);
            angUp = clampFinite(angUp, 0.0f, -720.0f, 720.0f);
            angRight = clampFinite(angRight, 0.0f, -720.0f, 720.0f);
            angForward = clampFinite(angForward, 0.0f, -720.0f, 720.0f);
            scale = clampFinite(scale, 1.0f, 0.05f, 5.0f);
        }
    }

    public record MeleeAttackEntry(
            String actOrSeq,
            float damage,
            float length,
            String sound,
            float soundDelay,
            String hitFleshSound,
            String hitWorldSound,
            String damageType
    ) {
        public MeleeAttackEntry {
            actOrSeq = actOrSeq != null ? actOrSeq.trim() : "";
            damage = Float.isFinite(damage) && damage > 0.0f ? damage : 0.0f;
            length = Float.isFinite(length) && length > 0.0f ? length : 0.0f;
            sound = cleanLuaSoundValue(sound);
            soundDelay = Float.isFinite(soundDelay) && soundDelay >= 0.0f ? soundDelay : 0.0f;
            hitFleshSound = cleanLuaSoundValue(hitFleshSound);
            hitWorldSound = cleanLuaSoundValue(hitWorldSound);
            damageType = damageType != null ? damageType.trim() : "";
        }
    }

    public record TimedSoundEvent(
            String targetKey,
            float timeSeconds,
            String soundName
    ) {
        public TimedSoundEvent {
            targetKey = targetKey != null ? targetKey.trim().toLowerCase(Locale.ROOT) : "";
            timeSeconds = Float.isFinite(timeSeconds) && timeSeconds >= 0.0f ? timeSeconds : 0.0f;
            soundName = cleanLuaSoundValue(soundName);
        }
    }

    public TfaSwepData {
        baseClass = baseClass != null ? baseClass.trim().toLowerCase(Locale.ROOT) : "";
        vmPos = sanitizeVec(vmPos, 0.0f, 0.0f, 0.0f, MAX_VMPOS_ABS);
        vmAng = sanitizeVec(vmAng, 0.0f, 0.0f, 0.0f, 360.0f);
        skin = Math.max(0, skin);
        viewBodygroups = viewBodygroups != null && !viewBodygroups.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(viewBodygroups))
                : Map.of();
        worldBodygroups = worldBodygroups != null && !worldBodygroups.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(worldBodygroups))
                : Map.of();
        viewModelBoneMods = copyBoneMods(viewModelBoneMods);
        vElements = vElements != null && !vElements.isEmpty() ? List.copyOf(vElements) : List.of();
        wElements = wElements != null && !wElements.isEmpty() ? List.copyOf(wElements) : List.of();
        primarySound = cleanLuaSoundValue(primarySound);
        secondarySound = cleanLuaSoundValue(secondarySound);
        meleeAttacks = meleeAttacks != null && !meleeAttacks.isEmpty() ? List.copyOf(meleeAttacks) : List.of();
        eventTable = eventTable != null && !eventTable.isEmpty() ? List.copyOf(eventTable) : List.of();
        sequenceRateOverrides = copyFloatMap(sequenceRateOverrides);
        sequenceLengthOverrides = copyFloatMap(sequenceLengthOverrides);
    }

    // --- Compiled patterns ---
    private static final Pattern PAT_SWEP_BASE = Pattern.compile(
            "\\bSWEP\\.Base\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_DEFINE_BASECLASS = Pattern.compile(
            "\\bDEFINE_BASECLASS\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_IS_MELEE = Pattern.compile(
            "\\bSWEP\\.IsMelee\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SPAWNABLE = Pattern.compile(
            "\\bSWEP\\.Spawnable\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_ADMIN_SPAWNABLE = Pattern.compile(
            "\\bSWEP\\.AdminSpawnable\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_VM_FLIP = Pattern.compile(
            "\\bSWEP\\.ViewModelFlip\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SHOW_VM = Pattern.compile(
            "\\bSWEP\\.ShowViewModel\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SHOW_WM = Pattern.compile(
            "\\bSWEP\\.ShowWorldModel\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SKIN = Pattern.compile(
            "\\bSWEP\\.Skin\\s*=\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_TFA_MARKER = Pattern.compile(
            "\\b(?:TFA\\.Enum|SWEP\\.TFADataVersion|SWEP\\.VElements|SWEP\\.ViewModelElements|SWEP\\.EventTable|SWEP\\.VMPos)\\b");

    private static final String NUM_EXPR = "(-?\\d+(?:\\.\\d+)?(?:\\s*/\\s*-?\\d+(?:\\.\\d+)?)?)";
    private static final Pattern PAT_VM_POS = Pattern.compile(
            "\\bSWEP\\.(?:VMPos|ViewModelPosition)\\s*=\\s*Vector\\s*\\(\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_VM_ANG = Pattern.compile(
            "\\bSWEP\\.(?:VMAng|ViewModelAngle)\\s*=\\s*(?:Vector|Angle)\\s*\\(\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*\\)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PAT_PRIMARY_SOUND = Pattern.compile(
            "\\b(?:SWEP\\.)?Primary\\.(?:Sound|SilencedSound|LoopSound)\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']*)[\"']\\s*\\)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SECONDARY_SOUND = Pattern.compile(
            "\\b(?:SWEP\\.)?Secondary\\.Sound\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']*)[\"']\\s*\\)?",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PAT_OFFSET_START = Pattern.compile(
            "\\bSWEP\\.(?:Offset|WorldModelOffset)\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_BONE_MODS_START = Pattern.compile(
            "\\bSWEP\\.ViewModelBoneMods\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_VELEMENTS_START = Pattern.compile(
            "\\bSWEP\\.(?:VElements|ViewModelElements)\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_WELEMENTS_START = Pattern.compile(
            "\\bSWEP\\.(?:WElements|WorldModelElements)\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_ATTACKS_START = Pattern.compile(
            "\\bSWEP\\.[A-Za-z0-9_]+\\.Attacks\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_EVENT_TABLE_START = Pattern.compile(
            "\\bSWEP\\.EventTable\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SEQ_RATE_START = Pattern.compile(
            "\\bSWEP\\.SequenceRateOverride\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_SEQ_LEN_START = Pattern.compile(
            "\\bSWEP\\.SequenceLengthOverride\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_BG_V_START = Pattern.compile(
            "\\bSWEP\\.(?:Bodygroups_V|ViewModelBodygroups)\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_BG_W_START = Pattern.compile(
            "\\bSWEP\\.(?:Bodygroups_W|WorldModelBodygroups)\\s*=\\s*\\{", Pattern.CASE_INSENSITIVE);

    private static final Pattern PAT_TABLE_KEY_OPEN = Pattern.compile(
            "(?:\\[\\s*[\"']([^\"']+)[\"']\\s*\\]|\\[\\s*([A-Za-z0-9_]+)\\s*\\]|\\b([A-Za-z_][A-Za-z0-9_]*))\\s*=\\s*\\{");
    private static final Pattern PAT_INT_KV = Pattern.compile(
            "(?:\\[\\s*(\\d+)\\s*\\]|\\b(\\d+))\\s*=\\s*(-?\\d+)");
    private static final Pattern PAT_OVERRIDE_KV = Pattern.compile(
            "(?:\\[\\s*[\"']([^\"']+)[\"']\\s*\\]|\\[\\s*([A-Za-z0-9_]+)\\s*\\]|\\b([A-Za-z_][A-Za-z0-9_]*))\\s*=\\s*" + NUM_EXPR);

    public static boolean isKnownTfaBase(@Nullable String baseName) {
        if (baseName == null || baseName.isBlank()) {
            return false;
        }
        String lower = baseName.trim().toLowerCase(Locale.ROOT);
        return BUILTIN_TFA_MELEE_BASES.contains(lower)
                || BUILTIN_TFA_RANGED_BASES.contains(lower)
                || lower.startsWith("tfa_");
    }

    public static boolean isKnownTfaMeleeBase(@Nullable String baseName) {
        if (baseName == null || baseName.isBlank()) {
            return false;
        }
        String lower = baseName.trim().toLowerCase(Locale.ROOT);
        return BUILTIN_TFA_MELEE_BASES.contains(lower)
                || (lower.startsWith("tfa_") && (lower.contains("melee") || lower.contains("knife") || lower.contains("sword")));
    }

    public static boolean isKnownTfaRangedBase(@Nullable String baseName) {
        if (baseName == null || baseName.isBlank()) {
            return false;
        }
        String lower = baseName.trim().toLowerCase(Locale.ROOT);
        return BUILTIN_TFA_RANGED_BASES.contains(lower)
                || (lower.startsWith("tfa_") && !isKnownTfaMeleeBase(lower));
    }

    /**
     * Built-in TFA Base defaults so addons depending on {@code TFA Base} work even when
     * {@code TFA Base.gma} is not separately installed.
     */
    public static @Nullable TfaSwepData builtInBaseDefaults(@Nullable String baseName) {
        if (!isKnownTfaBase(baseName)) {
            return null;
        }
        String lower = baseName.trim().toLowerCase(Locale.ROOT);
        boolean melee = isKnownTfaMeleeBase(lower);
        boolean ranged = !melee && isKnownTfaRangedBase(lower);
        return new TfaSwepData(
                true,
                melee,
                ranged,
                false,
                lower,
                new Vector3f(),
                new Vector3f(),
                false,
                false,
                false,
                true,
                true,
                0,
                Map.of(),
                Map.of(),
                null,
                Map.of(),
                List.of(),
                List.of(),
                "",
                "",
                List.of(),
                List.of(),
                Map.of(),
                Map.of()
        );
    }

    public static TfaSwepData parse(@Nullable String strippedLua) {
        if (strippedLua == null || strippedLua.isBlank()) {
            return EMPTY;
        }

        String baseClass = matchFirstGroup(PAT_SWEP_BASE, strippedLua, "");
        if (baseClass.isBlank()) {
            baseClass = matchFirstGroup(PAT_DEFINE_BASECLASS, strippedLua, "");
        }
        String lowerBase = baseClass.trim().toLowerCase(Locale.ROOT);

        boolean explicitIsMelee = parseBoolMatch(PAT_IS_MELEE, strippedLua, false);
        Boolean spawnableFlag = parseOptionalBool(PAT_SPAWNABLE, strippedLua);
        Boolean adminSpawnableFlag = parseOptionalBool(PAT_ADMIN_SPAWNABLE, strippedLua);
        boolean spawnable;
        if (spawnableFlag != null || adminSpawnableFlag != null) {
            spawnable = Boolean.TRUE.equals(spawnableFlag) || Boolean.TRUE.equals(adminSpawnableFlag);
        } else {
            spawnable = !lowerBase.endsWith("base");
        }

        Vector3f vmPos = new Vector3f();
        boolean hasExplicitVmPos = false;
        Matcher posMatcher = PAT_VM_POS.matcher(strippedLua);
        if (posMatcher.find()) {
            vmPos.set(
                    evalNumberExpr(posMatcher.group(1), 0.0f),
                    evalNumberExpr(posMatcher.group(2), 0.0f),
                    evalNumberExpr(posMatcher.group(3), 0.0f)
            );
            hasExplicitVmPos = true;
        }

        Vector3f vmAng = new Vector3f();
        boolean hasExplicitVmAng = false;
        Matcher angMatcher = PAT_VM_ANG.matcher(strippedLua);
        if (angMatcher.find()) {
            vmAng.set(
                    evalNumberExpr(angMatcher.group(1), 0.0f),
                    evalNumberExpr(angMatcher.group(2), 0.0f),
                    evalNumberExpr(angMatcher.group(3), 0.0f)
            );
            hasExplicitVmAng = true;
        }

        boolean viewModelFlip = parseBoolMatch(PAT_VM_FLIP, strippedLua, false);
        boolean showViewModel = parseBoolMatch(PAT_SHOW_VM, strippedLua, true);
        boolean showWorldModel = parseBoolMatch(PAT_SHOW_WM, strippedLua, true);
        int skin = Math.max(0, parseIntMatch(PAT_SKIN, strippedLua, 0));

        Map<Integer, Integer> viewBgs = parseIntTable(PAT_BG_V_START, strippedLua);
        Map<Integer, Integer> worldBgs = parseIntTable(PAT_BG_W_START, strippedLua);
        WorldModelOffset worldOffset = parseWorldOffset(strippedLua);
        Map<String, BoneMod> boneMods = parseBoneMods(strippedLua);
        List<AttachedElement> vElements = parseElements(PAT_VELEMENTS_START, strippedLua);
        List<AttachedElement> wElements = parseElements(PAT_WELEMENTS_START, strippedLua);

        String primarySound = extractFirstNonBlankSound(PAT_PRIMARY_SOUND, strippedLua);
        String secondarySound = extractFirstNonBlankSound(PAT_SECONDARY_SOUND, strippedLua);
        List<MeleeAttackEntry> meleeAttacks = parseMeleeAttacks(strippedLua);
        List<TimedSoundEvent> eventTable = parseEventTable(strippedLua);
        Map<String, Float> seqRates = parseFloatTable(PAT_SEQ_RATE_START, strippedLua);
        Map<String, Float> seqLengths = parseFloatTable(PAT_SEQ_LEN_START, strippedLua);

        boolean hasTfaSignals = isKnownTfaBase(lowerBase)
                || PAT_TFA_MARKER.matcher(strippedLua).find()
                || !boneMods.isEmpty()
                || !vElements.isEmpty()
                || !wElements.isEmpty()
                || worldOffset != null
                || !meleeAttacks.isEmpty()
                || !eventTable.isEmpty();

        boolean meleeFlag = explicitIsMelee
                || isKnownTfaMeleeBase(lowerBase)
                || !meleeAttacks.isEmpty();
        boolean rangedBase = !meleeFlag && isKnownTfaRangedBase(lowerBase);

        if (!hasTfaSignals && !explicitIsMelee && primarySound.isBlank() && secondarySound.isBlank()
                && !hasExplicitVmPos && !hasExplicitVmAng && !viewModelFlip && showViewModel && showWorldModel
                && skin == 0 && viewBgs.isEmpty() && worldBgs.isEmpty()
                && seqRates.isEmpty() && seqLengths.isEmpty() && lowerBase.isEmpty()) {
            return EMPTY;
        }

        return new TfaSwepData(
                hasTfaSignals,
                meleeFlag,
                rangedBase,
                spawnable,
                lowerBase,
                vmPos,
                vmAng,
                hasExplicitVmPos,
                hasExplicitVmAng,
                viewModelFlip,
                showViewModel,
                showWorldModel,
                skin,
                viewBgs,
                worldBgs,
                worldOffset,
                boneMods,
                vElements,
                wElements,
                primarySound,
                secondarySound,
                meleeAttacks,
                eventTable,
                seqRates,
                seqLengths
        );
    }

    /**
     * Merges inherited defaults from {@code parent} into this child SWEP definition.
     * Child explicit values always win over parent values.
     */
    public TfaSwepData inheritFrom(@Nullable TfaSwepData parent) {
        if (parent == null || parent == EMPTY) {
            return this;
        }

        boolean mergedTfa = this.isTfa || parent.isTfa;
        boolean mergedMelee = this.isMeleeFlag || parent.isMeleeFlag;
        boolean mergedRanged = !mergedMelee && (this.isRangedBase || parent.isRangedBase);

        Vector3f mergedVmPos = this.hasExplicitVmPos ? new Vector3f(this.vmPos) : new Vector3f(parent.vmPos);
        boolean mergedHasVmPos = this.hasExplicitVmPos || parent.hasExplicitVmPos;
        Vector3f mergedVmAng = this.hasExplicitVmAng ? new Vector3f(this.vmAng) : new Vector3f(parent.vmAng);
        boolean mergedHasVmAng = this.hasExplicitVmAng || parent.hasExplicitVmAng;

        WorldModelOffset mergedOffset = this.worldOffset != null ? this.worldOffset : parent.worldOffset;

        Map<String, BoneMod> mergedBoneMods = new LinkedHashMap<>(parent.viewModelBoneMods);
        mergedBoneMods.putAll(this.viewModelBoneMods);

        List<AttachedElement> mergedV = !this.vElements.isEmpty() ? this.vElements : parent.vElements;
        List<AttachedElement> mergedW = !this.wElements.isEmpty() ? this.wElements : parent.wElements;

        Map<Integer, Integer> mergedBgV = new LinkedHashMap<>(parent.viewBodygroups);
        mergedBgV.putAll(this.viewBodygroups);
        Map<Integer, Integer> mergedBgW = new LinkedHashMap<>(parent.worldBodygroups);
        mergedBgW.putAll(this.worldBodygroups);

        String mergedPrimarySnd = !this.primarySound.isBlank() ? this.primarySound : parent.primarySound;
        String mergedSecondarySnd = !this.secondarySound.isBlank() ? this.secondarySound : parent.secondarySound;
        List<MeleeAttackEntry> mergedAttacks = !this.meleeAttacks.isEmpty() ? this.meleeAttacks : parent.meleeAttacks;

        List<TimedSoundEvent> mergedEvents = !this.eventTable.isEmpty() ? this.eventTable : parent.eventTable;

        Map<String, Float> mergedRates = new LinkedHashMap<>(parent.sequenceRateOverrides);
        mergedRates.putAll(this.sequenceRateOverrides);
        Map<String, Float> mergedLengths = new LinkedHashMap<>(parent.sequenceLengthOverrides);
        mergedLengths.putAll(this.sequenceLengthOverrides);

        return new TfaSwepData(
                mergedTfa,
                mergedMelee,
                mergedRanged,
                this.spawnable,
                !this.baseClass.isBlank() ? this.baseClass : parent.baseClass,
                mergedVmPos,
                mergedVmAng,
                mergedHasVmPos,
                mergedHasVmAng,
                this.viewModelFlip || parent.viewModelFlip,
                this.showViewModel && parent.showViewModel,
                this.showWorldModel && parent.showWorldModel,
                this.skin > 0 ? this.skin : parent.skin,
                mergedBgV,
                mergedBgW,
                mergedOffset,
                mergedBoneMods,
                mergedV,
                mergedW,
                mergedPrimarySnd,
                mergedSecondarySnd,
                mergedAttacks,
                mergedEvents,
                mergedRates,
                mergedLengths
        );
    }

    public boolean hasViewModelOffset() {
        return (hasExplicitVmPos && (Math.abs(vmPos.x) > 1e-4f || Math.abs(vmPos.y) > 1e-4f || Math.abs(vmPos.z) > 1e-4f))
                || (hasExplicitVmAng && (Math.abs(vmAng.x) > 1e-4f || Math.abs(vmAng.y) > 1e-4f || Math.abs(vmAng.z) > 1e-4f));
    }

    public List<AttachedElement> renderableVElements() {
        if (vElements.isEmpty()) {
            return List.of();
        }
        List<AttachedElement> out = new ArrayList<>(vElements.size());
        for (AttachedElement el : vElements) {
            if (el.isRenderableModel()) {
                out.add(el);
            }
        }
        return out;
    }

    public List<AttachedElement> renderableWElements() {
        if (wElements.isEmpty()) {
            return List.of();
        }
        List<AttachedElement> out = new ArrayList<>(wElements.size());
        for (AttachedElement el : wElements) {
            if (el.isRenderableModel()) {
                out.add(el);
            }
        }
        return out;
    }

    /**
     * Returns all TFA {@code EventTable} timed sound events matching either {@code sequenceName}
     * or {@code activityName} (case-insensitive).
     */
    public List<TimedSoundEvent> resolveSoundEventsFor(@Nullable String sequenceName, @Nullable String activityName) {
        if (eventTable.isEmpty()) {
            return List.of();
        }
        String seqLower = sequenceName != null ? sequenceName.trim().toLowerCase(Locale.ROOT) : "";
        String actLower = activityName != null ? activityName.trim().toLowerCase(Locale.ROOT) : "";
        if (seqLower.isEmpty() && actLower.isEmpty()) {
            return List.of();
        }
        List<TimedSoundEvent> matched = new ArrayList<>();
        for (TimedSoundEvent ev : eventTable) {
            if (!ev.soundName().isEmpty()
                    && (ev.targetKey().equals(seqLower) || (!actLower.isEmpty() && ev.targetKey().equals(actLower)))) {
                matched.add(ev);
            }
        }
        return matched;
    }

    /**
     * Resolves an optional TFA playback speed multiplier from {@code SequenceRateOverride} or
     * {@code SequenceLengthOverride} (clamped to {@code [0.25, 4.0]}).
     */
    public float resolveSpeedMultiplier(
            @Nullable String sequenceName,
            @Nullable String activityName,
            float baseDurationSeconds
    ) {
        String seqLower = sequenceName != null ? sequenceName.trim().toLowerCase(Locale.ROOT) : "";
        String actLower = activityName != null ? activityName.trim().toLowerCase(Locale.ROOT) : "";

        Float rate = lookupBySeqOrAct(sequenceRateOverrides, seqLower, actLower);
        if (rate != null && Float.isFinite(rate) && rate > 0.0f) {
            return Math.max(0.25f, Math.min(4.0f, rate));
        }

        Float targetLen = lookupBySeqOrAct(sequenceLengthOverrides, seqLower, actLower);
        if (targetLen != null && Float.isFinite(targetLen) && targetLen > 0.05f
                && Float.isFinite(baseDurationSeconds) && baseDurationSeconds > 0.05f) {
            float computedRate = baseDurationSeconds / targetLen;
            return Math.max(0.25f, Math.min(4.0f, computedRate));
        }
        return 1.0f;
    }

    public @Nullable BoneMod findBoneMod(@Nullable String boneName) {
        if (boneName == null || boneName.isBlank() || viewModelBoneMods.isEmpty()) {
            return null;
        }
        return viewModelBoneMods.get(boneName.trim().toLowerCase(Locale.ROOT));
    }

    // --- Internal Lua block parsers ---

    private static @Nullable WorldModelOffset parseWorldOffset(String lua) {
        String block = extractFirstBracedBlock(PAT_OFFSET_START, lua);
        if (block == null || block.isBlank()) {
            return null;
        }
        String posBlock = extractNamedSubBlock(block, "pos");
        String angBlock = extractNamedSubBlock(block, "ang");
        if (posBlock == null && angBlock == null) {
            return null;
        }
        float pFwd = posBlock != null ? parseNamedFieldFloat(posBlock, "forward", 0.0f) : 0.0f;
        float pRight = posBlock != null ? parseNamedFieldFloat(posBlock, "right", 0.0f) : 0.0f;
        float pUp = posBlock != null ? parseNamedFieldFloat(posBlock, "up", 0.0f) : 0.0f;

        float aUp = angBlock != null ? parseNamedFieldFloat(angBlock, "up", 0.0f) : 0.0f;
        float aRight = angBlock != null ? parseNamedFieldFloat(angBlock, "right", 0.0f) : 0.0f;
        float aFwd = angBlock != null ? parseNamedFieldFloat(angBlock, "forward", 0.0f) : 0.0f;

        float scale = parseNamedFieldFloat(block, "scale", 1.0f);
        return new WorldModelOffset(pFwd, pRight, pUp, aUp, aRight, aFwd, scale);
    }

    private static Map<String, BoneMod> parseBoneMods(String lua) {
        String block = extractFirstBracedBlock(PAT_BONE_MODS_START, lua);
        if (block == null || block.isBlank()) {
            return Map.of();
        }
        Map<String, BoneMod> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : parseTopLevelNamedSubBlocks(block).entrySet()) {
            String boneName = entry.getKey().trim().toLowerCase(Locale.ROOT);
            if (boneName.isEmpty() || boneName.equals("baseclass")) {
                continue;
            }
            String sub = entry.getValue();
            Vector3f scale = parseNamedVector(sub, "scale", 1.0f, 1.0f, 1.0f);
            Vector3f pos = parseNamedVector(sub, "pos", 0.0f, 0.0f, 0.0f);
            Vector3f ang = parseNamedVector(sub, "angle", 0.0f, 0.0f, 0.0f);
            out.put(boneName, new BoneMod(scale, pos, ang));
        }
        return out;
    }

    private static List<AttachedElement> parseElements(Pattern startPattern, String lua) {
        String block = extractFirstBracedBlock(startPattern, lua);
        if (block == null || block.isBlank()) {
            return List.of();
        }
        List<AttachedElement> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : parseTopLevelNamedSubBlocks(block).entrySet()) {
            String elemName = entry.getKey().trim();
            if (elemName.isEmpty() || elemName.equalsIgnoreCase("BaseClass")) {
                continue;
            }
            String sub = entry.getValue();
            String type = parseNamedFieldString(sub, "type", "");
            String model = parseNamedFieldString(sub, "model", "");
            String bone = parseNamedFieldString(sub, "bone", "");
            String rel = parseNamedFieldString(sub, "rel", "");
            Vector3f pos = parseNamedVector(sub, "pos", 0.0f, 0.0f, 0.0f);
            Vector3f ang = parseNamedVector(sub, "angle", 0.0f, 0.0f, 0.0f);
            Vector3f size = parseNamedVector(sub, "size", 1.0f, 1.0f, 1.0f);
            int skin = Math.max(0, Math.round(parseNamedFieldFloat(sub, "skin", 0.0f)));
            boolean active = parseNamedFieldBool(sub, "active", true);
            boolean bonemerge = parseNamedFieldBool(sub, "bonemerge", false);
            boolean hide = parseNamedFieldBool(sub, "hide", false);
            Map<Integer, Integer> bgs = Map.of();
            String bgBlock = extractNamedSubBlock(sub, "bodygroup");
            if (bgBlock != null && !bgBlock.isBlank()) {
                bgs = parseIntKvFromBlock(bgBlock);
            }
            out.add(new AttachedElement(elemName, type, model, bone, rel, pos, ang, size, skin, active, bonemerge, hide, bgs));
        }
        return out;
    }

    private static List<MeleeAttackEntry> parseMeleeAttacks(String lua) {
        List<MeleeAttackEntry> out = new ArrayList<>();
        Matcher m = PAT_ATTACKS_START.matcher(lua);
        while (m.find()) {
            int open = m.end() - 1;
            int close = findMatchingBrace(lua, open);
            if (close <= open) {
                continue;
            }
            String body = lua.substring(open + 1, close);
            for (String entryBlock : extractTopLevelAnonymousSubBlocks(body)) {
                String act = parseNamedFieldTokenOrString(entryBlock, "act", "");
                if (act.isEmpty()) {
                    act = parseNamedFieldTokenOrString(entryBlock, "value", "");
                }
                float dmg = parseNamedFieldFloat(entryBlock, "dmg", 0.0f);
                float len = parseNamedFieldFloat(entryBlock, "len", 0.0f);
                String snd = parseNamedFieldString(entryBlock, "snd", "");
                float sndDelay = parseNamedFieldFloat(entryBlock, "snd_delay", 0.0f);
                String hitFlesh = parseNamedFieldString(entryBlock, "hitflesh", "");
                String hitWorld = parseNamedFieldString(entryBlock, "hitworld", "");
                String dmgType = parseNamedFieldTokenOrString(entryBlock, "dmgtype", "");
                if (dmg > 0.0f || len > 0.0f || !snd.isEmpty() || !hitFlesh.isEmpty() || !hitWorld.isEmpty()) {
                    out.add(new MeleeAttackEntry(act, dmg, len, snd, sndDelay, hitFlesh, hitWorld, dmgType));
                }
            }
        }
        return out;
    }

    private static List<TimedSoundEvent> parseEventTable(String lua) {
        String block = extractFirstBracedBlock(PAT_EVENT_TABLE_START, lua);
        if (block == null || block.isBlank()) {
            return List.of();
        }
        List<TimedSoundEvent> out = new ArrayList<>();
        for (Map.Entry<String, String> seqEntry : parseTopLevelNamedSubBlocks(block).entrySet()) {
            String targetKey = seqEntry.getKey().trim().toLowerCase(Locale.ROOT);
            if (targetKey.isEmpty()) {
                continue;
            }
            for (String evBlock : extractTopLevelAnonymousSubBlocks(seqEntry.getValue())) {
                String type = parseNamedFieldString(evBlock, "type", "");
                if (!type.equalsIgnoreCase("sound")) {
                    continue;
                }
                float time = parseNamedFieldFloat(evBlock, "time", 0.0f);
                String value = parseNamedFieldString(evBlock, "value", "");
                if (!value.isBlank()) {
                    out.add(new TimedSoundEvent(targetKey, time, value));
                }
            }
        }
        return out;
    }

    private static Map<String, Float> parseFloatTable(Pattern startPattern, String lua) {
        String block = extractFirstBracedBlock(startPattern, lua);
        if (block == null || block.isBlank()) {
            return Map.of();
        }
        Map<String, Float> out = new LinkedHashMap<>();
        Matcher m = PAT_OVERRIDE_KV.matcher(block);
        while (m.find()) {
            String key = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
            float val = evalNumberExpr(m.group(4), Float.NaN);
            if (key != null && !key.isBlank() && Float.isFinite(val) && val > 0.0f) {
                out.put(key.trim().toLowerCase(Locale.ROOT), val);
            }
        }
        return out;
    }

    private static Map<Integer, Integer> parseIntTable(Pattern startPattern, String lua) {
        String block = extractFirstBracedBlock(startPattern, lua);
        if (block == null || block.isBlank()) {
            return Map.of();
        }
        return parseIntKvFromBlock(block);
    }

    private static Map<Integer, Integer> parseIntKvFromBlock(String block) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        Matcher m = PAT_INT_KV.matcher(block);
        while (m.find()) {
            String kStr = m.group(1) != null ? m.group(1) : m.group(2);
            try {
                int k = Integer.parseInt(kStr);
                int v = Integer.parseInt(m.group(3));
                if (k >= 0 && v >= 0) {
                    out.put(k, v);
                }
            } catch (NumberFormatException ignored) {
                // Skip invalid int pair
            }
        }
        return out;
    }

    private static @Nullable String extractFirstBracedBlock(Pattern startPattern, String text) {
        Matcher m = startPattern.matcher(text);
        if (!m.find()) {
            return null;
        }
        int open = m.end() - 1;
        int close = findMatchingBrace(text, open);
        if (close <= open) {
            return null;
        }
        return text.substring(open + 1, close);
    }

    private static @Nullable String extractNamedSubBlock(String block, String fieldName) {
        for (Map.Entry<String, String> entry : parseTopLevelNamedSubBlocks(block).entrySet()) {
            if (entry.getKey().equalsIgnoreCase(fieldName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Map<String, String> parseTopLevelNamedSubBlocks(String body) {
        Map<String, String> result = new LinkedHashMap<>();
        int n = body.length();
        int i = 0;
        while (i < n) {
            Matcher m = PAT_TABLE_KEY_OPEN.matcher(body);
            m.region(i, n);
            if (!m.find()) {
                break;
            }
            int open = m.end() - 1;
            int close = findMatchingBrace(body, open);
            if (close <= open) {
                i = open + 1;
                continue;
            }
            String key = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
            if (key != null && !key.isBlank()) {
                result.put(key.trim(), body.substring(open + 1, close));
            }
            i = close + 1;
        }
        return result;
    }

    private static List<String> extractTopLevelAnonymousSubBlocks(String body) {
        List<String> blocks = new ArrayList<>();
        int n = body.length();
        char quote = 0;
        for (int i = 0; i < n; i++) {
            char c = body.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < n) {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{') {
                int close = findMatchingBrace(body, i);
                if (close > i) {
                    blocks.add(body.substring(i + 1, close));
                    i = close;
                }
            }
        }
        return blocks;
    }

    private static Vector3f parseNamedVector(String block, String field, float dx, float dy, float dz) {
        Pattern p = Pattern.compile(
                "(?:\\[\\s*[\"']" + Pattern.quote(field) + "[\"']\\s*\\]|\\b" + Pattern.quote(field) + ")"
                        + "\\s*=\\s*(?:Vector|Angle)\\s*\\(\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*,\\s*" + NUM_EXPR + "\\s*\\)",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        if (!m.find()) {
            return new Vector3f(dx, dy, dz);
        }
        return new Vector3f(
                evalNumberExpr(m.group(1), dx),
                evalNumberExpr(m.group(2), dy),
                evalNumberExpr(m.group(3), dz)
        );
    }

    private static String parseNamedFieldString(String block, String field, String fallback) {
        Pattern p = Pattern.compile(
                "(?:\\[\\s*[\"']" + Pattern.quote(field) + "[\"']\\s*\\]|\\b" + Pattern.quote(field) + ")"
                        + "\\s*=\\s*(?:Sound\\s*\\(\\s*)?[\"']([^\"']*)[\"']\\s*\\)?",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        return m.find() ? m.group(1).trim() : fallback;
    }

    private static String parseNamedFieldTokenOrString(String block, String field, String fallback) {
        Pattern p = Pattern.compile(
                "(?:\\[\\s*[\"']" + Pattern.quote(field) + "[\"']\\s*\\]|\\b" + Pattern.quote(field) + ")"
                        + "\\s*=\\s*(?:[\"']([^\"']*)[\"']|([A-Za-z_][A-Za-z0-9_]*))",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        if (!m.find()) {
            return fallback;
        }
        String s = m.group(1) != null ? m.group(1) : m.group(2);
        return s != null ? s.trim() : fallback;
    }

    private static float parseNamedFieldFloat(String block, String field, float fallback) {
        Pattern p = Pattern.compile(
                "(?:\\[\\s*[\"']" + Pattern.quote(field) + "[\"']\\s*\\]|\\b" + Pattern.quote(field) + ")"
                        + "\\s*=\\s*" + NUM_EXPR,
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        return m.find() ? evalNumberExpr(m.group(1), fallback) : fallback;
    }

    private static boolean parseNamedFieldBool(String block, String field, boolean fallback) {
        Pattern p = Pattern.compile(
                "(?:\\[\\s*[\"']" + Pattern.quote(field) + "[\"']\\s*\\]|\\b" + Pattern.quote(field) + ")"
                        + "\\s*=\\s*(true|false)",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : fallback;
    }

    private static String extractFirstNonBlankSound(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            String candidate = cleanLuaSoundValue(m.group(1));
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return "";
    }

    private static float evalNumberExpr(@Nullable String raw, float fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String s = raw.trim();
        int slash = s.indexOf('/');
        try {
            if (slash > 0 && slash < s.length() - 1) {
                float num = Float.parseFloat(s.substring(0, slash).trim());
                float den = Float.parseFloat(s.substring(slash + 1).trim());
                if (Float.isFinite(num) && Float.isFinite(den) && Math.abs(den) > 1e-6f) {
                    float res = num / den;
                    return Float.isFinite(res) ? res : fallback;
                }
                return fallback;
            }
            float val = Float.parseFloat(s);
            return Float.isFinite(val) ? val : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int findMatchingBrace(String text, int openIndex) {
        int depth = 0;
        char quote = 0;
        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String matchFirstGroup(Pattern pattern, String text, String fallback) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).trim() : fallback;
    }

    private static boolean parseBoolMatch(Pattern pattern, String text, boolean fallback) {
        Matcher m = pattern.matcher(text);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : fallback;
    }

    private static @Nullable Boolean parseOptionalBool(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? Boolean.valueOf(Boolean.parseBoolean(m.group(1))) : null;
    }

    private static int parseIntMatch(Pattern pattern, String text, int fallback) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return fallback;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static @Nullable Float lookupBySeqOrAct(Map<String, Float> map, String seqLower, String actLower) {
        if (map.isEmpty()) {
            return null;
        }
        if (!seqLower.isEmpty()) {
            Float v = map.get(seqLower);
            if (v != null) {
                return v;
            }
        }
        if (!actLower.isEmpty()) {
            return map.get(actLower);
        }
        return null;
    }

    private static String cleanLuaSoundValue(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim();
    }

    private static Vector3f sanitizeVec(@Nullable Vector3f v, float dx, float dy, float dz, float maxAbs) {
        if (v == null) {
            return new Vector3f(dx, dy, dz);
        }
        return new Vector3f(
                clampFinite(v.x, dx, -maxAbs, maxAbs),
                clampFinite(v.y, dy, -maxAbs, maxAbs),
                clampFinite(v.z, dz, -maxAbs, maxAbs)
        );
    }

    private static float clampFinite(float v, float fallback, float min, float max) {
        if (!Float.isFinite(v)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, v));
    }

    private static Map<String, BoneMod> copyBoneMods(@Nullable Map<String, BoneMod> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, BoneMod> copy = new LinkedHashMap<>(input.size());
        for (Map.Entry<String, BoneMod> entry : input.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                copy.put(entry.getKey().trim().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Float> copyFloatMap(@Nullable Map<String, Float> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> copy = new LinkedHashMap<>(input.size());
        for (Map.Entry<String, Float> entry : input.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()
                    && entry.getValue() != null && Float.isFinite(entry.getValue()) && entry.getValue() > 0.0f) {
                copy.put(entry.getKey().trim().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
