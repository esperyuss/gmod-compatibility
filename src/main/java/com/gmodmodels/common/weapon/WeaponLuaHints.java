package com.gmodmodels.common.weapon;

import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight, server-safe parser for Garry's Mod SWEP Lua definitions ({@code lua/weapons/**\/*.lua})
 * and mount-wide {@code sound.Add} tables ({@code lua/autorun/**\/*.lua}, {@code lua/tfa/**\/*.lua}).
 *
 * <p>Extracts viewmodel/worldmodel pairing, hold type, ammo/clip metadata, combat signals,
 * {@code sound.Add} soundscript-to-WAV/MP3/OGG tables, recursive {@code SWEP.Base} /
 * {@code DEFINE_BASECLASS} inheritance (with built-in TFA Base defaults), and full {@link TfaSwepData}.</p>
 */
public record WeaponLuaHints(
        String luaPath,
        String printName,
        String viewModel,
        String worldModel,
        float viewModelFov,
        String holdType,
        boolean useHands,
        int primaryClipSize,
        String primaryAmmo,
        float primaryDamage,
        float primaryDelay,
        float primaryRpm,
        boolean primaryAutomatic,
        float hitDistance,
        boolean usesMeleeDamageType,
        boolean usesTraceHull,
        boolean usesFireBullets,
        String swepBase,
        Map<String, List<String>> soundScripts,
        List<String> emittedSounds,
        TfaSwepData tfa,
        ProjectileLuaMeta projectile
) {
    private static final int MAX_BASE_INHERIT_DEPTH = 6;

    /**
     * Parsed primary projectile &amp; ammunition metadata from SWEP Lua files
     * (covering Far Cry, TFA Base, M9K, CW 2.0, ARC9, and stock Garry's Mod SWEPs).
     */
    public record ProjectileLuaMeta(
            boolean hasProjectileBasedFlag,
            boolean projectileBased,
            String projectileEntity,
            String projectileModel,
            String primaryAmmoCustom,
            int primaryNumShots,
            float primarySpread,
            float projectileRadius,
            float projectileForce
    ) {
        public static final ProjectileLuaMeta EMPTY =
                new ProjectileLuaMeta(false, false, "", "", "", 0, 0.0f, 0.0f, 0.0f);

        public ProjectileLuaMeta {
            projectileEntity = cleanLuaIdentifier(projectileEntity);
            projectileModel = cleanLuaModelPath(projectileModel);
            primaryAmmoCustom = cleanLuaIdentifier(primaryAmmoCustom);
            primaryNumShots = Math.max(0, Math.min(16, primaryNumShots));
            primarySpread = Float.isFinite(primarySpread) && primarySpread > 0.0f ? primarySpread : 0.0f;
            projectileRadius = Float.isFinite(projectileRadius) && projectileRadius > 0.0f ? projectileRadius : 0.0f;
            projectileForce = Float.isFinite(projectileForce) && projectileForce > 0.0f ? projectileForce : 0.0f;
        }

        public ProjectileLuaMeta inheritFrom(@Nullable ProjectileLuaMeta parent) {
            if (parent == null) {
                return this;
            }
            boolean mergedHasFlag = this.hasProjectileBasedFlag || parent.hasProjectileBasedFlag;
            boolean mergedBased = this.hasProjectileBasedFlag ? this.projectileBased : parent.projectileBased;
            return new ProjectileLuaMeta(
                    mergedHasFlag,
                    mergedBased,
                    !this.projectileEntity.isEmpty() ? this.projectileEntity : parent.projectileEntity,
                    !this.projectileModel.isEmpty() ? this.projectileModel : parent.projectileModel,
                    !this.primaryAmmoCustom.isEmpty() ? this.primaryAmmoCustom : parent.primaryAmmoCustom,
                    this.primaryNumShots > 0 ? this.primaryNumShots : parent.primaryNumShots,
                    this.primarySpread > 0.0f ? this.primarySpread : parent.primarySpread,
                    this.projectileRadius > 0.0f ? this.projectileRadius : parent.projectileRadius,
                    this.projectileForce > 0.0f ? this.projectileForce : parent.projectileForce
            );
        }

        private static String cleanLuaIdentifier(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return "";
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            return ("none".equals(norm) || "nil".equals(norm)) ? "" : norm;
        }

        private static String cleanLuaModelPath(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return "";
            }
            String trimmed = raw.trim();
            if ("none".equalsIgnoreCase(trimmed) || "nil".equalsIgnoreCase(trimmed)) {
                return "";
            }
            return SourceVfs.normalize(trimmed);
        }
    }

    public static final WeaponLuaHints EMPTY = new WeaponLuaHints(
            "", "", "", "", 0.0f, "", false,
            0, "", 0.0f, 0.0f, 0.0f, false, 0.0f,
            false, false, false, "",
            Map.of(), List.of(), TfaSwepData.EMPTY, ProjectileLuaMeta.EMPTY
    );

    private static final Pattern STR_PRINT_NAME = Pattern.compile("\\bSWEP\\.PrintName\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_VIEW_MODEL = Pattern.compile("\\bSWEP\\.ViewModel\\s*=\\s*(?:Model\\s*\\(\\s*)?[\"']([^\"']*)[\"'](?:\\s*\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_WORLD_MODEL = Pattern.compile("\\bSWEP\\.WorldModel\\s*=\\s*(?:Model\\s*\\(\\s*)?[\"']([^\"']*)[\"'](?:\\s*\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_BASE = Pattern.compile("\\bSWEP\\.Base\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_DEFINE_BASECLASS = Pattern.compile("\\bDEFINE_BASECLASS\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_HOLD_TYPE_PROP = Pattern.compile("\\bSWEP\\.(?:HoldType|DefaultHoldType)\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_HOLD_TYPE_CALL = Pattern.compile("SetHoldType\\s*\\(\\s*[\"']([^\"']*)[\"']\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_PRIMARY_AMMO = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.Ammo\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_PRIMARY_AMMO_CUSTOM = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.AmmoCustom\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOL_OR_NUM_PROJECTILE_BASED = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.ProjectileBased\\s*=\\s*(0|1|true|false)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_PROJECTILE_MODEL = Pattern.compile("\\bSWEP\\.(?:Primary\\.)?ProjectileModel\\s*=\\s*(?:Model\\s*\\(\\s*)?[\"']([^\"']*)[\"'](?:\\s*\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern STR_PROJECTILE_ENTITY = Pattern.compile("\\bSWEP\\.(?:Primary\\.Projectile|ProjectileEntity|ProjectileName)\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);

    private static final Pattern NUM_VM_FOV = Pattern.compile("\\bSWEP\\.ViewModelFOV\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_CLIP_SIZE = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.ClipSize\\s*=\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_NUM_SHOTS = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.(?:NumShots|NumberofShots)\\s*=\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PRIMARY_SPREAD = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.(?:Spread|Cone)\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PROJECTILE_RADIUS = Pattern.compile("\\bSWEP\\.(?:Primary\\.)?ProjectileRadius\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PROJECTILE_FORCE = Pattern.compile("\\bSWEP\\.(?:Primary\\.)?(?:ProjectileVelocity|ProjectileForce)\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PRIMARY_DAMAGE = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.Damage\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PRIMARY_DELAY = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.Delay\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_PRIMARY_RPM = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.RPM\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_HIT_DISTANCE = Pattern.compile("\\bSWEP\\.HitDistance\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);

    private static final Pattern BOOL_USE_HANDS = Pattern.compile("\\bSWEP\\.UseHands\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOL_PRIMARY_AUTO = Pattern.compile("\\b(?:SWEP\\.)?Primary\\.Automatic\\s*=\\s*(true|false)", Pattern.CASE_INSENSITIVE);

    private static final Pattern MELEE_DMG_TYPE = Pattern.compile("\\b(DMG_CLUB|DMG_SLASH|DMG_CRUSH)\\b");
    private static final Pattern TRACE_HULL = Pattern.compile("\\bTraceHull\\b");
    private static final Pattern FIRE_BULLETS = Pattern.compile("\\bFireBullets\\b");

    private static final Pattern SOUND_ADD_START = Pattern.compile("\\bsound\\.Add\\s*\\(\\s*\\{", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOUND_SCRIPT_NAME = Pattern.compile(
            "(?:\\[\\s*[\"']name[\"']\\s*\\]|\\bname)\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SOUND_FIELD_SINGLE = Pattern.compile(
            "(?:\\[\\s*[\"']sound[\"']\\s*\\]|\\bsound)\\s*=\\s*[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SOUND_FIELD_TABLE = Pattern.compile(
            "(?:\\[\\s*[\"']sound[\"']\\s*\\]|\\bsound)\\s*=\\s*\\{([^}]*)\\}",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern QUOTED_STRING = Pattern.compile("[\"']([^\"']+)[\"']");
    private static final Pattern QUOTED_AUDIO_FILE = Pattern.compile("[\"']([^\"'\\r\\n]+\\.(?:wav|ogg|mp3))[\"']", Pattern.CASE_INSENSITIVE);

    public WeaponLuaHints {
        luaPath = luaPath != null ? luaPath : "";
        printName = printName != null ? printName : "";
        viewModel = viewModel != null ? SourceVfs.normalize(viewModel) : "";
        worldModel = worldModel != null ? SourceVfs.normalize(worldModel) : "";
        viewModelFov = Float.isFinite(viewModelFov) && viewModelFov > 0.0f ? viewModelFov : 0.0f;
        holdType = holdType != null ? holdType.trim().toLowerCase(Locale.ROOT) : "";
        primaryAmmo = primaryAmmo != null ? primaryAmmo.trim().toLowerCase(Locale.ROOT) : "";
        primaryDamage = Float.isFinite(primaryDamage) && primaryDamage > 0.0f ? primaryDamage : 0.0f;
        primaryDelay = Float.isFinite(primaryDelay) && primaryDelay > 0.0f ? primaryDelay : 0.0f;
        primaryRpm = Float.isFinite(primaryRpm) && primaryRpm > 0.0f ? primaryRpm : 0.0f;
        hitDistance = Float.isFinite(hitDistance) && hitDistance > 0.0f ? hitDistance : 0.0f;
        swepBase = swepBase != null ? swepBase.trim().toLowerCase(Locale.ROOT) : "";
        soundScripts = immutableSoundMap(soundScripts);
        emittedSounds = emittedSounds != null ? List.copyOf(emittedSounds) : List.of();
        tfa = tfa != null ? tfa : TfaSwepData.EMPTY;
        projectile = projectile != null ? projectile : ProjectileLuaMeta.EMPTY;
    }

    /**
     * Backwards-compatible 21-arg constructor defaulting {@link #projectile()} to {@link ProjectileLuaMeta#EMPTY}.
     */
    public WeaponLuaHints(
            String luaPath,
            String printName,
            String viewModel,
            String worldModel,
            float viewModelFov,
            String holdType,
            boolean useHands,
            int primaryClipSize,
            String primaryAmmo,
            float primaryDamage,
            float primaryDelay,
            float primaryRpm,
            boolean primaryAutomatic,
            float hitDistance,
            boolean usesMeleeDamageType,
            boolean usesTraceHull,
            boolean usesFireBullets,
            String swepBase,
            Map<String, List<String>> soundScripts,
            List<String> emittedSounds,
            TfaSwepData tfa
    ) {
        this(
                luaPath, printName, viewModel, worldModel, viewModelFov, holdType, useHands,
                primaryClipSize, primaryAmmo, primaryDamage, primaryDelay, primaryRpm,
                primaryAutomatic, hitDistance, usesMeleeDamageType, usesTraceHull,
                usesFireBullets, swepBase, soundScripts, emittedSounds, tfa, ProjectileLuaMeta.EMPTY
        );
    }

    /**
     * Backwards-compatible 20-arg constructor defaulting {@link #tfa()} to {@link TfaSwepData#EMPTY}
     * and {@link #projectile()} to {@link ProjectileLuaMeta#EMPTY}.
     */
    public WeaponLuaHints(
            String luaPath,
            String printName,
            String viewModel,
            String worldModel,
            float viewModelFov,
            String holdType,
            boolean useHands,
            int primaryClipSize,
            String primaryAmmo,
            float primaryDamage,
            float primaryDelay,
            float primaryRpm,
            boolean primaryAutomatic,
            float hitDistance,
            boolean usesMeleeDamageType,
            boolean usesTraceHull,
            boolean usesFireBullets,
            String swepBase,
            Map<String, List<String>> soundScripts,
            List<String> emittedSounds
    ) {
        this(
                luaPath, printName, viewModel, worldModel, viewModelFov, holdType, useHands,
                primaryClipSize, primaryAmmo, primaryDamage, primaryDelay, primaryRpm,
                primaryAutomatic, hitDistance, usesMeleeDamageType, usesTraceHull,
                usesFireBullets, swepBase, soundScripts, emittedSounds, TfaSwepData.EMPTY
        );
    }

    public boolean isPresent() {
        return !luaPath.isBlank()
                || !printName.isBlank()
                || !viewModel.isBlank()
                || !worldModel.isBlank()
                || !holdType.isBlank()
                || !soundScripts.isEmpty()
                || (projectile != null && !projectile.projectileModel().isEmpty())
                || (tfa != null && (tfa.isTfa() || tfa.isMeleeFlag()
                || !tfa.meleeAttacks().isEmpty() || !tfa.vElements().isEmpty() || !tfa.wElements().isEmpty()));
    }

    /**
     * Resolves a Source soundscript name (e.g. {@code "DH2_Blade.Equip"}) case-insensitively to its
     * declared sound file paths.
     */
    public List<String> resolveSoundScript(@Nullable String scriptName) {
        if (scriptName == null || scriptName.isBlank() || soundScripts.isEmpty()) {
            return List.of();
        }
        List<String> exact = soundScripts.get(scriptName.trim().toLowerCase(Locale.ROOT));
        return exact != null ? exact : List.of();
    }

    /**
     * Parses a single Garry's Mod SWEP Lua file into {@link WeaponLuaHints}.
     */
    public static WeaponLuaHints parse(@Nullable String luaPath, @Nullable String luaText) {
        if (luaText == null || luaText.isBlank()) {
            return EMPTY;
        }
        String stripped = stripLuaComments(luaText);

        String printName = matchGroup1(STR_PRINT_NAME, stripped, "");
        String viewModel = matchGroup1(STR_VIEW_MODEL, stripped, "");
        String worldModel = matchGroup1(STR_WORLD_MODEL, stripped, "");
        String swepBase = matchGroup1(STR_BASE, stripped, "");
        if (swepBase.isBlank()) {
            swepBase = matchGroup1(STR_DEFINE_BASECLASS, stripped, "");
        }
        String holdType = matchGroup1(STR_HOLD_TYPE_PROP, stripped, "");
        if (holdType.isBlank()) {
            holdType = matchGroup1(STR_HOLD_TYPE_CALL, stripped, "");
        }
        String primaryAmmo = matchGroup1(STR_PRIMARY_AMMO, stripped, "");
        String primaryAmmoCustom = matchGroup1(STR_PRIMARY_AMMO_CUSTOM, stripped, "");
        String rawProjBased = matchGroup1(BOOL_OR_NUM_PROJECTILE_BASED, stripped, "");
        boolean hasProjBasedFlag = !rawProjBased.isEmpty();
        boolean projBased = "1".equals(rawProjBased) || "true".equalsIgnoreCase(rawProjBased);
        String projectileModel = matchGroup1(STR_PROJECTILE_MODEL, stripped, "");
        String projectileEntity = matchGroup1(STR_PROJECTILE_ENTITY, stripped, "");

        float viewModelFov = parseFloatMatch(NUM_VM_FOV, stripped, 0.0f);
        int primaryClipSize = parseIntMatch(NUM_CLIP_SIZE, stripped, 0);
        int primaryNumShots = parseIntMatch(NUM_NUM_SHOTS, stripped, 0);
        float primarySpread = parseFloatMatch(NUM_PRIMARY_SPREAD, stripped, 0.0f);
        float projectileRadius = parseFloatMatch(NUM_PROJECTILE_RADIUS, stripped, 0.0f);
        float projectileForce = parseFloatMatch(NUM_PROJECTILE_FORCE, stripped, 0.0f);
        float primaryDamage = parseFloatMatch(NUM_PRIMARY_DAMAGE, stripped, 0.0f);
        float primaryDelay = parseFloatMatch(NUM_PRIMARY_DELAY, stripped, 0.0f);
        float primaryRpm = parseFloatMatch(NUM_PRIMARY_RPM, stripped, 0.0f);
        float hitDistance = parseFloatMatch(NUM_HIT_DISTANCE, stripped, 0.0f);

        boolean useHands = parseBoolMatch(BOOL_USE_HANDS, stripped, false);
        boolean primaryAutomatic = parseBoolMatch(BOOL_PRIMARY_AUTO, stripped, false);

        boolean usesMeleeDamageType = MELEE_DMG_TYPE.matcher(stripped).find();
        boolean usesTraceHull = TRACE_HULL.matcher(stripped).find();
        boolean usesFireBullets = FIRE_BULLETS.matcher(stripped).find();

        TfaSwepData tfa = TfaSwepData.parse(stripped);
        if (hitDistance <= 0.0f && !tfa.meleeAttacks().isEmpty()) {
            float maxLen = 0.0f;
            for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                if (atk.length() > maxLen) {
                    maxLen = atk.length();
                }
            }
            if (maxLen > 0.0f) {
                hitDistance = maxLen;
            }
        }
        if (primaryDamage <= 0.0f && !tfa.meleeAttacks().isEmpty()) {
            for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                if (atk.damage() > 0.0f) {
                    primaryDamage = atk.damage();
                    break;
                }
            }
        }
        if (!usesMeleeDamageType && (tfa.isMeleeFlag() || !tfa.meleeAttacks().isEmpty())) {
            for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
                if (!atk.damageType().isEmpty() && MELEE_DMG_TYPE.matcher(atk.damageType()).find()) {
                    usesMeleeDamageType = true;
                    break;
                }
            }
        }

        Map<String, List<String>> soundScripts = parseSoundAddBlocks(stripped);
        Set<String> emittedSet = new LinkedHashSet<>();
        Matcher audioMatcher = QUOTED_AUDIO_FILE.matcher(stripped);
        while (audioMatcher.find()) {
            String raw = SourceVfs.normalize(audioMatcher.group(1));
            if (!raw.isEmpty()) {
                emittedSet.add(raw);
            }
        }
        addAudioFileIfDirect(emittedSet, tfa.primarySound());
        addAudioFileIfDirect(emittedSet, tfa.secondarySound());
        for (TfaSwepData.MeleeAttackEntry atk : tfa.meleeAttacks()) {
            addAudioFileIfDirect(emittedSet, atk.sound());
            addAudioFileIfDirect(emittedSet, atk.hitFleshSound());
            addAudioFileIfDirect(emittedSet, atk.hitWorldSound());
        }
        for (TfaSwepData.TimedSoundEvent ev : tfa.eventTable()) {
            addAudioFileIfDirect(emittedSet, ev.soundName());
        }

        ProjectileLuaMeta projectileMeta = new ProjectileLuaMeta(
                hasProjBasedFlag,
                projBased,
                projectileEntity,
                projectileModel,
                primaryAmmoCustom,
                primaryNumShots,
                primarySpread,
                projectileRadius,
                projectileForce
        );

        return new WeaponLuaHints(
                luaPath != null ? SourceVfs.normalize(luaPath) : "",
                printName,
                viewModel,
                worldModel,
                viewModelFov,
                holdType,
                useHands,
                primaryClipSize,
                primaryAmmo,
                primaryDamage,
                primaryDelay,
                primaryRpm,
                primaryAutomatic,
                hitDistance,
                usesMeleeDamageType,
                usesTraceHull,
                usesFireBullets,
                swepBase,
                soundScripts,
                List.copyOf(emittedSet),
                tfa,
                projectileMeta
        );
    }

    /**
     * Parses standalone {@code sound.Add({ ... })} blocks from non-SWEP Lua scripts
     * (such as {@code lua/autorun/weaponsound_*.lua} or {@code lua/tfa/modules/tfa_soundscripts.lua}).
     */
    public static Map<String, List<String>> parseSoundScripts(@Nullable String luaText) {
        if (luaText == null || luaText.isBlank()) {
            return Map.of();
        }
        return parseSoundAddBlocks(stripLuaComments(luaText));
    }

    /**
     * Discovers and parses the best-matching SWEP Lua file in the same {@link SourceVfs.Mount} as
     * {@code modelIdOrPath}. Resolves {@code SWEP.Base} inheritance and mount-wide {@code sound.Add} tables.
     */
    public static @Nullable WeaponLuaHints discoverForModel(@Nullable SourceVfs vfs, @Nullable String modelIdOrPath) {
        return discoverForWeapon(vfs, modelIdOrPath, null);
    }

    /**
     * Discovers and parses the best-matching SWEP Lua file for a {@code (viewmodel, worldmodel)} pair
     * in the same {@link SourceVfs.Mount} as {@code modelIdOrPath}, disambiguating variants sharing
     * a viewmodel (e.g. {@code Baseball Bat} vs {@code Metal Baseball Bat} sharing {@code c_battlebat.mdl}).
     */
    public static @Nullable WeaponLuaHints discoverForWeapon(
            @Nullable SourceVfs vfs,
            @Nullable String modelIdOrPath,
            @Nullable String worldModelIdOrPath
    ) {
        if (vfs == null || modelIdOrPath == null || modelIdOrPath.isBlank()) {
            return null;
        }
        SourceVfs.Mount mount = vfs.findMountForPath(modelIdOrPath);
        if (mount == null) {
            return null;
        }

        String mdlPath = vfs.findMdlVirtualPath(modelIdOrPath);
        String normVm = mdlPath != null ? SourceVfs.normalize(mdlPath) : SourceVfs.normalize(modelIdOrPath);
        String wmMdlPath = (worldModelIdOrPath != null && !worldModelIdOrPath.isBlank())
                ? vfs.findMdlVirtualPath(worldModelIdOrPath)
                : null;
        String normWm = wmMdlPath != null
                ? SourceVfs.normalize(wmMdlPath)
                : (worldModelIdOrPath != null ? SourceVfs.normalize(worldModelIdOrPath) : "");
        if (normWm.equals(normVm)) {
            normWm = "";
        }
        String mdlStem = extractWeaponStem(normVm);

        List<String> allLua = mount.listPathsWithSuffix(".lua");
        Map<String, List<String>> mountSoundScripts = collectMountSoundScripts(vfs, mount, allLua);
        Map<String, List<String>> externalTfaSoundScripts = collectCrossMountTfaSoundScripts(vfs, mount);

        List<WeaponLuaHints> localParsed = new ArrayList<>();
        Map<String, WeaponLuaHints> localByClass = new LinkedHashMap<>();

        for (String luaPath : allLua) {
            if (!luaPath.startsWith("lua/weapons/")) {
                continue;
            }
            byte[] bytes = vfs.readBytesFromMountOnly(mount, luaPath);
            if (bytes == null || bytes.length == 0) {
                continue;
            }
            WeaponLuaHints hints = parse(luaPath, new String(bytes, StandardCharsets.UTF_8));
            if (!hints.isPresent()) {
                continue;
            }
            localParsed.add(hints);
            String cls = extractSwepClassName(luaPath);
            if (!cls.isEmpty()) {
                localByClass.putIfAbsent(cls, hints);
            }
        }

        if (localParsed.isEmpty()) {
            return null;
        }

        List<WeaponLuaHints> resolvedList = new ArrayList<>(localParsed.size());
        int spawnableCount = 0;
        for (WeaponLuaHints raw : localParsed) {
            WeaponLuaHints resolved = resolveInheritance(raw, localByClass, vfs, new HashSet<>(), 0);
            resolvedList.add(resolved);
            if (resolved.tfa().spawnable()) {
                spawnableCount++;
            }
        }

        WeaponLuaHints bestMatch = null;
        int bestScore = Integer.MIN_VALUE;

        for (WeaponLuaHints cand : resolvedList) {
            int score = scoreCandidate(cand, normVm, normWm, mdlStem, spawnableCount);
            if (score > bestScore) {
                bestScore = score;
                bestMatch = cand;
            }
        }

        if (bestScore <= 0 || bestMatch == null) {
            return null;
        }

        // Merge soundscripts: cross-mount TFA base < mount autorun/tfa/weapons < SWEP-local
        Map<String, List<String>> mergedSounds = new LinkedHashMap<>(externalTfaSoundScripts);
        mergedSounds.putAll(mountSoundScripts);
        mergedSounds.putAll(bestMatch.soundScripts());

        return new WeaponLuaHints(
                bestMatch.luaPath(),
                bestMatch.printName(),
                bestMatch.viewModel(),
                bestMatch.worldModel(),
                bestMatch.viewModelFov(),
                bestMatch.holdType(),
                bestMatch.useHands(),
                bestMatch.primaryClipSize(),
                bestMatch.primaryAmmo(),
                bestMatch.primaryDamage(),
                bestMatch.primaryDelay(),
                bestMatch.primaryRpm(),
                bestMatch.primaryAutomatic(),
                bestMatch.hitDistance(),
                bestMatch.usesMeleeDamageType(),
                bestMatch.usesTraceHull(),
                bestMatch.usesFireBullets(),
                bestMatch.swepBase(),
                mergedSounds,
                bestMatch.emittedSounds(),
                bestMatch.tfa(),
                bestMatch.projectile()
        );
    }

    private static int scoreCandidate(
            WeaponLuaHints cand,
            String normVm,
            String normWm,
            String mdlStem,
            int spawnableCount
    ) {
        boolean hasWm = !normWm.isEmpty();
        boolean vmMatch = !normVm.isEmpty() && pathsMatchMdl(cand.viewModel(), normVm);
        boolean wmMatchOnWm = hasWm && pathsMatchMdl(cand.worldModel(), normWm);
        boolean wmMatchOnVm = !normVm.isEmpty() && pathsMatchMdl(cand.worldModel(), normVm);

        int spawnBonus = cand.tfa().spawnable() ? 20 : -20;

        if (vmMatch && wmMatchOnWm) {
            return 1000 + spawnBonus;
        }
        if (wmMatchOnWm) {
            return 800 + spawnBonus;
        }
        if (vmMatch && !hasWm) {
            // When only the shared viewmodel is selected, prefer the native variant without heavy SCK overrides
            boolean plainVm = cand.tfa().vElements().isEmpty() && cand.tfa().viewModelBoneMods().isEmpty();
            return 600 + (plainVm ? 50 : 0) + spawnBonus;
        }
        if (wmMatchOnVm) {
            return 550 + spawnBonus;
        }
        if (vmMatch) {
            return 500 + spawnBonus;
        }

        if (!mdlStem.isEmpty()) {
            String vmStem = extractWeaponStem(cand.viewModel());
            String wmStem = extractWeaponStem(cand.worldModel());
            String luaStem = extractWeaponStem(cand.luaPath());
            if (mdlStem.equals(vmStem) || mdlStem.equals(wmStem) || mdlStem.equals(luaStem)) {
                return 200 + spawnBonus;
            }
        }

        if (!normVm.isEmpty() && normVm.contains("/weapons/") && spawnableCount == 1 && cand.tfa().spawnable()) {
            return 100;
        }
        return -1;
    }

    private static WeaponLuaHints resolveInheritance(
            WeaponLuaHints child,
            Map<String, WeaponLuaHints> localByClass,
            SourceVfs vfs,
            Set<String> visited,
            int depth
    ) {
        String baseName = child.swepBase();
        if (baseName.isBlank() || depth >= MAX_BASE_INHERIT_DEPTH || !visited.add(baseName)) {
            return applyTfaImplicitDefaults(child);
        }

        WeaponLuaHints parent = null;
        WeaponLuaHints localParent = localByClass.get(baseName);
        if (localParent != null && localParent != child) {
            parent = resolveInheritance(localParent, localByClass, vfs, visited, depth + 1);
        } else {
            WeaponLuaHints crossMount = findBaseClassAcrossMounts(vfs, baseName);
            if (crossMount != null) {
                parent = resolveInheritance(crossMount, Map.of(), vfs, visited, depth + 1);
            } else {
                TfaSwepData builtin = TfaSwepData.builtInBaseDefaults(baseName);
                if (builtin != null) {
                    parent = new WeaponLuaHints(
                            "", "", "", "", 0.0f,
                            builtin.isMeleeFlag() ? "melee" : "",
                            true,
                            builtin.isMeleeFlag() ? -1 : 0,
                            builtin.isMeleeFlag() ? "none" : "",
                            0.0f, 0.0f, 0.0f, false, 0.0f,
                            builtin.isMeleeFlag(), false, false,
                            baseName, Map.of(), List.of(), builtin, ProjectileLuaMeta.EMPTY
                    );
                }
            }
        }

        if (parent == null) {
            return applyTfaImplicitDefaults(child);
        }

        TfaSwepData mergedTfa = child.tfa().inheritFrom(parent.tfa());
        String mergedPrint = !child.printName().isBlank() ? child.printName() : parent.printName();
        String mergedVm = !child.viewModel().isBlank() ? child.viewModel() : parent.viewModel();
        String mergedWm = !child.worldModel().isBlank() ? child.worldModel() : parent.worldModel();
        float mergedFov = child.viewModelFov() > 0.0f ? child.viewModelFov() : parent.viewModelFov();
        String mergedHold = !child.holdType().isBlank() ? child.holdType() : parent.holdType();
        boolean mergedHands = child.useHands() || parent.useHands();

        int mergedClip = child.primaryClipSize();
        if (mergedClip == 0) {
            if (parent.primaryClipSize() != 0) {
                mergedClip = parent.primaryClipSize();
            } else if (mergedTfa.isMeleeFlag() && child.primaryAmmo().isEmpty()) {
                mergedClip = -1;
            }
        }

        String mergedAmmo = !child.primaryAmmo().isBlank()
                ? child.primaryAmmo()
                : (!parent.primaryAmmo().isBlank() ? parent.primaryAmmo() : (mergedTfa.isMeleeFlag() ? "none" : ""));
        float mergedDmg = child.primaryDamage() > 0.0f ? child.primaryDamage() : parent.primaryDamage();
        float mergedDelay = child.primaryDelay() > 0.0f ? child.primaryDelay() : parent.primaryDelay();
        float mergedRpm = child.primaryRpm() > 0.0f ? child.primaryRpm() : parent.primaryRpm();
        boolean mergedAuto = child.primaryAutomatic() || parent.primaryAutomatic();
        float mergedDist = child.hitDistance() > 0.0f ? child.hitDistance() : parent.hitDistance();
        boolean mergedMeleeDmg = child.usesMeleeDamageType() || parent.usesMeleeDamageType();
        boolean mergedHull = child.usesTraceHull() || parent.usesTraceHull();
        boolean mergedBullets = child.usesFireBullets() || parent.usesFireBullets();

        Map<String, List<String>> mergedScripts = new LinkedHashMap<>(parent.soundScripts());
        mergedScripts.putAll(child.soundScripts());

        Set<String> mergedEmitted = new LinkedHashSet<>(parent.emittedSounds());
        mergedEmitted.addAll(child.emittedSounds());
        ProjectileLuaMeta mergedProj = child.projectile().inheritFrom(parent.projectile());

        return applyTfaImplicitDefaults(new WeaponLuaHints(
                child.luaPath(),
                mergedPrint,
                mergedVm,
                mergedWm,
                mergedFov,
                mergedHold,
                mergedHands,
                mergedClip,
                mergedAmmo,
                mergedDmg,
                mergedDelay,
                mergedRpm,
                mergedAuto,
                mergedDist,
                mergedMeleeDmg,
                mergedHull,
                mergedBullets,
                child.swepBase(),
                mergedScripts,
                List.copyOf(mergedEmitted),
                mergedTfa,
                mergedProj
        ));
    }

    private static WeaponLuaHints applyTfaImplicitDefaults(WeaponLuaHints hints) {
        TfaSwepData tfa = hints.tfa();
        if (!tfa.isMeleeFlag() && tfa.meleeAttacks().isEmpty()) {
            return hints;
        }
        int clip = hints.primaryClipSize();
        String ammo = hints.primaryAmmo();
        if (clip == 0 && (ammo.isEmpty() || ammo.equals("none"))) {
            clip = -1;
            if (ammo.isEmpty()) {
                ammo = "none";
            }
        }
        if (clip == hints.primaryClipSize() && ammo.equals(hints.primaryAmmo())) {
            return hints;
        }
        return new WeaponLuaHints(
                hints.luaPath(), hints.printName(), hints.viewModel(), hints.worldModel(),
                hints.viewModelFov(), hints.holdType(), hints.useHands(),
                clip, ammo, hints.primaryDamage(), hints.primaryDelay(), hints.primaryRpm(),
                hints.primaryAutomatic(), hints.hitDistance(), hints.usesMeleeDamageType(),
                hints.usesTraceHull(), hints.usesFireBullets(), hints.swepBase(),
                hints.soundScripts(), hints.emittedSounds(), tfa, hints.projectile()
        );
    }

    private static @Nullable WeaponLuaHints findBaseClassAcrossMounts(SourceVfs vfs, String baseClassName) {
        String lowerBase = baseClassName.trim().toLowerCase(Locale.ROOT);
        String candA = "lua/weapons/" + lowerBase + "/shared.lua";
        String candB = "lua/weapons/" + lowerBase + ".lua";
        for (SourceVfs.Mount mount : vfs.listMounts()) {
            for (String cand : new String[]{candA, candB}) {
                byte[] bytes = vfs.readBytesFromMountOnly(mount, cand);
                if (bytes != null && bytes.length > 0) {
                    WeaponLuaHints parsed = parse(cand, new String(bytes, StandardCharsets.UTF_8));
                    if (parsed.isPresent()) {
                        return parsed;
                    }
                }
            }
        }
        return null;
    }

    private static Map<String, List<String>> collectMountSoundScripts(
            SourceVfs vfs,
            SourceVfs.Mount mount,
            List<String> allLua
    ) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String luaPath : allLua) {
            if (!(luaPath.startsWith("lua/autorun/")
                    || luaPath.startsWith("lua/tfa/")
                    || luaPath.startsWith("lua/weapons/"))) {
                continue;
            }
            byte[] bytes = vfs.readBytesFromMountOnly(mount, luaPath);
            if (bytes == null || bytes.length == 0) {
                continue;
            }
            String txt = new String(bytes, StandardCharsets.UTF_8);
            if (txt.contains("sound.Add") || txt.contains("SOUND.Add")) {
                out.putAll(parseSoundScripts(txt));
            }
        }
        return out;
    }

    private static Map<String, List<String>> collectCrossMountTfaSoundScripts(
            SourceVfs vfs,
            SourceVfs.Mount ownMount
    ) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (SourceVfs.Mount m : vfs.listMounts()) {
            if (m == ownMount) {
                continue;
            }
            for (String path : m.listPathsWithSuffix(".lua")) {
                if (!(path.startsWith("lua/tfa/")
                        || (path.startsWith("lua/autorun/") && path.contains("tfa")))) {
                    continue;
                }
                byte[] bytes = vfs.readBytesFromMountOnly(m, path);
                if (bytes == null || bytes.length == 0) {
                    continue;
                }
                String txt = new String(bytes, StandardCharsets.UTF_8);
                if (txt.contains("sound.Add")) {
                    out.putAll(parseSoundScripts(txt));
                }
            }
        }
        return out;
    }

    static String extractSwepClassName(@Nullable String luaPath) {
        if (luaPath == null || luaPath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(luaPath);
        if (!norm.startsWith("lua/weapons/")) {
            return "";
        }
        String rel = norm.substring("lua/weapons/".length());
        int slash = rel.indexOf('/');
        if (slash > 0) {
            return rel.substring(0, slash);
        }
        int dot = rel.lastIndexOf('.');
        return dot > 0 ? rel.substring(0, dot) : rel;
    }

    private static void addAudioFileIfDirect(Set<String> out, @Nullable String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return;
        }
        String norm = SourceVfs.normalize(candidate);
        if (norm.endsWith(".wav") || norm.endsWith(".ogg") || norm.endsWith(".mp3")) {
            out.add(norm);
        }
    }

    private static boolean pathsMatchMdl(String luaMdl, String targetMdl) {
        if (luaMdl == null || luaMdl.isEmpty() || targetMdl == null || targetMdl.isEmpty()) {
            return false;
        }
        if (luaMdl.equals(targetMdl)) {
            return true;
        }
        if (!luaMdl.startsWith("models/") && ("models/" + luaMdl).equals(targetMdl)) {
            return true;
        }
        return !targetMdl.startsWith("models/") && luaMdl.equals("models/" + targetMdl);
    }

    static String extractWeaponStem(@Nullable String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(path);
        int slash = norm.lastIndexOf('/');
        String file = slash >= 0 ? norm.substring(slash + 1) : norm;
        int dot = file.lastIndexOf('.');
        if (dot > 0) {
            file = file.substring(0, dot);
        }
        if (file.startsWith("v_") || file.startsWith("c_") || file.startsWith("w_")) {
            file = file.substring(2);
        }
        return file;
    }

    private static Map<String, List<String>> parseSoundAddBlocks(String text) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Matcher startMatcher = SOUND_ADD_START.matcher(text);
        while (startMatcher.find()) {
            int braceOpen = startMatcher.end() - 1;
            int braceClose = findMatchingBrace(text, braceOpen);
            if (braceClose <= braceOpen) {
                continue;
            }
            String block = text.substring(braceOpen + 1, braceClose);
            String name = matchGroup1(SOUND_SCRIPT_NAME, block, "");
            if (name.isBlank()) {
                continue;
            }
            List<String> sounds = new ArrayList<>();
            Matcher tableMatcher = SOUND_FIELD_TABLE.matcher(block);
            if (tableMatcher.find()) {
                String body = tableMatcher.group(1);
                Matcher q = QUOTED_STRING.matcher(body);
                while (q.find()) {
                    String s = SourceVfs.normalize(q.group(1));
                    if (!s.isEmpty()) {
                        sounds.add(s);
                    }
                }
            } else {
                String single = matchGroup1(SOUND_FIELD_SINGLE, block, "");
                if (!single.isBlank()) {
                    sounds.add(SourceVfs.normalize(single));
                }
            }
            if (!sounds.isEmpty()) {
                result.put(name.trim().toLowerCase(Locale.ROOT), List.copyOf(sounds));
            }
        }
        return result;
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

    static String stripLuaComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        char quote = 0;
        for (int i = 0; i < n; i++) {
            char c = src.charAt(i);
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && i + 1 < n) {
                    out.append(src.charAt(++i));
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                out.append(c);
                continue;
            }
            if (c == '-' && i + 1 < n && src.charAt(i + 1) == '-') {
                if (i + 3 < n && src.charAt(i + 2) == '[' && src.charAt(i + 3) == '[') {
                    int end = src.indexOf("]]", i + 4);
                    i = end >= 0 ? end + 1 : n - 1;
                } else {
                    while (i < n && src.charAt(i) != '\n') {
                        i++;
                    }
                    if (i < n) {
                        out.append('\n');
                    }
                }
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String matchGroup1(Pattern pattern, String text, String fallback) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).trim() : fallback;
    }

    private static float parseFloatMatch(Pattern pattern, String text, float fallback) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return fallback;
        }
        try {
            float parsed = Float.parseFloat(m.group(1));
            return Float.isFinite(parsed) ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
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

    private static boolean parseBoolMatch(Pattern pattern, String text, boolean fallback) {
        Matcher m = pattern.matcher(text);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : fallback;
    }

    private static Map<String, List<String>> immutableSoundMap(@Nullable Map<String, List<String>> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> copy = new LinkedHashMap<>(input.size());
        for (Map.Entry<String, List<String>> entry : input.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null && !entry.getValue().isEmpty()) {
                copy.put(entry.getKey().trim().toLowerCase(Locale.ROOT), List.copyOf(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
