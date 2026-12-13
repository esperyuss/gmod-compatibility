# GMod Models — Detailed Architecture Reference

> Companion deep-dive to root `AGENTS.md`. Read the relevant section before making structural changes to a subsystem.

---

## 1. Module Bootstrapping & Cross-Side Bridges

Entry points:
- `com.gmodmodels.GModModelsMod` (`@Mod("gmodmodels")`): Registers `ModClientConfig.SPEC`, then initializes:
  1. `SourceModuleBootstrap.init()` -> creates and registers `SourceModelManager` in `SourceModelRegistry`.
  2. `AnimationModuleBootstrap.init()` -> creates and registers `GModAnimationService` in `AnimationServiceRegistry`.
  3. `CommonModuleBootstrap.init(modBus)` -> registers `ModDataComponents`, `ModAttachments`, `ModEntities`, `ModItems`, `ModCreativeTabs`.
- `com.gmodmodels.client.GModModelsClientMod` (`@Mod(dist = Dist.CLIENT)`): Registers NeoForge `IConfigScreenFactory`.
- `com.gmodmodels.client.render.GModRenderEvents` (`@EventBusSubscriber(Dist.CLIENT)`): Hooks client lifecycle, entity/player/hand rendering, registers `SourceModelRenderer` into `ClientRendererRegistry` and client bridge into `GModClientBridgeRegistry`.

**Cross-side pattern:** Server/common code (`ModNetworking`, entities, items) NEVER references client classes directly; it invokes `ClientRendererRegistry.get()` or `GModClientBridgeRegistry.get()` (which return `null` on dedicated servers).

---

## 2. Subsystem Catalog

### 2.1 `com.gmodmodels.api` (Frozen Contracts)
- `ModelAppearanceConfig`: Immutable record + `Codec` for active model ID, skin, scale (clamped `[0.1, 5.0]`), flex weights (`[0, 1]`), bodygroups, player color RGB, pose mode (`AUTO`, `A_POSE`, `T_POSE`, `SEQUENCE`, etc.), sequence name, yaw offset, look-at-player, frozen flag.
- `GModWeaponConfig`: Immutable weapon item configuration (model ID, category override, damage, attack/fire speed, scale, offsets, animation overrides).
- `SourceModelDescriptor`, `SourceModelMetadata`, `SourceSequenceMeta`, `SourceSequenceEvent`: Lightweight catalog & sequence metadata.
- `EntityAnimInput`, `ModelPoseResult`: Animation solver input/output (`skinningMatrices`, `worldBoneMatrices`, `resolvedFlexWeights`, attachment matrix helper).
- `EmoteDefinition`, `WeaponAnimSlot`, `WeaponCategory`: Shared enums/records.
- `ISourceModelManager`, `IAnimationService`, `IGModModelEntity`, `SourceModelRegistry`, `AnimationServiceRegistry`: Service contracts & registries.

### 2.2 `com.gmodmodels.source` (Source Engine Asset Loader)
Data flow:
```text
gmod_models/ (loose, folders, .gma, .bin) + Steam VPKs
  -> SourceVfs (case-insensitive '/' normalized mounts)
  -> SourceModelManager.loadModel()
       ├── MdlParser (.mdl v44-v49: bones, jiggle bones, bodyparts, meshes, flexes, eyeballs, attachments, sequences, $includemodel, .ani)
       ├── VvdParser (.vvd v4: LOD0 fixups, positions, normals, tangents, UVs, bone weights)
       ├── VtxParser (.dx90.vtx / .dx80.vtx / .vtx: strip groups & triangle topology)
       ├── VmtParser (.vmt KeyValues, Patch inheritance, DX9 fallbacks, PlayerColor, Eyes/EyeRefract, Refract nodraw)
       ├── VtfParser (.vtf v7.1-v7.5 -> RGBA8888 + clampS/clampT) + SourceStockTextures
       └── SourceEyeballProjection (bone-local mstudioeyeball_t -> bind-pose projU/projV/projFwd)
  -> LoadedSourceModel
```

