# GMod Models (Alpha)

**Autor:** Esperyus  
**Licencia:** [MIT](LICENSE) *(ver [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) para librerías embebidas y créditos)*  
**Plataforma:** Minecraft `1.21.1` · **NeoForge** `21.1.0+` · Java `21`

> **Versión Alpha experimental (`1.0.0-alpha.1`):** Compilación experimental en desarrollo activo. Es jugable en solitario y multijugador, pero puede contener fallos, animaciones sin pulir o cambios importantes entre versiones.

**GMod Models** carga de forma nativa **playermodels, props con físicas, Gravity Gun, armas y emotes de Garry's Mod / Source Engine** dentro de Minecraft, sin herramientas externas ni conversiones manuales.

---

## Características principales

- **Playermodels 3D en 1ª y 3ª persona:** Skins, bodygroups, *PlayerColor*, expresiones faciales (*flexes*) con parpadeo automático, *jiggle bones* físicos y brazos en primera persona que sujetan objetos de Minecraft usando los attachments del propio modelo.
- **Props y figuras con física inteligente:** La **Toolgun de GMod** coloca figuras en el mundo y analiza su geometría (`SPHERE`, `BOX`, `CYLINDER`, `CAPSULE`, `CONVEX_POLYHEDRON`, `HUMANOID`) para simular físicas reales de rodado, bote y colisiones. Incluye 4 modelos de prueba integrados (`gmod_test_dummy`, `physics_ball`, `physics_dice`, `physics_barrel`).
- **Arma de Gravedad GMod (Gravity Gun):** Agarra figuras o **mobs de Minecraft en modo ragdoll** (sin daño de caída y con recuperación automática tras `2.5s` quietos en el suelo), ajusta la distancia o rotación con la rueda, congela en el aire o **catapulta** al girar la cámara al soltar.
- **Sistema de Armas de GMod (`gmod_weapon`):** Compatible con armas de Source y SWEPs de **TFA Base** en 1ª y 3ª persona, con detección automática o manual entre **Cuerpo a cuerpo** (bloqueo 70 %, estocada con `N`, daño/velocidad configurables) y **A distancia** (disparo rápido continuo de flechas con cadencia y daño configurables).
- **Rueda de Emotes (`K`):** 4 emotes integrados (*Wave*, *Dance*, *Sit*, *Cheer*) + soporte nativo de packs de **ActMod** y **[wOS] DynaBase** (`2916561591`), con cámara en **3ª persona órbita 360°** o **1ª persona**, audio `.wav`/`.ogg`/`.mp3` y caché de miniaturas. Funciona también sobre la skin vanilla de Minecraft.
- **Catálogo con carpetas (`G`) e Importador de Workshop:** Filtra entre *Todos*, *Modelos*, *Armas* y *Emotes*, organiza favoritos en carpetas personalizadas e importa `.gma` / `.bin` directamente desde Steam (`steamapps/workshop/content/4000`) de forma no destructiva hacia `gmod_models/`.

---

## Controles por defecto

| Acción / Herramienta | Tecla o control | Descripción |
| :--- | :--- | :--- |
| Abrir Selector / Editar | `G` | Abre el selector de modelos/carpetas o configura el Arma de GMod en mano |
| Rueda de Emotes | `K` | Abre la rueda de 8 favoritos y biblioteca de emotes |
| Deshacer / Eliminar figura | `Z` / `X` | Deshace la última figura o elimina la apuntada/sujeta |
| Toolgun de GMod | `Clic der.` / `Agacharse + Clic` | Genera o edita figura / Elimina figura |
| Arma de Gravedad | `Clic der.` / `Clic izq.` / `Rueda` / `Shift + Clic der.` | Agarrar-soltar (catapulta) / Punt / Distancia (`Shift+Rueda` rota) / Congelar |
| Arma de GMod (Combate) | `Clic izq.` / `Mantener Clic der.` / `N` | Atacar / Bloqueo 70 % o disparo rápido / Estocada |
| Arma de GMod (Anims) | `R` / `V` / `B` / `H` | Recargar / Inspeccionar / Cambiar animación / Guardar o plegar |

---

## Compilar desde el código fuente

Requiere **JDK 21**. En la raíz del proyecto:

```powershell
# Ejecutar tests unitarios y compilar el .jar en build/libs/
.\gradlew.bat test jar
```

En Linux/macOS:

```bash
./gradlew test jar
```

El archivo generado quedará en `build/libs/gmodmodels-<versión>.jar`.

> **Tests de integración opcionales:** Algunos tests en `src/test/` validan archivos `.gma` o `.zip` reales de Steam Workshop si proporcionas sus rutas mediante propiedades `-D` de Gradle o variables de entorno (por ejemplo `gmodmodels.test.dh2Gma`, `gmodmodels.test.motorEmotesGma`, `gmodmodels.test.emotesExtraGma`, `gmodmodels.test.dynaBaseZip`, `gmodmodels.test.tfaBatGma`, `gmodmodels.test.tfaBatZip`, `gmodmodels.test.tfaBaseZip`). Si no están presentes, esos tests se omiten automáticamente.

---

## Créditos y licencias

- **Autor:** Esperyus — Código del mod bajo licencia **[MIT](LICENSE)**.
- **Librerías incluidas y terceros:** Consulta [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) para ver las licencias de **JLayer** (LGPL), **XZ for Java** (Public Domain) y los créditos a **Valve / Facepunch Studios**, **ActMod**, **[wOS] DynaBase** y **TFA Base**.
