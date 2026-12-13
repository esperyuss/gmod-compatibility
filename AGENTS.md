# AGENTS.md — GMod Models (NeoForge 1.21.1)

This file is the primary project guide for coding agents (Codex, etc.) working on **GMod Models** (`mod_id = gmodmodels`), a Minecraft `1.21.1` / NeoForge mod that natively loads, animates, simulates, and renders Garry's Mod / Source Engine assets (`.mdl`, `.vvd`, `.vtx`, `.vmt`, `.vtf`, `.gma`, `.vpk`, `.ani`, Lua SWEP/emote metadata) inside Minecraft without external converters.

For deep subsystem internals and full class catalogs, read `docs/ARCHITECTURE.md`.

---

## 1. Tech Stack & Commands

- **Minecraft:** `1.21.1` · **NeoForge:** `21.1.176` (`[21.1.0,)`) · **Java:** `21` · **Gradle:** `8.14.2` (`net.neoforged.moddev` `2.0.91`)
- **Embedded libraries (Jar-in-Jar):** `javazoom:jlayer:1.0.1` (MP3 emote audio), `org.tukaani:xz:1.8` (LZMA `.bin` Workshop extraction)
- **Testing:** JUnit Jupiter `5.10.2` via NeoForge `unitTest` (`forgejunitdev` launcher)

### Build & Verify Commands

Windows PowerShell (repo default OS):
```powershell
.\gradlew.bat test                    # Run full JUnit 5 suite
.\gradlew.bat test --tests "com.gmodmodels.source.VmtParserTest"  # Targeted test
.\gradlew.bat jar                     # Build JAR -> build/libs/gmodmodels-<version>.jar
.\gradlew.bat test jar                # Standard verification before finishing
.\gradlew.bat runData                 # Regenerate src/generated/resources/ (lang/item/etc.)
.\gradlew.bat runClient               # Launch dev Minecraft client
```

Linux / macOS: replace `.\gradlew.bat` with `./gradlew`.

> **Windows PowerShell 5.1 note:** Do not use `&&` / `||` in PowerShell 5.1; use `;` and check `$LASTEXITCODE`.

---

## 2. Repository Layout & Strict Boundaries

```text
src/main/java/com/gmodmodels/
├── GModModelsMod.java            # Main @Mod entrypoint (100% dedicated-server safe!)
├── api/                          # Frozen service interfaces, immutable configs & DTOs
├── source/                       # Pure-Java Source asset parsers & VFS (MDL/VVD/VTX/VMT/VTF/GMA/VPK)
├── animation/                    # Pure-JOML skeletal solver, retargeting, flexes, jiggle bones, ragdoll
├── common/                       # Entities, items, rigid-body physics, Gravity Gun, weapons, emotes, networking
├── config/                       # ModClientConfig (server-safe spec) + JSON user stores
├── datagen/                      # NeoForge DataProviders -> src/generated/resources/
└── client/                       # CLIENT-ONLY: GLSL/Blaze3D renderers, GUIs, input, audio
src/main/resources/assets/gmodmodels/shaders/
├── gmod_source.vsh               # GLSL 330 core vertex shader (GPU skinning + eyeball iris projection)
└── gmod_source.fsh               # GLSL 330 core fragment shader (VertexLitGeneric, UnlitGeneric, Eyes, EyeRefract)
src/test/java/com/gmodmodels/     # 42+ JUnit 5 test suites (pure logic + optional local GMA/ZIP integration tests)
```

### Hard Architecture Rules

1. **Dedicated-server safety is mandatory:** `GModModelsMod`, `api/`, `source/`, `animation/`, `common/`, and `config/` MUST NEVER import `net.minecraft.client.*`, `com.mojang.blaze3d.*`, or `org.lwjgl.*`. Cross-side calls go through `ClientRendererRegistry` and `GModClientBridgeRegistry`.
2. **Preserve frozen contracts:** `src/test/java/com/gmodmodels/api/FrozenContractsTest.java` enforces API stability (`ModelAppearanceConfig` codec/clamping, `LoadedSourceModel`, `SourceMesh`, `ModelPoseResult`). When extending record types like `SourceMesh`, keep backward-compatible constructors so existing callers and tests stay intact.
3. **Dual-renderer parity (GLSL 330 + Blaze3D / Iris fallback):** Any rendering/material/UV/shader change MUST work in BOTH:
   - Custom GLSL 330 path (`SourceModelRenderer.renderWithShader` + `gmod_source.vsh/fsh` + `SourceShaderProgram`)
   - CPU-skinned Blaze3D fallback (`SourceModelRenderer.emitBlaze3DMesh` + `Blaze3DMeshUtil` + `SourceTextureManager`), automatically used when Iris shaderpacks are active (`IrisCompat.isShaderPackInUse()`) or `ModClientConfig.forceVanillaShaderFallback` is enabled.
