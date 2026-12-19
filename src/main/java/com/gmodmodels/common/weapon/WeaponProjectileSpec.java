package com.gmodmodels.common.weapon;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the ammunition/projectile specification for a ranged GMod weapon from its SWEP Lua
 * metadata, referenced {@code lua/entities/*.lua} projectile entity definitions (including {@code ENT.Base}
 * inheritance), and mounted Source VFS projectile {@code .mdl} assets, falling back cleanly to
 * category-appropriate default 3D GMod projectiles when an addon provides none.
 *
 * <p>100% dedicated-server safe (pure Java, zero client/Minecraft rendering imports).
 */
public record WeaponProjectileSpec(
        ProjectileKind kind,
        String projectileModelId,
        String ammoType,
        String projectileEntityClass,
        float speed,
        float gravity,
        int pelletCount,
        float spreadDeg,
        boolean explosive,
        float explosionRadius,
        float modelScale,
        String explosionSoundPath
) {

    /**
     * Semantic archetype of a ranged weapon's projectile, driving ballistics, hit effects,
     * fallback audio, and default 3D procedural visuals when no addon {@code .mdl} exists.
     */
    public enum ProjectileKind {
        BULLET("Bullet"),
        HEAVY_BULLET("Heavy Round"),
        SHOTGUN_PELLET("Buckshot"),
        ROCKET("Rocket"),
        GRENADE("Grenade"),
        BOLT("Bolt"),
        ENERGY("Energy Bolt");

        private static final ProjectileKind[] VALUES = values();
        private final String displayLabel;

        ProjectileKind(String displayLabel) {
            this.displayLabel = displayLabel;
        }

        public String displayLabel() {
            return displayLabel;
        }

        public String translationKey() {
            return "tooltip.gmodmodels.weapon.projectile." + name().toLowerCase(Locale.ROOT);
        }

        public net.minecraft.network.chat.Component translatedLabel() {
            return net.minecraft.network.chat.Component.translatable(translationKey());
        }

        public boolean isBullet() {
            return this == BULLET || this == HEAVY_BULLET || this == SHOTGUN_PELLET;
        }

        public static ProjectileKind byOrdinal(int ord) {
            return (ord >= 0 && ord < VALUES.length) ? VALUES[ord] : BULLET;
        }
    }

    public static final WeaponProjectileSpec DEFAULT_BULLET = new WeaponProjectileSpec(
            ProjectileKind.BULLET,
            "",
            "",
            "",
            4.2f,
            0.008f,
            1,
            0.6f,
            false,
            0.0f,
            1.0f,
            ""
    );

    private static final int MAX_ENTITY_BASE_DEPTH = 4;

    private static final Pattern ENT_BASE = Pattern.compile(
            "\\bENT\\.Base\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENT_PROJ_MODEL = Pattern.compile(
            "(?:\\bENT\\.(?:ProjectileModel|Model)|:SetModel)\\s*(?:=|\\()\\s*(?:Model\\s*\\(\\s*)?[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENT_AFFECTED_BY_GRAVITY = Pattern.compile(
            "\\bENT\\.AffectedByGravity\\s*=\\s*(true|false)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENT_GRAVITY_MULT = Pattern.compile(
            "\\bENT\\.GravityMult\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENT_EXPLOSION_SOUND = Pattern.compile(
            "\\bENT\\.ExplosionSound\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENT_RADIUS = Pattern.compile(
            "\\bENT\\.(?:BlastRadius|Radius|ExplosionRadius)\\s*=\\s*(-?\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);

    private record EntityProjectileMeta(
            String baseClass,
            String modelPath,
            @Nullable Boolean affectedByGravity,
            float gravityMult,
            String explosionSound,
            float radius
    ) {
        static final EntityProjectileMeta EMPTY = new EntityProjectileMeta("", "", null, 0.0f, "", 0.0f);

        EntityProjectileMeta inheritFrom(@Nullable EntityProjectileMeta parent) {
            if (parent == null) {
                return this;
            }
            return new EntityProjectileMeta(
                    this.baseClass,
                    !this.modelPath.isEmpty() ? this.modelPath : parent.modelPath,
                    this.affectedByGravity != null ? this.affectedByGravity : parent.affectedByGravity,
                    this.gravityMult > 0.0f ? this.gravityMult : parent.gravityMult,
                    !this.explosionSound.isEmpty() ? this.explosionSound : parent.explosionSound,
                    this.radius > 0.0f ? this.radius : parent.radius
            );
        }
    }

    public WeaponProjectileSpec {
        kind = kind != null ? kind : ProjectileKind.BULLET;
        projectileModelId = projectileModelId != null ? projectileModelId.trim() : "";
        ammoType = ammoType != null ? ammoType.trim().toLowerCase(Locale.ROOT) : "";
        projectileEntityClass = projectileEntityClass != null ? projectileEntityClass.trim().toLowerCase(Locale.ROOT) : "";
        speed = Float.isFinite(speed) && speed > 0.1f ? Math.min(8.0f, speed) : 4.2f;
        gravity = Float.isFinite(gravity) && gravity >= 0.0f ? Math.min(0.25f, gravity) : 0.008f;
        pelletCount = Math.max(1, Math.min(16, pelletCount));
        spreadDeg = Float.isFinite(spreadDeg) && spreadDeg >= 0.0f ? Math.min(15.0f, spreadDeg) : 0.6f;
        explosionRadius = explosive && Float.isFinite(explosionRadius) && explosionRadius > 0.0f
                ? Math.min(6.5f, explosionRadius)
                : 0.0f;
        modelScale = Float.isFinite(modelScale) && modelScale > 0.05f ? Math.min(4.0f, modelScale) : 1.0f;
        explosionSoundPath = explosionSoundPath != null ? SourceVfs.normalize(explosionSoundPath) : "";
    }

    public boolean hasCustomModel() {
        return !projectileModelId.isEmpty();
    }

    /**
     * Divides {@code totalRangedDamage} evenly across {@link #pelletCount()} (with a floor of {@code 0.25}).
     */
    public float perProjectileDamage(float totalRangedDamage) {
        float clamped = GModWeaponConfig.clampRangedDamage(totalRangedDamage);
        return Math.max(0.25f, clamped / Math.max(1, pelletCount));
    }

    /**
     * Concise display label used in weapon tooltips.
     */
    public String shortDisplayName() {
        if (hasCustomModel()) {
            String shortModel = shortModelName(projectileModelId);
            return shortModel.isEmpty() ? kind.displayLabel() : kind.displayLabel() + " (" + shortModel + ")";
        }
        if (pelletCount > 1) {
            return kind.displayLabel() + " x" + pelletCount;
        }
        return kind.displayLabel();
    }

    /**
     * Localized projectile label component used in weapon tooltips.
     */
    public net.minecraft.network.chat.Component shortDisplayComponent() {
        net.minecraft.network.chat.Component label = kind.translatedLabel();
        if (hasCustomModel()) {
            String shortModel = shortModelName(projectileModelId);
            if (!shortModel.isEmpty()) {
                return net.minecraft.network.chat.Component.literal("")
                        .append(label)
                        .append(net.minecraft.network.chat.Component.literal(" (" + shortModel + ")"));
            }
        }
        if (pelletCount > 1) {
            return net.minecraft.network.chat.Component.literal("")
                    .append(label)
                    .append(net.minecraft.network.chat.Component.literal(" x" + pelletCount));
        }
        return label;
    }

    /**
     * Resolves projectile specification through {@link ISourceModelManager}.
     */
    public static WeaponProjectileSpec resolve(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId
    ) {
        if (manager == null) {
            return resolve((SourceVfs) null, modelId, worldModelId, null);
        }
        SourceVfs vfs = manager.getVfs();
        WeaponLuaHints hints = (modelId != null && !modelId.isBlank())
                ? manager.getWeaponLuaHints(modelId, worldModelId)
                : null;
        return resolve(vfs, modelId, worldModelId, hints);
    }

    /**
     * Pure deterministic resolution directly against {@link SourceVfs} and parsed {@link WeaponLuaHints}.
     */
    public static WeaponProjectileSpec resolve(
            @Nullable SourceVfs vfs,
            @Nullable String modelId,
            @Nullable String worldModelId,
            @Nullable WeaponLuaHints hints
    ) {
        WeaponLuaHints safeHints = hints != null ? hints : WeaponLuaHints.EMPTY;
        WeaponLuaHints.ProjectileLuaMeta projMeta = safeHints.projectile();

        boolean primaryIsProjectileEntity = projMeta.hasProjectileBasedFlag()
                ? projMeta.projectileBased()
                : (!projMeta.projectileEntity().isEmpty() || !projMeta.projectileModel().isEmpty());

        String primaryEntityClass = primaryIsProjectileEntity ? projMeta.projectileEntity() : "";
        String directProjModel = primaryIsProjectileEntity ? projMeta.projectileModel() : "";

        EntityProjectileMeta entityMeta = EntityProjectileMeta.EMPTY;
        if (primaryIsProjectileEntity && !primaryEntityClass.isEmpty() && vfs != null) {
            SourceVfs.Mount preferredMount = resolvePreferredMount(vfs, modelId, worldModelId);
            entityMeta = resolveEntityLuaMeta(vfs, preferredMount, primaryEntityClass, new HashSet<>(), 0);
        }

        String primaryAmmo = safeHints.primaryAmmo();
        String ammoCustom = projMeta.primaryAmmoCustom();
        String effectiveAmmo = !primaryAmmo.isEmpty() && !"none".equals(primaryAmmo) ? primaryAmmo : ammoCustom;
        if ("none".equals(effectiveAmmo)) {
            effectiveAmmo = "";
        }

        String candidateModelPath = !directProjModel.isEmpty() ? directProjModel : entityMeta.modelPath();

        ProjectileKind kind = classifyProjectileKind(
                primaryAmmo,
                ammoCustom,
                primaryEntityClass,
                candidateModelPath,
                safeHints.holdType(),
                modelId,
                worldModelId,
                projMeta.primaryNumShots(),
                projMeta.hasProjectileBasedFlag(),
                projMeta.projectileBased()
        );

        // Resolve custom .mdl in VFS only if the actual asset exists (never produce an ERROR model!)
        String resolvedModelId = resolveExistingModelId(vfs, modelId, worldModelId, candidateModelPath);
        if (resolvedModelId.isEmpty()
                && (kind == ProjectileKind.ROCKET || kind == ProjectileKind.GRENADE || kind == ProjectileKind.BOLT)) {
            resolvedModelId = findFallbackMountProjectileModelId(vfs, modelId, worldModelId, kind);
        }

        float speed;
        float gravity;
        int pellets = 1;
        float spreadDeg;
        boolean explosive = false;
        float radius = 0.0f;

        switch (kind) {
            case ROCKET -> {
                speed = 1.65f;
                gravity = (entityMeta.affectedByGravity() != null && entityMeta.affectedByGravity())
                        ? 0.015f * Math.max(0.5f, Math.min(3.0f, entityMeta.gravityMult() > 0.0f ? entityMeta.gravityMult() : 1.0f))
                        : 0.0f;
                spreadDeg = 0.35f;
                explosive = true;
                float rawRad = projMeta.projectileRadius() > 0.0f ? projMeta.projectileRadius() : entityMeta.radius();
                radius = rawRad > 0.0f ? Math.max(2.0f, Math.min(6.0f, rawRad * 0.65f)) : 4.0f;
            }
            case GRENADE -> {
                speed = 1.35f;
                float mult = entityMeta.gravityMult() > 0.0f ? Math.max(0.5f, Math.min(2.5f, entityMeta.gravityMult())) : 1.0f;
                gravity = (entityMeta.affectedByGravity() != null && !entityMeta.affectedByGravity())
                        ? 0.01f
                        : 0.045f * mult;
                spreadDeg = 0.6f;
                explosive = true;
                float rawRad = projMeta.projectileRadius() > 0.0f ? projMeta.projectileRadius() : entityMeta.radius();
                radius = rawRad > 0.0f ? Math.max(2.0f, Math.min(6.0f, rawRad * 0.65f)) : 3.5f;
            }
            case BOLT -> {
                speed = 3.2f;
                gravity = 0.025f;
                spreadDeg = 0.25f;
            }
            case ENERGY -> {
                speed = 4.0f;
                gravity = 0.0f;
                spreadDeg = 0.35f;
            }
            case SHOTGUN_PELLET -> {
                speed = 3.6f;
                gravity = 0.014f;
                pellets = projMeta.primaryNumShots() > 1 ? projMeta.primaryNumShots() : 6;
                spreadDeg = 4.2f;
            }
            case HEAVY_BULLET -> {
                speed = 5.4f;
                gravity = 0.004f;
                spreadDeg = 0.2f;
            }
            case BULLET -> {
                speed = 4.2f;
                gravity = 0.008f;
                spreadDeg = 0.6f;
            }
            default -> {
                speed = 4.2f;
                gravity = 0.008f;
                spreadDeg = 0.6f;
            }
        }

        if (projMeta.primarySpread() > 0.0f) {
            if (kind == ProjectileKind.SHOTGUN_PELLET) {
                spreadDeg = clamp(projMeta.primarySpread() * 65.0f, 2.0f, 9.0f);
            } else {
                spreadDeg = clamp(projMeta.primarySpread() * 12.0f, 0.15f, 3.5f);
            }
        }

        String explosionSound = "";
        if (!entityMeta.explosionSound().isEmpty() && vfs != null) {
            SourceVfs.Mount preferred = resolvePreferredMount(vfs, modelId, worldModelId);
            String cleaned = entityMeta.explosionSound().startsWith("sound/")
                    ? entityMeta.explosionSound()
                    : "sound/" + entityMeta.explosionSound();
            if (vfs.exists(cleaned, preferred)) {
                explosionSound = cleaned;
            }
        }

        return new WeaponProjectileSpec(
                kind,
                resolvedModelId,
                effectiveAmmo,
                primaryEntityClass,
                speed,
                gravity,
                pellets,
                spreadDeg,
                explosive,
                radius,
                1.0f,
                explosionSound
        );
    }

    private static ProjectileKind classifyProjectileKind(
            String primaryAmmo,
            String ammoCustom,
            String entityClass,
            String projModel,
            String holdType,
            @Nullable String modelId,
            @Nullable String worldModelId,
            int numShots,
            boolean hasProjBasedFlag,
            boolean projBased
    ) {
        String ammoSignals = (primaryAmmo + " " + ammoCustom + " " + entityClass + " " + projModel).toLowerCase(Locale.ROOT);
        String nameSignals = ((modelId != null ? modelId : "") + " " + (worldModelId != null ? worldModelId : "")
                + " " + holdType).toLowerCase(Locale.ROOT);
        String combined = ammoSignals + " " + nameSignals;

        if (containsWordOrSub(ammoSignals, "rpg", "rocket", "missile", "panzer", "at4")
                || containsWordOrSub(nameSignals, "rpg", "rlx", "bazooka", "launcher", "panzer")) {
            return ProjectileKind.ROCKET;
        }

        boolean bulletPrimaryOverride = hasProjBasedFlag && !projBased && !primaryAmmo.isEmpty() && !"none".equals(primaryAmmo);
        if (!bulletPrimaryOverride && (containsWordOrSub(ammoSignals, "smg1_grenade", "mp5_grenade", "grenade", "40mm", "20mm", "thumper")
                || containsWordOrSub(nameSignals, "m79", "m32", "thumper", "grenade_launcher", "glauncher"))) {
            return ProjectileKind.GRENADE;
        }

        if (containsWordOrSub(combined, "xbowbolt", "crossbow", "bolt", "arrow", "bow")) {
            return ProjectileKind.BOLT;
        }
        if (containsWordOrSub(combined, "ar2altfire", "plasma", "laser", "blaster", "railgun", "gauss", "ion", "energy")) {
            return ProjectileKind.ENERGY;
        }
        if (numShots >= 3 || containsWordOrSub(combined, "buckshot", "shotgun", "shotty", "spas", "jackhammer", "xm1014")) {
            return ProjectileKind.SHOTGUN_PELLET;
        }
        if (containsWordOrSub(ammoSignals, "sniper", "sniperround", "sniperpenetratedround", "357", "50cal")
                || containsWordOrSub(nameSignals, "aw50", "awp", "sniper", "barrett", "scout", "deagle", "357", "magnum", "revolver")) {
            return ProjectileKind.HEAVY_BULLET;
        }
        return ProjectileKind.BULLET;
    }

    private static EntityProjectileMeta resolveEntityLuaMeta(
            SourceVfs vfs,
            @Nullable SourceVfs.Mount preferredMount,
            String entityClass,
            Set<String> visited,
            int depth
    ) {
        if (entityClass.isEmpty() || depth >= MAX_ENTITY_BASE_DEPTH || !visited.add(entityClass)) {
            return EntityProjectileMeta.EMPTY;
        }
        String rawLua = readEntityLuaText(vfs, preferredMount, entityClass);
        if (rawLua == null || rawLua.isBlank()) {
            return EntityProjectileMeta.EMPTY;
        }
        String stripped = WeaponLuaHints.stripLuaComments(rawLua);

        String baseClass = matchGroup1(ENT_BASE, stripped).toLowerCase(Locale.ROOT);
        String rawModel = matchGroup1(ENT_PROJ_MODEL, stripped);
        String normModel = (!rawModel.isEmpty() && !"none".equalsIgnoreCase(rawModel) && !"nil".equalsIgnoreCase(rawModel))
                ? SourceVfs.normalize(rawModel)
                : "";

        Boolean affectedByGrav = null;
        Matcher mGrav = ENT_AFFECTED_BY_GRAVITY.matcher(stripped);
        if (mGrav.find()) {
            affectedByGrav = Boolean.parseBoolean(mGrav.group(1));
        }

        float gravMult = parseFloatMatch(ENT_GRAVITY_MULT, stripped);
        String expSound = SourceVfs.normalize(matchGroup1(ENT_EXPLOSION_SOUND, stripped));
        float radius = parseFloatMatch(ENT_RADIUS, stripped);

        EntityProjectileMeta self = new EntityProjectileMeta(baseClass, normModel, affectedByGrav, gravMult, expSound, radius);
        if (!baseClass.isEmpty() && !"base_anim".equals(baseClass) && !"base_entity".equals(baseClass)) {
            EntityProjectileMeta parent = resolveEntityLuaMeta(vfs, preferredMount, baseClass, visited, depth + 1);
            return self.inheritFrom(parent);
        }
        return self;
    }

    private static @Nullable String readEntityLuaText(
            SourceVfs vfs,
            @Nullable SourceVfs.Mount preferredMount,
            String entityClass
    ) {
        String[] candidates = {
                "lua/entities/" + entityClass + ".lua",
                "lua/entities/" + entityClass + "/shared.lua",
                "lua/entities/" + entityClass + "/init.lua"
        };
        for (String cand : candidates) {
            byte[] bytes = vfs.readBytes(cand, preferredMount);
            if (bytes != null && bytes.length > 0) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static String resolveExistingModelId(
            @Nullable SourceVfs vfs,
            @Nullable String weaponModelId,
            @Nullable String worldModelId,
            @Nullable String candidatePath
    ) {
        if (vfs == null || candidatePath == null || candidatePath.isBlank()) {
            return "";
        }
        String norm = SourceVfs.normalize(candidatePath);
        if (!norm.endsWith(".mdl")) {
            return "";
        }
        // Prefer mount owning the weapon so identical projectile filenames across mounts don't collide
        SourceVfs.Mount preferredMount = resolvePreferredMount(vfs, weaponModelId, worldModelId);
        if (preferredMount != null) {
            String mountCand = norm.startsWith("models/") ? norm : "models/" + norm;
            if (preferredMount.exists(mountCand)) {
                for (String p : preferredMount.listMdlPaths()) {
                    if (p.equalsIgnoreCase(mountCand)) {
                        SourceVfs.ModelEntry entry = vfs.findModel(p);
                        if (entry != null) {
                            return entry.descriptor().modelId();
                        }
                    }
                }
            }
        }
        SourceVfs.ModelEntry entry = vfs.findModel(norm);
        return entry != null ? entry.descriptor().modelId() : "";
    }

    private static String findFallbackMountProjectileModelId(
            @Nullable SourceVfs vfs,
            @Nullable String modelId,
            @Nullable String worldModelId,
            ProjectileKind kind
    ) {
        if (vfs == null) {
            return "";
        }
        String ownerId = (modelId != null && !modelId.isBlank()) ? modelId : worldModelId;
        if (ownerId == null || ownerId.isBlank()) {
            return "";
        }
        List<String> paths = vfs.listPathsInSameMount(ownerId, ".mdl");
        if (paths.isEmpty()) {
            return "";
        }
        String bestPath = null;
        int bestScore = 0;
        for (String path : paths) {
            String lower = path.toLowerCase(Locale.ROOT);
            String file = fileNameOf(lower);
            if (file.startsWith("v_") || file.startsWith("c_") || file.startsWith("w_")
                    || file.startsWith("ammo_") || file.contains("pickup")
                    || file.contains("shell") || file.startsWith("mag_")) {
                continue;
            }
            int score = 0;
            if (lower.contains("/projectiles/") || lower.contains("/projectile/")) {
                score += 50;
            }
            switch (kind) {
                case ROCKET -> {
                    if (file.contains("rocket") || file.contains("missile")) {
                        score += 100;
                    }
                }
                case GRENADE -> {
                    if (file.contains("grenade") || file.contains("40mm") || file.contains("20mm")) {
                        score += 100;
                    }
                }
                case BOLT -> {
                    if (file.contains("bolt") || file.contains("arrow")) {
                        score += 100;
                    }
                }
                default -> {
                    // Only resolve mount-fallback 3D MDLs for distinct physical projectiles (rockets/grenades/bolts)
                }
            }
            if (score > bestScore && score >= 100) {
                bestScore = score;
                bestPath = path;
            }
        }
        if (bestPath == null) {
            return "";
        }
        SourceVfs.ModelEntry entry = vfs.findModel(bestPath);
        return entry != null ? entry.descriptor().modelId() : "";
    }

    private static @Nullable SourceVfs.Mount resolvePreferredMount(
            SourceVfs vfs,
            @Nullable String modelId,
            @Nullable String worldModelId
    ) {
        if (modelId != null && !modelId.isBlank()) {
            SourceVfs.Mount m = vfs.findMountForPath(modelId);
            if (m != null) {
                return m;
            }
        }
        if (worldModelId != null && !worldModelId.isBlank()) {
            return vfs.findMountForPath(worldModelId);
        }
        return null;
    }

    private static boolean containsWordOrSub(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static String matchGroup1(Pattern pat, String text) {
        Matcher m = pat.matcher(text);
        return m.find() ? m.group(1).trim() : "";
    }

    private static float parseFloatMatch(Pattern pat, String text) {
        Matcher m = pat.matcher(text);
        if (!m.find()) {
            return 0.0f;
        }
        try {
            float v = Float.parseFloat(m.group(1));
            return Float.isFinite(v) && v > 0.0f ? v : 0.0f;
        } catch (NumberFormatException ignored) {
            return 0.0f;
        }
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    private static String fileNameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String shortModelName(String modelId) {
        int slash = modelId.lastIndexOf('/');
        String name = slash >= 0 ? modelId.substring(slash + 1) : modelId;
        if (name.endsWith(".mdl")) {
            name = name.substring(0, name.length() - 4);
        }
        return name.replace('_', ' ');
    }
}