Key files:
- `vfs/SourceVfs.java`: Mounts built-in virtual models (`builtin:gmod_test_dummy`, `builtin:physics_ball`, `builtin:physics_dice`, `builtin:physics_barrel`), loose folders, `.gma` archives (`gma/GmaArchive.java`), Workshop `.bin` LZMA archives (`gma/WorkshopBinExtractor.java`, `gma/WorkshopGmaImporter.java`), and Steam `.vpk` archives (`vpk/VpkArchive.java`, `vpk/SteamSourceLocator.java`).
- `mdl/MdlParser.java`: Parses StudioMDL v44–v49 headers, `mstudiobone_t` + `mstudiojigglebone_t`, `mstudiobodyparts_t` -> `mstudiomodel_t` -> `mstudiomesh_t` (including `materialtype` & `materialparam` for eyeballs) + `mstudioeyeball_t`, flexes (`mstudioflex_t`, `mstudiovertanim_t`), skin families, attachments, `$includemodel`, and compressed animation frames (Quat48/48S/64, Vec48, RLE, frame-anim, `.ani`).
- `model/SourceEyeballProjection.java`: Computes bind-pose planar iris projection planes from `mstudioeyeball_t` (`org`, `zoffset`, `up`, `forward`, `iris_scale`) and `inv(bone.poseToBone())`.
- `model/CanonicalValveBipedBind.java`: Canonical HL2/GMod ValveBiped bind transforms to repair animation-only MDLs (e.g., wOS DynaBase packs) with zeroed bone headers.
- `vmt/VmtParser.java` & `model/SourceMaterial.java`: Parses shader parameters (`VertexLitGeneric`, `UnlitGeneric`, `Eyes`, `EyeRefract`, `Refract`, `Patch`), stores separate `baseTexture` and `irisTexture`, and exposes `isEyesShader()`, `isEyeRefractShader()`, `isEyeShader()`, `isUnlit()`, `isInvisible()`.
- `builtin/BuiltinTestModelGenerator.java` & `BuiltinPhysicsPropsGenerator.java`: Procedural built-in models for zero-setup testing.

### 2.3 `com.gmodmodels.animation` (Pure-JOML Animation & Retargeting)
- `GModAnimationService`: Entry point implementing `IAnimationService`; evaluates sequence playback, procedural locomotion, transitions (`AnimationTransitionSettings`, `ProceduralBlendWeights`), facial flexes (`FlexEvaluator`), and `JiggleBoneSimulator`.
- `SkeletonSolver`: Computes `worldBoneMatrices` and `skinningMatrices = worldBone * poseToBone` using root basis `rotateY(rootYawOffsetDeg - yawOffsetDeg) * rotateX(-PI/2) * scale(...)`.
- `MdlSequencePlayer`: Evaluates Source MDL keyframe sequences with looping, events, and crossfading.
- `ValveBipedMapper` & `ProceduralValveBipedAnimator`: Maps arbitrary Source skeletons to ValveBiped semantics and generates procedural walk/sprint/jump/crouch/swim/elytra/sit/held-item animations.
- `EmoteRetargeter`: Retargets external emote MDL sequences (ActMod / wOS DynaBase) onto arbitrary playermodels (or vanilla Minecraft limbs).
- `FirstPersonWeaponArms` & `WeaponArmRetargeter` & `SourceHandAttachmentResolver`:
  - Masks weapon-baked arms/hands/gloves/sleeves on `v_*` and `c_*` weapon models (`BakedArmMask`).
  - Solves equipped Source playermodel arms into camera space anchored to weapon hands/forearms.
  - Resolves hand grip attachments for holding vanilla Minecraft items/blocks.
- `WeaponAnimPlaybackState`: Tracks active weapon animation slot (`IDLE`, `DRAW`, `ATTACK`, `RELOAD`, `INSPECT`, `BLOCK`, `LUNGE`, `HOLSTER`, `CUSTOM`) and blend timing.
- `RagdollLimbPhysics`: Pure-JOML articulated limb simulation for grabbed/ragdolled Minecraft mobs.