4. **Never leak OpenGL state:** Custom GL33 rendering runs inside `try (GlStateGuard ignored = new GlStateGuard())` and texture uploads use `PixelUnpackGuard`. If you add a texture unit to `SourceShaderProgram`, update `GlStateGuard.TRACKED_TEXTURE_UNITS` accordingly.

---

## 3. Core Technical Invariants

### Coordinate Spaces & Skinning
- **Source vertices (`SourceMesh.positions`)** are stored in raw **Source bind-pose space** (inches, Z-up).
- **Root basis conversion** (`SkeletonSolver.computeRootBasis`):
  `rotateY(rootYawOffsetDeg - yawOffsetDeg) * rotateX(-PI/2) * scale(recommendedScale * userScale)`.
- **Skinning matrices:** `skinningMatrices[i] = worldBoneMatrices[i] * bones.get(i).poseToBone()`, uploaded into a `512 x 4` `GL_RGBA32F` texture (`SourceShaderProgram.BONE_TEXTURE_UNIT = 5`).
- **Bone-local data** (attachments, `mstudioeyeball_t.org/up/forward`) transforms into Source bind-pose model space via `inv(bone.poseToBone())` (with rest-hierarchy fallback if singular).

### GPU Texture Units (`SourceShaderProgram` & `GlStateGuard`)
| Unit | Sampler | Purpose |
| :--- | :--- | :--- |
| `0` | `uBaseTex` | `$basetexture` (or `$iris` fallback for `EyeRefract`) |
| `1` | `uBumpTex` | `$bumpmap` (DX normal map; Y inverted in fragment shader) |
| `2` | `uPhongExpTex` | `$phongexponenttexture` |
| `3` | `uLightwarpTex` | `$lightwarptexture` (clamped, no mipmaps) |
| `4` | `uSelfIllumMaskTex` | `$selfillummask` |
| `5` | `uBoneTex` | `512x4` `RGBA32F` GPU skinning bone palette |
| `6` | `uIrisTex` | `$iris` for `Eyes` / `EyeRefract` (`GL_CLAMP_TO_EDGE` via `glClampedTextureCache`) |

`GlStateGuard.TRACKED_TEXTURE_UNITS` is `7` (units `0..6`).

