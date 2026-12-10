# Third-Party Notices & Credits

GMod Models itself is licensed under the [MIT License](LICENSE). The compiled mod archive bundles unmodified third-party libraries via NeoForge Jar-in-Jar (`META-INF/jarjar/`) and interacts with third-party formats and optional mod/addon ecosystems listed below.

## Bundled Open-Source Libraries (Jar-in-Jar)

- **JLayer (`javazoom:jlayer:1.0.1`)**
  - Author: JavaZoom (<http://www.javazoom.net/javalayer/javalayer.html>)
  - Purpose: `.mp3` audio decoding for emote and weapon sounds.
  - License: **GNU Lesser General Public License (LGPL)**. Bundled as an unmodified nested archive (`META-INF/jarjar/jlayer-1.0.1.jar`).

- **XZ for Java (`org.tukaani:xz:1.8`)**
  - Author: Lasse Collin / Tukaani (<https://tukaani.org/xz/java.html>), with LZMA decompression code derived from Igor Pavlov (7-Zip).
  - Purpose: Decompressing Steam Workshop `.bin` (`.lzma` / `.xz`) containers into `.gma` archives.
  - License: **Public Domain**. Bundled as `META-INF/jarjar/xz-1.8.jar`.

## Runtime Platform & Provided Libraries

- **Minecraft** (Mojang Studios) & **NeoForge** (`1.21.1` / `21.1.x`)
- **LWJGL** (`STBVorbis`, OpenAL, OpenGL, GLFW) and **JOML** — provided by the Minecraft / NeoForge runtime environment.
- **Iris Shaders (`IrisApi`)** — optional runtime reflection detection for shaderpack compatibility.

## Formats & Addon Ecosystem Compatibility Acknowledgments

- **Valve Corporation & Facepunch Studios:** Creators of the **Source Engine** and **Garry's Mod** binary asset/archive formats parsed natively by this mod (`.mdl`, `.vvd`, `.vtx`, `.vmt`, `.vtf`, `.vpk`, `.gma` / GMAD, and the ValveBiped bone convention). This is an independent community mod and is not affiliated with or endorsed by Valve Corporation or Facepunch Studios.
- **ActMod:** Native parser compatibility for ActMod Lua emote pack definitions (`am_actmod_act_base.lua`, `am_actmod_lan.lua`, `lua/actmod/am_animc/*.lua`).
- **wiltOS Technologies — `[wOS] DynaBase` (Steam Workshop `2916561591`):** Pure-Java API emulation of `PreLoadAnimations` and `wOS.DynaBase:RegisterSource` registration hooks for animation/emote packs.
- **TFA (`TFA Base`, Steam Workshop `2840031720`) & Contributors:** Pure-Java SWEP Lua metadata compatibility (`VMPos`, `VMAng`, `ViewModelFlip`, `ViewModelBoneMods`, `VElements`/`WElements`, `SWEP.Offset`, `Primary.Attacks`, `SWEP.EventTable`, `sound.Add`).