### 2.4 `com.gmodmodels.client` (Rendering, GUI, Input & Audio)
- **Rendering (`client/render/`):**
  - `SourceModelRenderer`: Primary renderer for world entities, players, GUI 3D previews (`renderGuiPreviewWithEmote`), and first-person arms. Routes between:
    1. **GLSL 330 pipeline:** `SourceShaderProgram` (`gmod_source.vsh` + `gmod_source.fsh`), `GpuMeshCache` (per-mesh VAO/VBO/EBO with dynamic flex VBO updates + arm-subset/bone-excluded EBOs), `SourceTextureManager` (GL texture cache + clamped iris texture cache), guarded by `GlStateGuard` and `PixelUnpackGuard`.
    2. **Blaze3D / Iris fallback:** CPU flex morph + CPU skinning -> `VertexConsumer` degenerate quads (`Blaze3DMeshUtil`), Minecraft `DynamicTexture` cache (`SourceTextureManager`), controlled by `RenderPassPolicy` and `IrisCompat`.
  - `GModRenderEvents`: Client NeoForge event subscriber (player rendering, first-person hand/weapon rendering, shadow pass gating).
  - `GModWeaponRenderer` & `GModWeaponItemRenderer` & `GModVanillaArmPose`: Renders GMod weapons in 1st/3rd person and inventory/GUI, combining weapon viewmodel + masked arms + player arms (Source or vanilla).
  - `GModEntityRenderer`, `GModProjectileRenderer`, `MobRagdollRenderer`, `VanillaEmotePlayerRenderer`, `GravityBeamRenderer`, `ErrorModelRenderer`.
- **GUI (`client/gui/`):**
  - `GModModelScreen` (`G`): Model/weapon/emote catalog tree (`ModelTreeBuilder`), custom folders, skins, bodygroups, flexes, PlayerColor, scale/rotation, live 3D preview.
  - `EmoteWheelScreen` (`K`): 8-slot emote wheel + full library browser + thumbnail icons (`EmoteIconCache`).
  - `WorkshopImportScreen`: Non-destructive importer from Steam `workshop/content/4000` into `gmod_models/`.
- **Controllers & Audio:**
  - `client/emote/ClientEmoteController`, `EmoteCameraController` (360° orbit / 1st-person emote camera).
  - `client/weapon/ClientWeaponAnimController`.
  - `client/ragdoll/ClientMobRagdollController`.
  - `client/input/GModClientInputEvents`, `GravityClientSmoothing`.
  - `client/sound/ClientSourceAudioPlayer` (WAV/OGG/MP3 via JLayer).

### 2.5 `com.gmodmodels.common` (Gameplay, Physics, Weapons, Emotes & Networking)
- **Registries (`common/registry/`):** `ModEntities` (`GModFigureEntity`, `GModProjectileEntity`), `ModItems` (`GModToolgunItem`, `GModGravityGunItem`, `GModWeaponItem`), `ModAttachments` (player appearance attachment), `ModDataComponents` (item config components), `ModCreativeTabs`.
- **Physics (`common/physics/`):** `ModelPhysicsAnalyzer` classifies mesh geometry into `PhysicsShapeType` (`SPHERE`, `BOX`, `CYLINDER`, `CAPSULE`, `CONVEX_POLYHEDRON`, `HUMANOID`); `RigidBodyPhysicsEngine` + `MinecraftVoxelCollider` simulate rolling, bouncing, friction, and world collision.
- **Gravity Gun & Ragdolls:** `GravityGunManager`, `GravityGunPhysics`, `GravityBeamTracker`, `MobRagdollManager` (no fall damage while ragdolled, auto-recovery after 2.5s stationary).
- **Weapons (`common/weapon/`):** `WeaponClassifier` (melee vs ranged), `WeaponLuaHints` & `TfaSwepData` (Lua SWEP/TFA parsing), `WeaponAnimationMap`, `WeaponProjectileSpec` (custom projectile speed/gravity/spread/model/damage), `GModWeaponCombatEvents` (melee attack, 70% block, lunge `N`, rapid ranged fire).
- **Emotes (`common/emote/`):** `EmoteCatalog`, `ActModLuaParser`, `WosDynaBaseParser` (supports `[wOS] DynaBase` pack `2916561591`).
- **Networking (`common/network/ModNetworking.java`):** Custom payload codecs/handlers syncing player appearance, figure spawn/edit/despawn, Gravity Gun actions, per-hand weapon animations (with late-joiner/tracker replay), and active emotes (dedicated-server safe without requiring `.gma` files on server).
- **Commands (`common/command/ModCommands.java`):** `/gmodmodel ...` commands.

