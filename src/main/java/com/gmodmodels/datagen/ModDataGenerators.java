package com.gmodmodels.datagen;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.common.registry.ModItems;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.PackOutput;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.model.generators.ItemModelProvider;
import net.neoforged.neoforge.client.model.generators.ModelFile;
import net.neoforged.neoforge.common.data.ExistingFileHelper;
import net.neoforged.neoforge.common.data.LanguageProvider;
import net.neoforged.neoforge.data.event.GatherDataEvent;

/**
 * NeoForge data generator entrypoint producing translations and item models into {@code src/generated/resources}.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class ModDataGenerators {
    private ModDataGenerators() {
    }

    @SubscribeEvent
    public static void onGatherData(GatherDataEvent event) {
        DataGenerator generator = event.getGenerator();
        PackOutput output = generator.getPackOutput();
        ExistingFileHelper existingFileHelper = event.getExistingFileHelper();

        boolean includeClient = event.includeClient();
        generator.addProvider(includeClient, new ModLanguageProvider(output, "en_us"));
        generator.addProvider(includeClient, new ModLanguageProvider(output, "es_es"));
        generator.addProvider(includeClient, new ModItemModelProvider(output, existingFileHelper));
    }

    private static final class ModItemModelProvider extends ItemModelProvider {
        ModItemModelProvider(PackOutput output, ExistingFileHelper existingFileHelper) {
            super(output, GModModelsMod.MOD_ID, existingFileHelper);
        }

        @Override
        protected void registerModels() {
            basicItem(ModItems.GMOD_TOOLGUN.get());
            basicItem(ModItems.GMOD_GRAVITY_GUN.get());
            getBuilder(ModItems.GMOD_WEAPON.getId().getPath())
                    .parent(new ModelFile.UncheckedModelFile("minecraft:builtin/entity"))
                    .guiLight(BlockModel.GuiLight.FRONT)
                    .texture("particle", modLoc("item/gmod_weapon"));
        }
    }

    private static final class ModLanguageProvider extends LanguageProvider {
        private final String locale;

        ModLanguageProvider(PackOutput output, String locale) {
            super(output, GModModelsMod.MOD_ID, locale);
            this.locale = locale;
        }

        @Override
        protected void addTranslations() {
            if ("es_es".equals(locale)) {
                addSpanish();
            } else {
                addEnglish();
            }
        }

        private void addEnglish() {
            add("itemGroup.gmodmodels", "GMod Models");
            add("item.gmodmodels.gmod_toolgun", "GMod Toolgun");
            add("item.gmodmodels.gmod_gravity_gun", "GMod Gravity Gun");
            add("item.gmodmodels.gmod_weapon", "GMod Weapon");
            add("entity.gmodmodels.gmod_figure", "GMod Figure");

            add("key.categories.gmodmodels", "GMod Models");
            add("key.gmodmodels.open_selector", "Open Model Selector");
            add("key.gmodmodels.undo_spawn", "Undo Last Figure");
            add("key.gmodmodels.despawn_target", "Despawn Targeted Figure");
            add("key.gmodmodels.weapon_reload", "Weapon Reload");
            add("key.gmodmodels.weapon_inspect", "Weapon Inspect");
            add("key.gmodmodels.weapon_cycle_anim", "Cycle Weapon Animation");
            add("key.gmodmodels.weapon_holster", "Holster / Fold Weapon");
            add("key.gmodmodels.weapon_lunge", "Weapon Charged Lunge");
            add("key.gmodmodels.emote_wheel", "Open Emote Wheel");

            add("actionbar.gmodmodels.weapon.anim", "Weapon Animation: %s");

            add("tooltip.gmodmodels.toolgun.model", "Model: %s");
            add("tooltip.gmodmodels.toolgun.default", "Model: Uses Playermodel");
            add("tooltip.gmodmodels.toolgun.hint", "Right-click block: spawn | Right-click air: configure | Sneak-click figure: remove");
            add("tooltip.gmodmodels.gravity_gun.grab", "Right-click: Grab / Release (swing camera to catapult)");
            add("tooltip.gmodmodels.gravity_gun.punt", "Left-click: Punt held or nearby entity");
            add("tooltip.gmodmodels.gravity_gun.scroll", "Scroll: Distance | Shift+Scroll: Rotate yaw");
            add("tooltip.gmodmodels.gravity_gun.freeze", "Shift+Right-click: Freeze held figure in place");
            add("tooltip.gmodmodels.weapon.unconfigured", "Unconfigured - Right-click or press G to customize");
            add("tooltip.gmodmodels.weapon.mode.melee", "Mode: Melee (Sword)");
            add("tooltip.gmodmodels.weapon.melee_stats", "Damage: %s | Attack Speed: %s");
            add("tooltip.gmodmodels.weapon.melee_controls", "Hold Right-click: Block (70%%) | N: Lunge");
            add("tooltip.gmodmodels.weapon.mode.ranged", "Mode: Ranged (Rapid Arrows)");
            add("tooltip.gmodmodels.weapon.ranged_stats", "Damage: %s | Fire Rate: %s/s");
            add("tooltip.gmodmodels.weapon.ranged_controls", "Hold Right-click: Continuous rapid-fire arrows");
            add("tooltip.gmodmodels.weapon.model", "Model: %s");
            add("tooltip.gmodmodels.weapon.hint", "Press G to customize | B: Cycle animations");

            add("command.gmodmodels.set", "Set playermodel to %s");
            add("command.gmodmodels.clear", "Reset playermodel to vanilla");
            add("command.gmodmodels.no_manager", "Source model manager is not available");
            add("command.gmodmodels.reload", "Reloaded %s Source model(s)");
            add("command.gmodmodels.spawn", "Spawned GMod figure: %s");
            add("command.gmodmodels.list_empty", "No Source models found");
            add("command.gmodmodels.list_header", "Available Source models (%s):");
            add("command.gmodmodels.bodygroup", "Set bodygroup '%s' to %s");
            add("command.gmodmodels.skin", "Set skin to %s");
            add("command.gmodmodels.invalid_color", "Invalid hex color: %s");
            add("command.gmodmodels.color", "Set player color to %s");
            add("command.gmodmodels.scale", "Set model scale to %s");
            add("command.gmodmodels.rotate", "Set model rotation offset to %s°");
            add("command.gmodmodels.rotate.no_model", "Select a Source model first before rotating it");
            add("command.gmodmodels.pose", "Set pose mode to %s");
            add("command.gmodmodels.undo.success", "Undid last spawned figure");
            add("command.gmodmodels.undo.empty", "No spawned figures left to undo");
            add("command.gmodmodels.despawn.target", "Despawned targeted figure");
            add("command.gmodmodels.despawn.none", "No figure targeted or held");
            add("command.gmodmodels.despawn.count", "Despawned %s figure(s)");
            add("command.gmodmodels.weapon.invalid_model", "Specify a valid weapon model ID");
            add("command.gmodmodels.weapon.give", "Gave GMod weapon: %s (%s)");
            add("command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first");
            add("command.gmodmodels.weapon.unconfigured", "Configure the held weapon with a model first");
            add("command.gmodmodels.weapon.damage", "Set %s weapon damage to %s");
            add("command.gmodmodels.weapon.firerate", "Set weapon fire rate to %s arrows/s");
            add("command.gmodmodels.weapon.invalid_mode", "Invalid weapon mode '%s' (expected auto, melee, or ranged)");
            add("command.gmodmodels.weapon.mode", "Set weapon mode to %s");
            add("command.gmodmodels.weapon.invalid_anim", "Specify a sequence name");
            add("command.gmodmodels.weapon.anim", "Triggered weapon animation: %s");
            add("command.gmodmodels.weapon.info_unconfigured", "Held GMod Weapon is unconfigured (press G to configure)");
            add("command.gmodmodels.emote.invalid_id", "Specify an emote ID");
            add("command.gmodmodels.emote.play", "Playing emote: %s");
            add("command.gmodmodels.emote.stop", "Stopped emote");
            add("command.gmodmodels.emote.list_empty", "No emotes loaded");
            add("command.gmodmodels.emote.list_header", "Loaded emotes (%s):");

            add("gui.gmodmodels.title.playermodel", "GMod Playermodel & Figure Selector");
            add("gui.gmodmodels.title.entity", "GMod Figure Editor");
            add("gui.gmodmodels.search", "Search");
            add("gui.gmodmodels.search.hint", "Search models...");
            add("gui.gmodmodels.reload", "Reload Models");
            add("gui.gmodmodels.import_workshop", "Workshop");
            add("gui.gmodmodels.open_folder", "Open gmod_models Folder");
            add("gui.gmodmodels.workshop.title", "GMod Workshop Auto-Import");
            add("gui.gmodmodels.workshop.desc", "Enter your Garry's Mod Workshop folder, an addon folder, or a .gma / .bin file. Archives are copied/extracted non-destructively into gmod_models.");
            add("gui.gmodmodels.workshop.path_hint", "e.g. ...\\workshop\\content\\4000, ...\\addon.gma or ...\\legacy.bin");
            add("gui.gmodmodels.workshop.scan", "Scan Path");
            add("gui.gmodmodels.workshop.autodetect", "Auto-Detect Steam");
            add("gui.gmodmodels.workshop.import_continue", "Import & Continue");
            add("gui.gmodmodels.workshop.reload_continue", "Reload & Continue");
            add("gui.gmodmodels.workshop.skip", "Skip for Now");
            add("gui.gmodmodels.workshop.back", "Back");
            add("gui.gmodmodels.workshop.status_found", "Found %s .gma/.bin archive(s) (%s new)");
            add("gui.gmodmodels.workshop.status_in_folder", "Found %s .gma file(s) already in gmod_models (ready to reload)");
            add("gui.gmodmodels.workshop.status_empty", "No .gma or .bin addon files found at this path.");
            add("gui.gmodmodels.workshop.status_invalid", "Enter a valid Workshop folder, addon folder, or .gma/.bin file path.");
            add("gui.gmodmodels.workshop.not_found_steam", "Could not auto-detect Steam Workshop folder.");
            add("gui.gmodmodels.workshop.imported_banner", "Imported %s .gma (%s skipped)");
            add("gui.gmodmodels.workshop.reloaded_from_folder", "Reloaded from gmod_models");
            add("gui.gmodmodels.no_models", "No models found");
            add("gui.gmodmodels.preview_hint", "Drag to rotate | Scroll to zoom");
            add("gui.gmodmodels.tab.bodygroups", "Bodygroups");
            add("gui.gmodmodels.tab.skins", "Skins");
            add("gui.gmodmodels.tab.color", "Color");
            add("gui.gmodmodels.tab.flexes", "Flexes");
            add("gui.gmodmodels.tab.pose_scale", "Pose & Scale");
            add("gui.gmodmodels.model_rotation", "Model Rotation");
            add("gui.gmodmodels.entity_yaw", "Entity Yaw");
            add("gui.gmodmodels.render_shadows", "Model Shadows");
            add("gui.gmodmodels.tab.transitions", "Transitions");
            add("gui.gmodmodels.tab.weapon", "Weapon");
            add("gui.gmodmodels.weapon.select_model", "Select a weapon model on the left");
            add("gui.gmodmodels.weapon.auto_melee", "Auto: Melee (Sword)");
            add("gui.gmodmodels.weapon.auto_ranged", "Auto: Ranged (Rapid Arrows)");
            add("gui.gmodmodels.weapon.world_model", "World: %s");
            add("gui.gmodmodels.weapon.view_model", "View: %s");
            add("gui.gmodmodels.weapon.single_model", "Model: %s");
            add("gui.gmodmodels.weapon.category.melee", "Melee");
            add("gui.gmodmodels.weapon.category.ranged", "Ranged");
            add("gui.gmodmodels.weapon.mode_auto", "Mode: Auto (%s)");
            add("gui.gmodmodels.weapon.mode_melee", "Mode: Melee");
            add("gui.gmodmodels.weapon.mode_ranged", "Mode: Ranged");
            add("gui.gmodmodels.weapon.melee_damage", "Melee Damage");
            add("gui.gmodmodels.weapon.attack_speed", "Attack Speed");
            add("gui.gmodmodels.weapon.ranged_damage", "Ranged Damage");
            add("gui.gmodmodels.weapon.fire_rate", "Fire Rate");
            add("gui.gmodmodels.weapon.scale", "Weapon Scale");
            add("gui.gmodmodels.weapon.give", "Give Weapon");
            add("gui.gmodmodels.weapon.update_held", "Update Held Weapon");
            add("gui.gmodmodels.weapon.given_banner", "Weapon granted!");
            add("gui.gmodmodels.weapon.updated_banner", "Held weapon updated!");
            add("gui.gmodmodels.weapon.animations", "Animations (%s)");
            add("gui.gmodmodels.state.on", "ON");
            add("gui.gmodmodels.state.off", "OFF");
            add("gui.gmodmodels.transitions.duration", "Blend Time");
            add("gui.gmodmodels.transitions.enable_all", "Enable All");
            add("gui.gmodmodels.transitions.defaults", "Defaults");
            add("gui.gmodmodels.transitions.jump_walk", "Jump <-> Walk");
            add("gui.gmodmodels.transitions.walk_sprint", "Walk <-> Sprint");
            add("gui.gmodmodels.transitions.walk_idle", "Walk <-> Idle");
            add("gui.gmodmodels.transitions.crouch", "Crouch <-> Stand");
            add("gui.gmodmodels.transitions.swim", "Swim <-> Land");
            add("gui.gmodmodels.transitions.elytra", "Elytra <-> Normal");
            add("gui.gmodmodels.transitions.sit", "Sit <-> Stand");
            add("gui.gmodmodels.transitions.held_item", "Held Items");
            add("gui.gmodmodels.transitions.pose_mode", "Pose / Sequence");
            add("gui.gmodmodels.flex.reset", "Reset All Flexes");
            add("gui.gmodmodels.apply_playermodel", "Apply Playermodel");
            add("gui.gmodmodels.reset_vanilla", "Reset to Vanilla");
            add("gui.gmodmodels.spawn_world", "Spawn in World");
            add("gui.gmodmodels.undo_last", "Undo");
            add("gui.gmodmodels.despawn_all", "Despawn All");
            add("gui.gmodmodels.save_entity", "Save Entity");
            add("gui.gmodmodels.copy_playermodel", "Copy to Playermodel");
            add("gui.gmodmodels.delete_entity", "Delete Entity");
            add("gui.gmodmodels.close", "Close");

            add("gui.gmodmodels.emote.title", "GMod Emote Wheel");
            add("gui.gmodmodels.emote.count", "%s emotes");
            add("gui.gmodmodels.emote.search_hint", "Search emotes...");
            add("gui.gmodmodels.emote.category.all", "All");
            add("gui.gmodmodels.emote.category.builtin", "Built-in");
            add("gui.gmodmodels.emote.category.general", "General");
            add("gui.gmodmodels.emote.category.custom", "Custom");
            add("gui.gmodmodels.emote.stop", "Stop Emote");
            add("gui.gmodmodels.emote.active", "Playing: %s");
            add("gui.gmodmodels.emote.wheel_hint", "Click a slot to play | ★ to pin favorites");
            add("gui.gmodmodels.emote.empty_slot", "Empty");
            add("gui.gmodmodels.emote.no_results", "No emotes match your filter");
            add("gui.gmodmodels.emote.badge.loop", "Loop");
            add("gui.gmodmodels.emote.badge.walk", "Walk");
            add("gui.gmodmodels.emote.badge.audio", "Audio");
            add("gui.gmodmodels.emote.camera.orbit_3p", "Camera: 3P 360° Orbit");
            add("gui.gmodmodels.emote.camera.first_person", "Camera: 1st Person");
            add("gui.gmodmodels.emote.import_gma", "Import Emote GMA");
            add("gui.gmodmodels.emote.reload", "Reload");
            add("gui.gmodmodels.emote.reloaded_banner", "Reloaded %s emote(s)");
            add("gui.gmodmodels.emote.favorites_full", "Wheel full (8/8) - unstar one first");
            add("gui.gmodmodels.emote.panel_title", "Selected Emote");
            add("gui.gmodmodels.emote.play_now", "Play Emote");
            add("gui.gmodmodels.emote.open_wheel", "Open Emote Wheel (K)");
            add("gui.gmodmodels.emote.fav_add", "Pin to Wheel (★)");
            add("gui.gmodmodels.emote.fav_remove", "Unpin from Wheel (★)");
            add("gui.gmodmodels.emote.preview_note", "Live 3D preview on active model");

            add("gui.gmodmodels.filter.all", "All");
            add("gui.gmodmodels.filter.models", "Models");
            add("gui.gmodmodels.filter.weapons", "Weapons");
            add("gui.gmodmodels.filter.emotes", "Emotes");
            add("gui.gmodmodels.tag.model", "M");
            add("gui.gmodmodels.tag.weapon", "W");
            add("gui.gmodmodels.tag.emote", "E");
            add("gui.gmodmodels.folders.new_btn", "+ Folder");
            add("gui.gmodmodels.folders.name_hint", "Folder name...");
            add("gui.gmodmodels.folders.rename", "Rename");
            add("gui.gmodmodels.folders.delete", "Delete");
            add("gui.gmodmodels.folders.picker_title", "Folders");
            add("gui.gmodmodels.folders.none", "No folders yet");
            add("gui.gmodmodels.folders.manage", "Folders (%s)");
            add("gui.gmodmodels.folders.created", "Created folder '%s'");
            add("gui.gmodmodels.folders.renamed", "Renamed folder to '%s'");
            add("gui.gmodmodels.folders.deleted", "Deleted folder '%s'");
            add("gui.gmodmodels.folders.duplicate", "Folder name already exists or is invalid");
            add("gui.gmodmodels.folders.added", "Added to '%s'");
            add("gui.gmodmodels.folders.removed", "Removed from '%s'");

            add("gmodmodels.configuration.title", "GMod Models Configuration");
            add("gmodmodels.configuration.rendering", "Rendering");
            add("gmodmodels.configuration.animation", "Animation");
            add("gmodmodels.configuration.transitions", "Smooth Transitions");
            add("gmodmodels.configuration.missingModelFallback", "Missing Model Fallback");
            add("gmodmodels.configuration.forceVanillaShaderFallback", "Force Vanilla Shader Fallback");
            add("gmodmodels.configuration.enableFirstPersonArms", "Enable First-Person Arms");
            add("gmodmodels.configuration.renderModelShadows", "Render Model Shadows");
            add("gmodmodels.configuration.enableJiggleBones", "Enable Jiggle Bones");
            add("gmodmodels.configuration.enableFacialFlexes", "Enable Facial Flexes");
            add("gmodmodels.configuration.autoBlinkEnabled", "Auto Blink");
            add("gmodmodels.configuration.transitionDurationSeconds", "Transition Blend Time (s)");
            add("gmodmodels.configuration.smoothJumpWalkTransition", "Smooth Jump <-> Walk");
            add("gmodmodels.configuration.smoothWalkIdleTransition", "Smooth Walk <-> Idle");
            add("gmodmodels.configuration.smoothWalkSprintTransition", "Smooth Walk <-> Sprint");
            add("gmodmodels.configuration.smoothCrouchTransition", "Smooth Crouch <-> Stand");
            add("gmodmodels.configuration.smoothSwimTransition", "Smooth Swim <-> Land");
            add("gmodmodels.configuration.smoothElytraTransition", "Smooth Elytra <-> Normal");
            add("gmodmodels.configuration.smoothSitTransition", "Smooth Sit <-> Stand");
            add("gmodmodels.configuration.smoothHeldItemTransition", "Smooth Held Items");
            add("gmodmodels.configuration.smoothPoseModeTransition", "Smooth Pose / Sequence");
            add("gmodmodels.configuration.source_assets", "Source Assets");
            add("gmodmodels.configuration.autoMountGarrysModVpks", "Auto-Mount Garry's Mod VPKs");
            add("gmodmodels.configuration.customGarrysModPath", "Custom Garry's Mod Path");
            add("gmodmodels.configuration.workshopSetupCompleted", "Workshop Setup Completed");
            add("gmodmodels.configuration.workshopContentPath", "Workshop Content Path");
        }

        private void addSpanish() {
            add("itemGroup.gmodmodels", "GMod Models");
            add("item.gmodmodels.gmod_toolgun", "Toolgun de GMod");
            add("item.gmodmodels.gmod_gravity_gun", "Arma de Gravedad GMod");
            add("item.gmodmodels.gmod_weapon", "Arma de GMod");
            add("entity.gmodmodels.gmod_figure", "Figura de GMod");

            add("key.categories.gmodmodels", "GMod Models");
            add("key.gmodmodels.open_selector", "Abrir Selector de Modelos");
            add("key.gmodmodels.undo_spawn", "Deshacer Última Figura");
            add("key.gmodmodels.despawn_target", "Eliminar Figura Apuntada");
            add("key.gmodmodels.weapon_reload", "Recargar Arma");
            add("key.gmodmodels.weapon_inspect", "Inspeccionar Arma");
            add("key.gmodmodels.weapon_cycle_anim", "Cambiar Animación de Arma");
            add("key.gmodmodels.weapon_holster", "Guardar / Plegar Arma");
            add("key.gmodmodels.weapon_lunge", "Estocada Cargada de Arma");
            add("key.gmodmodels.emote_wheel", "Abrir Rueda de Emotes");

            add("actionbar.gmodmodels.weapon.anim", "Animación de arma: %s");

            add("tooltip.gmodmodels.toolgun.model", "Modelo: %s");
            add("tooltip.gmodmodels.toolgun.default", "Modelo: Usa Playermodel");
            add("tooltip.gmodmodels.toolgun.hint", "Clic der. en bloque: generar | Clic der. en aire: configurar | Agacharse+clic en figura: eliminar");
            add("tooltip.gmodmodels.gravity_gun.grab", "Clic der.: Agarrar / Soltar (mueve la cámara para catapultar)");
            add("tooltip.gmodmodels.gravity_gun.punt", "Clic izq.: Lanzar entidad sujeta o cercana");
            add("tooltip.gmodmodels.gravity_gun.scroll", "Rueda: Distancia | Shift+Rueda: Rotar");
            add("tooltip.gmodmodels.gravity_gun.freeze", "Shift+Clic der.: Congelar figura en el sitio");
            add("tooltip.gmodmodels.weapon.unconfigured", "Sin configurar - Clic der. o pulsa G para personalizar");
            add("tooltip.gmodmodels.weapon.mode.melee", "Modo: Cuerpo a cuerpo (Espada)");
            add("tooltip.gmodmodels.weapon.melee_stats", "Daño: %s | Velocidad: %s");
            add("tooltip.gmodmodels.weapon.melee_controls", "Mantener Clic der.: Bloquear (70%%) | N: Estocada");
            add("tooltip.gmodmodels.weapon.mode.ranged", "Modo: A distancia (Flechas rápidas)");
            add("tooltip.gmodmodels.weapon.ranged_stats", "Daño: %s | Cadencia: %s/s");
            add("tooltip.gmodmodels.weapon.ranged_controls", "Mantener Clic der.: Disparo rápido continuo de flechas");
            add("tooltip.gmodmodels.weapon.model", "Modelo: %s");
            add("tooltip.gmodmodels.weapon.hint", "Pulsa G para personalizar | B: Cambiar animaciones");

            add("command.gmodmodels.set", "Playermodel establecido a %s");
            add("command.gmodmodels.clear", "Playermodel restablecido a vanilla");
            add("command.gmodmodels.no_manager", "El gestor de modelos Source no está disponible");
            add("command.gmodmodels.reload", "Se recargaron %s modelo(s) Source");
            add("command.gmodmodels.spawn", "Figura de GMod generada: %s");
            add("command.gmodmodels.list_empty", "No se encontraron modelos Source");
            add("command.gmodmodels.list_header", "Modelos Source disponibles (%s):");
            add("command.gmodmodels.bodygroup", "Bodygroup '%s' establecido a %s");
            add("command.gmodmodels.skin", "Skin establecido a %s");
            add("command.gmodmodels.invalid_color", "Color hexadecimal inválido: %s");
            add("command.gmodmodels.color", "Color de jugador establecido a %s");
            add("command.gmodmodels.scale", "Escala del modelo establecida a %s");
            add("command.gmodmodels.rotate", "Rotación del modelo establecida a %s°");
            add("command.gmodmodels.rotate.no_model", "Selecciona primero un modelo Source antes de rotarlo");
            add("command.gmodmodels.pose", "Modo de pose establecido a %s");
            add("command.gmodmodels.undo.success", "Se deshizo la última figura generada");
            add("command.gmodmodels.undo.empty", "No quedan figuras para deshacer");
            add("command.gmodmodels.despawn.target", "Figura apuntada eliminada");
            add("command.gmodmodels.despawn.none", "No hay ninguna figura apuntada o sujeta");
            add("command.gmodmodels.despawn.count", "Se eliminaron %s figura(s)");
            add("command.gmodmodels.weapon.invalid_model", "Especifica un ID de modelo de arma válido");
            add("command.gmodmodels.weapon.give", "Arma de GMod entregada: %s (%s)");
            add("command.gmodmodels.weapon.not_holding", "Sostén primero un Arma de GMod");
            add("command.gmodmodels.weapon.unconfigured", "Configura primero un modelo en el arma sostenida");
            add("command.gmodmodels.weapon.damage", "Daño de arma (%s) establecido a %s");
            add("command.gmodmodels.weapon.firerate", "Cadencia del arma establecida a %s flechas/s");
            add("command.gmodmodels.weapon.invalid_mode", "Modo de arma inválido '%s' (se esperaba auto, melee o ranged)");
            add("command.gmodmodels.weapon.mode", "Modo del arma establecido a %s");
            add("command.gmodmodels.weapon.invalid_anim", "Especifica un nombre de secuencia");
            add("command.gmodmodels.weapon.anim", "Animación de arma reproducida: %s");
            add("command.gmodmodels.weapon.info_unconfigured", "El Arma de GMod sostenida no está configurada (pulsa G para configurar)");
            add("command.gmodmodels.emote.invalid_id", "Especifica un ID de emote");
            add("command.gmodmodels.emote.play", "Reproduciendo emote: %s");
            add("command.gmodmodels.emote.stop", "Emote detenido");
            add("command.gmodmodels.emote.list_empty", "No hay emotes cargados");
            add("command.gmodmodels.emote.list_header", "Emotes cargados (%s):");

            add("gui.gmodmodels.title.playermodel", "Selector de Playermodel y Figuras GMod");
            add("gui.gmodmodels.title.entity", "Editor de Figura GMod");
            add("gui.gmodmodels.search", "Buscar");
            add("gui.gmodmodels.search.hint", "Buscar modelos...");
            add("gui.gmodmodels.reload", "Recargar Modelos");
            add("gui.gmodmodels.import_workshop", "Workshop");
            add("gui.gmodmodels.open_folder", "Abrir carpeta gmod_models");
            add("gui.gmodmodels.workshop.title", "Importador de Workshop de GMod");
            add("gui.gmodmodels.workshop.desc", "Indica la carpeta Workshop de Garry's Mod, una carpeta de addon o un archivo .gma / .bin directo. Se copiará/extraerá a gmod_models sin modificar los originales.");
            add("gui.gmodmodels.workshop.path_hint", "Ej.: ...\\workshop\\content\\4000, ...\\addon.gma o ...\\legacy.bin");
            add("gui.gmodmodels.workshop.scan", "Escanear");
            add("gui.gmodmodels.workshop.autodetect", "Autodetectar Steam");
            add("gui.gmodmodels.workshop.import_continue", "Importar y continuar");
            add("gui.gmodmodels.workshop.reload_continue", "Recargar y continuar");
            add("gui.gmodmodels.workshop.skip", "Omitir");
            add("gui.gmodmodels.workshop.back", "Volver");
            add("gui.gmodmodels.workshop.status_found", "Detectados %s archivo(s) .gma/.bin (%s nuevo(s))");
            add("gui.gmodmodels.workshop.status_in_folder", "Detectados %s archivo(s) .gma ya en gmod_models (listos para recargar)");
            add("gui.gmodmodels.workshop.status_empty", "No se encontraron archivos .gma ni .bin válidos en esta ruta.");
            add("gui.gmodmodels.workshop.status_invalid", "Introduce una carpeta Workshop, carpeta de addon o archivo .gma/.bin válido.");
            add("gui.gmodmodels.workshop.not_found_steam", "No se pudo autodetectar la carpeta Workshop de Steam.");
            add("gui.gmodmodels.workshop.imported_banner", "Importados %s .gma (%s ya existentes)");
            add("gui.gmodmodels.workshop.reloaded_from_folder", "Recargado desde gmod_models");
            add("gui.gmodmodels.no_models", "No se encontraron modelos");
            add("gui.gmodmodels.preview_hint", "Arrastra para rotar | Rueda para zoom");
            add("gui.gmodmodels.tab.bodygroups", "Bodygroups");
            add("gui.gmodmodels.tab.skins", "Skins");
            add("gui.gmodmodels.tab.color", "Color");
            add("gui.gmodmodels.tab.flexes", "Flexes");
            add("gui.gmodmodels.tab.pose_scale", "Pose y Escala");
            add("gui.gmodmodels.model_rotation", "Rotación modelo");
            add("gui.gmodmodels.entity_yaw", "Giro entidad");
            add("gui.gmodmodels.render_shadows", "Sombras de modelos");
            add("gui.gmodmodels.tab.transitions", "Transiciones");
            add("gui.gmodmodels.tab.weapon", "Arma");
            add("gui.gmodmodels.weapon.select_model", "Selecciona un modelo de arma a la izquierda");
            add("gui.gmodmodels.weapon.auto_melee", "Auto: Cuerpo a cuerpo (Espada)");
            add("gui.gmodmodels.weapon.auto_ranged", "Auto: A distancia (Flechas rápidas)");
            add("gui.gmodmodels.weapon.world_model", "Mundo: %s");
            add("gui.gmodmodels.weapon.view_model", "Vista: %s");
            add("gui.gmodmodels.weapon.single_model", "Modelo: %s");
            add("gui.gmodmodels.weapon.category.melee", "Cuerpo a cuerpo");
            add("gui.gmodmodels.weapon.category.ranged", "A distancia");
            add("gui.gmodmodels.weapon.mode_auto", "Modo: Auto (%s)");
            add("gui.gmodmodels.weapon.mode_melee", "Modo: Cuerpo a cuerpo");
            add("gui.gmodmodels.weapon.mode_ranged", "Modo: A distancia");
            add("gui.gmodmodels.weapon.melee_damage", "Daño cuerpo a cuerpo");
            add("gui.gmodmodels.weapon.attack_speed", "Velocidad ataque");
            add("gui.gmodmodels.weapon.ranged_damage", "Daño a distancia");
            add("gui.gmodmodels.weapon.fire_rate", "Cadencia");
            add("gui.gmodmodels.weapon.scale", "Escala del arma");
            add("gui.gmodmodels.weapon.give", "Dar arma");
            add("gui.gmodmodels.weapon.update_held", "Actualizar arma");
            add("gui.gmodmodels.weapon.given_banner", "¡Arma entregada!");
            add("gui.gmodmodels.weapon.updated_banner", "¡Arma actualizada!");
            add("gui.gmodmodels.weapon.animations", "Animaciones (%s)");
            add("gui.gmodmodels.state.on", "SÍ");
            add("gui.gmodmodels.state.off", "NO");
            add("gui.gmodmodels.transitions.duration", "Duración");
            add("gui.gmodmodels.transitions.enable_all", "Activar todas");
            add("gui.gmodmodels.transitions.defaults", "Por defecto");
            add("gui.gmodmodels.transitions.jump_walk", "Salto <-> Caminar");
            add("gui.gmodmodels.transitions.walk_sprint", "Caminar <-> Correr");
            add("gui.gmodmodels.transitions.walk_idle", "Caminar <-> Quieto");
            add("gui.gmodmodels.transitions.crouch", "Agacharse <-> Pie");
            add("gui.gmodmodels.transitions.swim", "Nadar <-> Tierra");
            add("gui.gmodmodels.transitions.elytra", "Elitros <-> Normal");
            add("gui.gmodmodels.transitions.sit", "Sentarse <-> Pie");
            add("gui.gmodmodels.transitions.held_item", "Objetos en mano");
            add("gui.gmodmodels.transitions.pose_mode", "Pose / Secuencia");
            add("gui.gmodmodels.flex.reset", "Restablecer Flexes");
            add("gui.gmodmodels.apply_playermodel", "Aplicar Playermodel");
            add("gui.gmodmodels.reset_vanilla", "Restablecer a Vanilla");
            add("gui.gmodmodels.spawn_world", "Generar en Mundo");
            add("gui.gmodmodels.undo_last", "Deshacer");
            add("gui.gmodmodels.despawn_all", "Eliminar Todo");
            add("gui.gmodmodels.save_entity", "Guardar Entidad");
            add("gui.gmodmodels.copy_playermodel", "Copiar a Playermodel");
            add("gui.gmodmodels.delete_entity", "Eliminar Entidad");
            add("gui.gmodmodels.close", "Cerrar");

            add("gui.gmodmodels.emote.title", "Rueda de Emotes GMod");
            add("gui.gmodmodels.emote.count", "%s emotes");
            add("gui.gmodmodels.emote.search_hint", "Buscar emotes...");
            add("gui.gmodmodels.emote.category.all", "Todos");
            add("gui.gmodmodels.emote.category.builtin", "Integrados");
            add("gui.gmodmodels.emote.category.general", "General");
            add("gui.gmodmodels.emote.category.custom", "Personalizados");
            add("gui.gmodmodels.emote.stop", "Detener emote");
            add("gui.gmodmodels.emote.active", "Activo: %s");
            add("gui.gmodmodels.emote.wheel_hint", "Clic para reproducir | ★ para fijar favoritos");
            add("gui.gmodmodels.emote.empty_slot", "Vacío");
            add("gui.gmodmodels.emote.no_results", "Ningún emote coincide con el filtro");
            add("gui.gmodmodels.emote.badge.loop", "Bucle");
            add("gui.gmodmodels.emote.badge.walk", "Caminar");
            add("gui.gmodmodels.emote.badge.audio", "Audio");
            add("gui.gmodmodels.emote.camera.orbit_3p", "Cámara: 3ª Persona 360°");
            add("gui.gmodmodels.emote.camera.first_person", "Cámara: 1ª Persona");
            add("gui.gmodmodels.emote.import_gma", "Importar GMA de Emotes");
            add("gui.gmodmodels.emote.reload", "Recargar");
            add("gui.gmodmodels.emote.reloaded_banner", "Recargados %s emote(s)");
            add("gui.gmodmodels.emote.favorites_full", "Rueda llena (8/8) - quita una ★ primero");
            add("gui.gmodmodels.emote.panel_title", "Emote seleccionado");
            add("gui.gmodmodels.emote.play_now", "Reproducir emote");
            add("gui.gmodmodels.emote.open_wheel", "Abrir Rueda de Emotes (K)");
            add("gui.gmodmodels.emote.fav_add", "Fijar en rueda (★)");
            add("gui.gmodmodels.emote.fav_remove", "Quitar de rueda (★)");
            add("gui.gmodmodels.emote.preview_note", "Vista 3D en el modelo activo");

            add("gui.gmodmodels.filter.all", "Todos");
            add("gui.gmodmodels.filter.models", "Modelos");
            add("gui.gmodmodels.filter.weapons", "Armas");
            add("gui.gmodmodels.filter.emotes", "Emotes");
            add("gui.gmodmodels.tag.model", "M");
            add("gui.gmodmodels.tag.weapon", "A");
            add("gui.gmodmodels.tag.emote", "E");
            add("gui.gmodmodels.folders.new_btn", "+ Carpeta");
            add("gui.gmodmodels.folders.name_hint", "Nombre carpeta...");
            add("gui.gmodmodels.folders.rename", "Renombrar");
            add("gui.gmodmodels.folders.delete", "Eliminar");
            add("gui.gmodmodels.folders.picker_title", "Carpetas");
            add("gui.gmodmodels.folders.none", "Sin carpetas aún");
            add("gui.gmodmodels.folders.manage", "Carpetas (%s)");
            add("gui.gmodmodels.folders.created", "Carpeta '%s' creada");
            add("gui.gmodmodels.folders.renamed", "Carpeta renombrada a '%s'");
            add("gui.gmodmodels.folders.deleted", "Carpeta '%s' eliminada");
            add("gui.gmodmodels.folders.duplicate", "Nombre inválido o carpeta duplicada");
            add("gui.gmodmodels.folders.added", "Añadido a '%s'");
            add("gui.gmodmodels.folders.removed", "Quitado de '%s'");

            add("gmodmodels.configuration.title", "Configuración de GMod Models");
            add("gmodmodels.configuration.rendering", "Renderizado");
            add("gmodmodels.configuration.animation", "Animación");
            add("gmodmodels.configuration.transitions", "Transiciones Suaves");
            add("gmodmodels.configuration.missingModelFallback", "Respaldo de Modelo Faltante");
            add("gmodmodels.configuration.forceVanillaShaderFallback", "Forzar Shader Vanilla");
            add("gmodmodels.configuration.enableFirstPersonArms", "Brazos en Primera Persona");
            add("gmodmodels.configuration.renderModelShadows", "Renderizar Sombras de Modelos");
            add("gmodmodels.configuration.enableJiggleBones", "Física de Jiggle Bones");
            add("gmodmodels.configuration.enableFacialFlexes", "Expresiones Faciales (Flexes)");
            add("gmodmodels.configuration.autoBlinkEnabled", "Parpadeo Automático");
            add("gmodmodels.configuration.transitionDurationSeconds", "Duración de Transición (s)");
            add("gmodmodels.configuration.smoothJumpWalkTransition", "Suavizar Salto <-> Caminar");
            add("gmodmodels.configuration.smoothWalkIdleTransition", "Suavizar Caminar <-> Quieto");
            add("gmodmodels.configuration.smoothWalkSprintTransition", "Suavizar Caminar <-> Correr");
            add("gmodmodels.configuration.smoothCrouchTransition", "Suavizar Agacharse <-> Pie");
            add("gmodmodels.configuration.smoothSwimTransition", "Suavizar Nadar <-> Tierra");
            add("gmodmodels.configuration.smoothElytraTransition", "Suavizar Elitros <-> Normal");
            add("gmodmodels.configuration.smoothSitTransition", "Suavizar Sentarse <-> Pie");
            add("gmodmodels.configuration.smoothHeldItemTransition", "Suavizar Objetos en mano");
            add("gmodmodels.configuration.smoothPoseModeTransition", "Suavizar Pose / Secuencia");
            add("gmodmodels.configuration.source_assets", "Recursos de Source");
            add("gmodmodels.configuration.autoMountGarrysModVpks", "Montar VPKs de Garry's Mod");
            add("gmodmodels.configuration.customGarrysModPath", "Ruta de Garry's Mod");
            add("gmodmodels.configuration.workshopSetupCompleted", "Asistente de Workshop completado");
            add("gmodmodels.configuration.workshopContentPath", "Ruta de Workshop de GMod");
        }
    }
}
