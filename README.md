# GMod Compatibility
### ⚠️⚠️ **Very experimental mod, expect LOTS of bugs and crashes**
.

> Bring your **Garry's Mod / Source Engine playermodels, physics props, Gravity Gun, weapons (buggy), and emotes** directly into Minecraft.



**GMod Compatibility** natively loads Source Engine `.mdl` models and Garry's Mod `.gma` / `.bin` Workshop addons into **Minecraft 1.21.1 (NeoForge)** without manual file conversion.

> **Beta Notice:** Core features are playable in singleplayer, but overall unpolished. Mod compatibility progress:
- **Models**: ~70%
- **Weapons (meele)**: ~65%
- **Weapons (long range)**: ~20%
- **Emotes**: ~50%

> **Known issues:**
- MULTIPLAYER IS UNTESTED
- Wiggly bullets
- Inaccurate weapon holding
- more will be added via testing

> **Whats next:**
- Add somehow maps support
- Multiplayer full support
- thats it for now :)

> Current dependences implemented:
- **Weapons**: TFA Base
- **Emotes**: ActMod, [wOS] DynaBase

---

## Basic usage:
1. Install the desired mods via gmod workshop (keep in mind that the mod supports weapons and emotes that uses the dependences implemented above).
2. With the mod installed and in a world, click G > "Workshop" button. There you can manage your gmod mods installed and import the desired mods to the compatibility mod.

---

## Features

- **3D Playermodels & 1st-Person Arms:** Become any Source character (ValveBiped, Bip01, Mixamo) with *skins*, *bodygroups*, *PlayerColor*, facial *flexes* + auto-blink, *jiggle bones*, and first-person arms holding vanilla items using model hand attachments.
- **Physics Props & Figures:** Spawn props/characters with the **GMod Toolgun**. Shapes are analyzed automatically so spheres roll, cubes/dice tumble, and barrels roll like cylinders *(includes 4 built-in sample models)*.
- **GMod Gravity Gun:** Grab figures or **Minecraft mobs** (3D *ragdolls* with no fall damage that stand back up automatically once still). Adjust distance/rotation with scroll, freeze mid-air, punt, or **swing your camera as you release to catapult**.
- **GMod Weapons:** Use Source weapon models and **TFA Base** *SWEPs* in 1st & 3rd person, auto-classified as **Melee** (block 70%, charged lunge, custom damage/speed) or **Ranged** (rapid-fire arrows with custom damage/fire rate).
- **Emote Wheel (`K`):** 8-slot favorites wheel + searchable library with **4 built-in emotes**, **ActMod**, and **[wOS] DynaBase** packs, `.wav`/`.ogg`/`.mp3` audio, and switchable **3P 360° Orbit / 1st Person** camera (works on vanilla Steve/Alex skins too).
- **Workshop Importer & Folders (`G`):** Non-destructively imports `.gma` / `.bin` files from Steam (`steamapps/workshop/content/4000`) into `gmod_models/`, with **All / Models / Weapons / Emotes** filters and custom user folders.

---

## For Advanced Users

- **Supported Formats (Pure Java + GLSL 330):** StudioMDL **`.mdl` v44–v49** (`$includemodel`, `.ani`), **`.vvd` v4**, **`.dx90.vtx`/`.vtx` v7**, **`.vmt`** (`VertexLitGeneric`, `UnlitGeneric`, `EyeRefract`, `Patch`, `PlayerColor`, `$bumpmap`, `$phong*`, `$rimlight*`, `$selfillum*`), **`.vtf` v7.0–v7.5** (`DXT1/3/5`, `RGBA8888`, `RGB565`, `UV88`, etc.), **`.gma` v1–v3**, **`.vpk` v1–v2**, and **`.bin`** (`LZMA`/`ZIP`/`GZIP`/`XZ`/`GMAD`).
- **GMod Base Emulation (No external Lua):** Native Java support for **ActMod v4**, **[wOS] DynaBase** (`2916561591`), and **TFA Base** (`2840031720` — `VElements`/`WElements`, `ViewModelBoneMods`, `SWEP.Offset`, `EventTable`, `sound.Add`).
- **Assets, Shaders & Servers:** Auto-mounts local Steam Source `.vpk`s (`autoMountGarrysModVpks`), auto-switches to Blaze3D fallback when **Iris Shaders** packs are active (`IrisApi`), and runs server-safe physics/ragdoll/network sync on dedicated servers.
- **Config & Commands:** Stores settings in `config/` (`gmodmodels-folders.json`, `gmodmodels-rotations.json`, `gmodmodels-weapons.json`, `gmodmodels_emotes.json`). Commands under `/gmodmodel`: `set`, `clear`, `reload`, `list`, `spawn`, `bodygroup`, `skin`, `color`, `scale`, `rotate`, `pose`, `undo`, `despawn`, `weapon <give|damage|firerate|mode|anim|info>`, `emote <play|stop|list>`.

> **Note:** No copyrighted Workshop content is bundled; provide your own `.gma` / `.bin` files.

---

## Credits & Licenses

- **Author:** **Esperyus** — **GMod Compatibility** licensed under the **MIT License**.
- **Valve Corporation & Facepunch Studios:** Creators of **Source Engine** and **Garry's Mod** formats (`.mdl`, `.vvd`, `.vtx`, `.vmt`, `.vtf`, `.vpk`, `.gma`, ValveBiped). Unofficial community mod; not affiliated with or endorsed by Valve or Facepunch.
- **Addon Compatibility:** **ActMod**, **wiltOS Technologies** (`[wOS] DynaBase` — Workshop `2916561591`), and **TFA** (`TFA Base` — Workshop `2840031720`) & contributors.
- **Open-Source Libraries & Runtime:**
  - **[JLayer 1.0.1](http://www.javazoom.net/javalayer/javalayer.html)** (`javazoom:jlayer`) by **JavaZoom** — **LGPL** (MP3 decoding, bundled via NeoForge Jar-in-Jar).
  - **[XZ for Java 1.8](https://tukaani.org/xz/java.html)** (`org.tukaani:xz`) by **Lasse Collin** / **Igor Pavlov (7-Zip)** — **Public Domain** (`.bin` LZMA/XZ extraction).
  - **Minecraft**, **NeoForge**, **LWJGL** (`STBVorbis`, OpenAL, OpenGL, GLFW), **JOML**, and optional **Iris Shaders** (`IrisApi`).

---

AI asisstance was used on the creation of this mod.