### 2.6 `com.gmodmodels.config` & `com.gmodmodels.datagen`
- `ModClientConfig`: NeoForge client config spec (rendering fallbacks, shadows, jiggle bones, flexes, auto-blink, per-transition smoothing toggles, Steam VPK/Workshop paths).
- JSON stores: `CustomFoldersStore`, `EmotePreferencesStore`, `ModelRotationStore`, `WeaponSettingsStore`.
- `ModDataGenerators`: Generates `src/generated/resources/` (`en_us.json`, `es_es.json`, item models, etc.).

---

## 3. Shader Pipeline Details (`gmod_source.vsh` / `gmod_source.fsh`)

### Vertex Attributes (`GpuMeshCache` VAO layout)
| Location | Name | Type | Description |
| :--- | :--- | :--- | :--- |
| `0` | `aPos` | `vec3` | Source bind-pose position (flex-morphed dynamically when mesh has flexes) |
| `1` | `aNormal` | `vec3` | Source bind-pose normal (flex-morphed dynamically) |
| `2` | `aTangent` | `vec4` | Tangent + handedness (`w`) |
| `3` | `aUV` | `vec2` | Mesh UV (DirectX convention: `v=0` top, `v=1` bottom) |
| `4` | `aBoneIds` | `ivec4` | Up to 4 bone indices |
| `5` | `aBoneWeights` | `vec4` | Normalized bone weights |

### Fragment Lighting & Eye Modes
- Supports `$halflambert`, `$lightwarptexture`, `$bumpmap` (DX inverted-Y tangent normal), `$phong` (3-point Fresnel, `$phongexponenttexture`, `$phongalbedotint`, `$basemapalphaphongmask`), `$rimlight`, `$selfillum` + `$selfillummask`, `$blendtintbybasealpha`, `$color2` / `PlayerColor`, `$alphatest`, `$translucent`, `$additive`, `$nocull`, `UnlitGeneric`, Minecraft hurt overlay, and fog.
- **Eye shader uniform `uEyeMode`:**
  - `0`: Standard shader (`uBaseTex` at `vUV`).
  - `1`: Source `Eyes` (`uBaseTex` sclera at `vUV` + `uIrisTex` at clamped `vIrisUV`, composited via `mix(sclera.rgb, iris.rgb, iris.a)`, opaque alpha, no alpha-test discard).
  - `2`: Source `EyeRefract` (`uIrisTex` at clamped `vIrisUV` directly as opaque RGB, ignoring non-opacity iris alpha).
  - When `vIrisFront < 0.0` (back hemisphere of full-sphere eyeballs), samples `textureLod(uIrisTex, vec2(0.0, 0.0), 0.0)` so no second pupil appears on the back of the eyeball.

---

## 4. Test Suites & Recent Uncommitted Work Snapshot

Current repository head is `56add7e` (*Release GMod Models 1.0.0-beta.1 (MIT)*), with substantial in-progress alpha work in the working tree (consider committing before major refactors):
- **First-person weapon arms & third-person ranged weapons:** `FirstPersonWeaponArms`, `GModWeaponRenderer`, `GModVanillaArmPose`, `WeaponArmRetargeter`, plus `FirstPersonWeaponArmsTest` and `ThirdPersonRangedWeaponTest`.
- **Custom weapon projectiles:** `GModProjectileEntity`, `GModProjectileRenderer`, `WeaponProjectileSpec`, plus `WeaponProjectileSpecTest`.
- **wOS DynaBase & canonical ValveBiped repair:** `CanonicalValveBipedBind`, `WosDynaBaseParser`, `EmoteRetargeter`, plus `WosDynaBaseIntegrationTest` and `EmoteRetargeterTest`.
- **Source procedural eye shaders (`Eyes` / `EyeRefract` / `mstudioeyeball_t`):** `SourceEyeballProjection`, `MdlParser`, `VmtParser`, `SourceMaterial`, `SourceMesh`, `gmod_source.vsh/fsh`, `SourceShaderProgram`, `GlStateGuard`, `Blaze3DMeshUtil`, `SourceTextureManager`, `SourceModelRenderer`, plus `SourceEyeballProjectionTest`.

Optional real-GMA/ZIP integration tests auto-skip via `Assumptions.assumeTrue(...)` when local Workshop files are absent; all unit tests run cleanly via `.\gradlew.bat test`.