### Materials, VMTs & Procedural Eyes (`Eyes` / `EyeRefract`)
- **KeyValues precedence (`VmtParser`):** Duplicate keys keep the **first** occurrence (`putIfAbsent`), matching Source Engine `KeyValues::FindKey()`. Supports `//` comments, `Patch` (`include`/`insert`/`replace`), DX9 fallback sub-blocks, and `PlayerColor` / `*player*dark*` proxies.
- **Invisible / Refract shaders:** Pure distortion `Refract` materials without `$basetexture`/`$refracttinttexture`, `$no_draw 1`, `$nodraw 1`, `$alpha <= 0.001`, or transparent stock textures (`SourceStockTextures.isTransparentStock`) set `noDraw = true`. `EyeRefract` must NEVER match the `Refract` no-draw rule.
- **Source Eye Shaders (`Eyes` & `EyeRefract`):**
  - `MdlParser` parses `mstudioeyeball_t` (`EYEBALL_STRIDE = 172`, `iris_scale` at `+60`) and `mstudiomesh_t.materialtype == 1` (`STUDIO_MESH_MATERIALTYPE_EYEBALL`) / `materialparam`.
  - `SourceEyeballProjection` computes bind-pose `projU`, `projV`, `projFwd` (`+U` = viewer's right = `up x eyeFwd`, `+V` = down = `-(eyeFwd x eyeU)` since VTF row 0 is top, `zoffset` tilts along `fwd x up`).
  - **GLSL:** `vIrisUV` and `vIrisFront` are computed from flex-morphed bind-pose `aPos` before skinning. `uEyeMode == 1` (`Eyes`) composites `mix(sclera.rgb, iris.rgb, iris.a)`; `uEyeMode == 2` (`EyeRefract`) uses `iris.rgb` directly and ignores non-opacity iris alpha. Back hemisphere (`vIrisFront < 0`) samples corner `(0, 0)`.
  - **Blaze3D fallback:** `Blaze3DMeshUtil.compositeEyesTexture` pre-composites `Eyes` `$iris` over representative `$basetexture` sclera RGB into a clamped opaque `DynamicTexture`; `emitBlaze3DMesh` emits **unclamped** projected `(u, v)` (relying on `GL_CLAMP_TO_EDGE` so triangles spanning outside `[0,1]` never stretch) and clamps all-back triangles to `(0, 0)`.
  - Non-eye skins on eyeball meshes (e.g. Dark Sonic's `VertexLitGeneric` eyes) resolve `eyeMode = 0` and keep standard UVs.

### VTF & Blaze3D Alpha Rules
- `VtfParser` decodes VTF v7.1–v7.5 mip 0 top-to-bottom RGBA8888 (preserving `clampS`/`clampT` flags).
- In Blaze3D/Iris fallback, `Blaze3DMeshUtil.shouldForceOpaqueAlpha(mat)` forces alpha = 255 on opaque, `selfIllum`, `blendTintByBaseAlpha`, and eye materials so Source specular/mask alpha channels are never alpha-discarded by Iris shadow/GBuffer passes.
- Blaze3D entity `RenderType` uses `VertexFormat.Mode.QUADS`: triangles are emitted as degenerate quads `(i0, i1, i2, i2)` (with winding swapped when `determinant3x3() < 0`).

### Animation, Weapons, Emotes & Physics Highlights
- **ValveBiped mapping (`ValveBipedMapper` + `CanonicalValveBipedBind`):** Repairs animation-only `.mdl` packs (e.g. wOS DynaBase) that have degenerate zeroed bone headers.
- **First-person weapon arms (`FirstPersonWeaponArms`):** Pure-JOML masking of weapon-baked hands/gloves/sleeves (`v_*` and `c_*` dummy arms) + geometric retargeting of the player's Source playermodel arms into camera space.
- **Weapons & Projectiles (`GModWeaponItem`, `GModWeaponCombatEvents`, `WeaponProjectileSpec`, `GModProjectileEntity`, `GModWeaponRenderer`):** Supports melee + ranged + TFA Base SWEPs; spawns custom projectiles and syncs per-hand weapon animations via `ModNetworking`.
- **Emotes (`EmoteCatalog`, `ActModLuaParser`, `WosDynaBaseParser`, `EmoteRetargeter`):** Built-in + ActMod + wOS DynaBase packs; works on both Source playermodels and vanilla Minecraft player skin (`VanillaEmotePlayerRenderer`).
- **Props & Ragdolls (`GModFigureEntity`, `RigidBodyPhysicsEngine`, `ModelPhysicsAnalyzer`, `GravityGunManager`, `MobRagdollManager`):** Automatic shape analysis + rigid-body physics + ragdoll mob grabbing/catapulting.

---

## 4. Testing Conventions

- Always run `.\gradlew.bat test` after code changes; run `.\gradlew.bat test jar` before finishing a task.
- Keep unit tests headless/server-safe (no OpenGL context required). Extract pure-Java math/compositing helpers (like `SourceEyeballProjection`, `Blaze3DMeshUtil`, `RenderPassPolicy`, `FirstPersonWeaponArms`) so rendering logic is directly unit-testable.
- Optional real-asset integration tests (checking local `.gma`/`.zip` files via system properties or PrismLauncher paths) MUST guard with `Assumptions.assumeTrue(...)` so the suite stays portable and green without external assets.
- Do not modify `src/generated/resources/` by hand if a `DataProvider` owns it; update `ModDataGenerators` and run `.\gradlew.bat runData`.
- Never commit `build/`, `run/`, `logs/`, or large local `.gma` files inside `gmod_models/` (note `gmod_models/README.txt` is tracked, whereas user `.gma` addons should stay local).
