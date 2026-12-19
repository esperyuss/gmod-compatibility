package com.gmodmodels.common.command;

import com.gmodmodels.GModModelsMod;
import com.gmodmodels.api.EmoteDefinition;
import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.ModelAppearanceConfig;
import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.api.WeaponCategory;
import com.gmodmodels.common.emote.EmoteCatalog;
import com.gmodmodels.common.entity.GModFigureEntity;
import com.gmodmodels.common.entity.GModNextbotEntity;
import com.gmodmodels.common.gravity.GravityGunManager;
import com.gmodmodels.common.item.GModWeaponItem;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.nextbot.NextbotCatalog;
import com.gmodmodels.common.nextbot.NextbotDefinition;
import com.gmodmodels.common.ragdoll.RagdollSettings;
import com.gmodmodels.common.registry.ModAttachments;
import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.config.WeaponSettingsStore;
import com.gmodmodels.source.gma.AddonAssetDetector;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Registers the {@code /gmodmodel} command suite for managing playermodels and figure entities.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class ModCommands {
    private static final List<String> POSE_MODES = List.of(
            "AUTO", "IDLE", "WAVE", "SIT", "T_POSE", "A_POSE", "SEQUENCE"
    );

    private static final SuggestionProvider<CommandSourceStack> MODEL_ID_SUGGESTIONS = (context, builder) -> {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(
                manager.listModels().stream().map(SourceModelDescriptor::modelId),
                builder
        );
    };

    private static final SuggestionProvider<CommandSourceStack> POSE_MODE_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(POSE_MODES, builder);

    private static final SuggestionProvider<CommandSourceStack> ROTATE_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(List.of("0", "90", "-90", "180"), builder);

    private static final SuggestionProvider<CommandSourceStack> WEAPON_MODE_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(List.of("auto", "melee", "ranged"), builder);

    private static final SuggestionProvider<CommandSourceStack> EMOTE_ID_SUGGESTIONS = (context, builder) -> {
        List<EmoteDefinition> emotes = EmoteCatalog.getInstance().listAll();
        if (emotes == null || emotes.isEmpty()) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(
                emotes.stream().map(EmoteDefinition::id),
                builder
        );
    };

    private static final SuggestionProvider<CommandSourceStack> NEXTBOT_ID_SUGGESTIONS = (context, builder) -> {
        List<NextbotDefinition> nextbots = NextbotCatalog.getInstance().listAll();
        if (nextbots == null || nextbots.isEmpty()) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(
                nextbots.stream().map(NextbotDefinition::id),
                builder
        );
    };

    private static final SuggestionProvider<CommandSourceStack> WEAPON_SEQ_SUGGESTIONS = (context, builder) -> {
        ServerPlayer player = context.getSource().getPlayer();
        ISourceModelManager manager = SourceModelRegistry.get();
        if (player == null || manager == null) {
            return builder.buildFuture();
        }
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            return builder.buildFuture();
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(player.getItemInHand(hand));
        if (!config.isConfigured()) {
            return builder.buildFuture();
        }
        WeaponAnimationMap animMap = manager.getWeaponAnimationMap(config.modelId());
        if (animMap == null || animMap.allSequences().isEmpty()) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(animMap.allSequences(), builder);
    };

    private ModCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private static LiteralArgumentBuilder<CommandSourceStack> recoveryOption(String target) {
        return Commands.literal(target)
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .requires(source -> source.hasPermission(2) || (source.getEntity() instanceof ServerPlayer player
                                && source.getServer().isSingleplayerOwner(player.getGameProfile())))
                        .executes(ctx -> {
                            RagdollSettings settings = RagdollSettings.get(ctx.getSource().getServer());
                            boolean enabled = BoolArgumentType.getBool(ctx, "enabled");
                            settings.set(target.equals("models") ? settings.mobs() : enabled,
                                    target.equals("mobs") ? settings.models() : enabled);
                            return showRecovery(ctx);
                        }));
    }

    private static int showRecovery(CommandContext<CommandSourceStack> ctx) {
        RagdollSettings settings = RagdollSettings.get(ctx.getSource().getServer());
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.ragdoll",
                Boolean.toString(settings.mobs()), Boolean.toString(settings.models())), false);
        return 1;
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("gmodmodel")
                .then(Commands.literal("ragdoll")
                        .executes(ModCommands::showRecovery)
                        .then(recoveryOption("mobs"))
                        .then(recoveryOption("models"))
                        .then(recoveryOption("all")))
                .then(Commands.literal("set")
                        .then(Commands.argument("modelId", StringArgumentType.greedyString())
                                .suggests(MODEL_ID_SUGGESTIONS)
                                .executes(ctx -> setModel(ctx, StringArgumentType.getString(ctx, "modelId")))))
                .then(Commands.literal("clear")
                        .executes(ModCommands::clearModel))
                .then(Commands.literal("reload")
                        .executes(ModCommands::reloadModels))
                .then(Commands.literal("spawn")
                        .executes(ctx -> spawnFigure(ctx, null))
                        .then(Commands.argument("modelId", StringArgumentType.greedyString())
                                .suggests(MODEL_ID_SUGGESTIONS)
                                .executes(ctx -> spawnFigure(ctx, StringArgumentType.getString(ctx, "modelId")))))
                .then(Commands.literal("list")
                        .executes(ModCommands::listModels))
                .then(Commands.literal("bodygroup")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("index", IntegerArgumentType.integer(0))
                                        .executes(ctx -> setBodygroup(
                                                ctx,
                                                StringArgumentType.getString(ctx, "name"),
                                                IntegerArgumentType.getInteger(ctx, "index")
                                        )))))
                .then(Commands.literal("skin")
                        .then(Commands.argument("index", IntegerArgumentType.integer(0))
                                .executes(ctx -> setSkin(ctx, IntegerArgumentType.getInteger(ctx, "index")))))
                .then(Commands.literal("color")
                        .then(Commands.argument("hex", StringArgumentType.greedyString())
                                .executes(ctx -> setColor(ctx, StringArgumentType.getString(ctx, "hex")))))
                .then(Commands.literal("scale")
                        .then(Commands.argument("scale", FloatArgumentType.floatArg(
                                        ModelAppearanceConfig.MIN_SCALE,
                                        ModelAppearanceConfig.MAX_SCALE))
                                .executes(ctx -> setScale(ctx, FloatArgumentType.getFloat(ctx, "scale")))))
                .then(Commands.literal("rotate")
                        .then(Commands.argument("degrees", FloatArgumentType.floatArg(-180.0f, 180.0f))
                                .suggests(ROTATE_SUGGESTIONS)
                                .executes(ctx -> setRotation(ctx, FloatArgumentType.getFloat(ctx, "degrees")))))
                .then(Commands.literal("pose")
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests(POSE_MODE_SUGGESTIONS)
                                .executes(ctx -> setPose(ctx, StringArgumentType.getString(ctx, "mode"), null))
                                .then(Commands.argument("sequence", StringArgumentType.greedyString())
                                        .executes(ctx -> setPose(
                                                ctx,
                                                StringArgumentType.getString(ctx, "mode"),
                                                StringArgumentType.getString(ctx, "sequence")
                                        )))))
                .then(Commands.literal("undo")
                        .executes(ModCommands::undoLastSpawn))
                .then(Commands.literal("despawn")
                        .executes(ModCommands::despawnTarget)
                        .then(Commands.literal("target")
                                .executes(ModCommands::despawnTarget))
                        .then(Commands.literal("mine")
                                .executes(ctx -> despawnFigures(ctx, false, 0.0)))
                        .then(Commands.literal("all")
                                .executes(ctx -> despawnFigures(ctx, true, 0.0)))
                        .then(Commands.literal("radius")
                                .then(Commands.argument("blocks", FloatArgumentType.floatArg(1.0f, 256.0f))
                                        .executes(ctx -> despawnFigures(
                                                ctx, false, FloatArgumentType.getFloat(ctx, "blocks"))))))
                .then(Commands.literal("weapon")
                        .then(Commands.literal("give")
                                .then(Commands.argument("modelId", StringArgumentType.greedyString())
                                        .suggests(MODEL_ID_SUGGESTIONS)
                                        .executes(ctx -> weaponGive(ctx, StringArgumentType.getString(ctx, "modelId")))))
                        .then(Commands.literal("damage")
                                .then(Commands.argument("value", FloatArgumentType.floatArg(0.5f, 200.0f))
                                        .executes(ctx -> weaponSetDamage(ctx, FloatArgumentType.getFloat(ctx, "value")))))
                        .then(Commands.literal("firerate")
                                .then(Commands.argument("rps", FloatArgumentType.floatArg(
                                                GModWeaponConfig.MIN_FIRE_RATE_RPS,
                                                GModWeaponConfig.MAX_FIRE_RATE_RPS))
                                        .executes(ctx -> weaponSetFireRate(ctx, FloatArgumentType.getFloat(ctx, "rps")))))
                        .then(Commands.literal("mode")
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .suggests(WEAPON_MODE_SUGGESTIONS)
                                        .executes(ctx -> weaponSetMode(ctx, StringArgumentType.getString(ctx, "mode")))))
                        .then(Commands.literal("anim")
                                .then(Commands.argument("sequence", StringArgumentType.greedyString())
                                        .suggests(WEAPON_SEQ_SUGGESTIONS)
                                        .executes(ctx -> weaponPlayAnim(ctx, StringArgumentType.getString(ctx, "sequence")))))
                        .then(Commands.literal("info")
                                .executes(ModCommands::weaponInfo)))
                .then(Commands.literal("emote")
                        .then(Commands.literal("play")
                                .then(Commands.argument("id", StringArgumentType.greedyString())
                                        .suggests(EMOTE_ID_SUGGESTIONS)
                                        .executes(ctx -> emotePlay(ctx, StringArgumentType.getString(ctx, "id")))))
                        .then(Commands.literal("stop")
                                .executes(ModCommands::emoteStop))
                        .then(Commands.literal("list")
                                .executes(ModCommands::emoteList))
                        .then(Commands.argument("id", StringArgumentType.greedyString())
                                .suggests(EMOTE_ID_SUGGESTIONS)
                                .executes(ctx -> emotePlay(ctx, StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("nextbot")
                        .then(Commands.literal("spawn")
                                .executes(ctx -> nextbotSpawn(ctx, null))
                                .then(Commands.argument("id", StringArgumentType.greedyString())
                                        .suggests(NEXTBOT_ID_SUGGESTIONS)
                                        .executes(ctx -> nextbotSpawn(ctx, StringArgumentType.getString(ctx, "id")))))
                        .then(Commands.literal("list")
                                .executes(ModCommands::nextbotList))
                        .then(Commands.literal("clear")
                                .executes(ModCommands::nextbotClear))
                        .then(Commands.literal("detect")
                                .then(Commands.argument("path", StringArgumentType.greedyString())
                                        .executes(ctx -> nextbotDetect(ctx, StringArgumentType.getString(ctx, "path"))))))
        );
    }

    private static int setModel(CommandContext<CommandSourceStack> ctx, String modelId) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String canonicalId = resolveCanonicalModelId(modelId);
        float perModelRot = ModAttachments.getPlayerModelRotation(player, canonicalId);
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player)
                .withModelId(canonicalId)
                .withYawOffsetDeg(perModelRot);
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.set", canonicalId), false);
        return 1;
    }

    private static int clearModel(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModAttachments.setPlayerAppearance(player, ModelAppearanceConfig.DEFAULT);
        ModNetworking.syncPlayerAppearance(player);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.clear"), false);
        return 1;
    }

    private static int reloadModels(CommandContext<CommandSourceStack> ctx) {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.no_manager"));
            return 0;
        }
        manager.reloadAll();
        int count = manager.listModels().size();
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.reload", count), false);
        return count;
    }

    private static int spawnFigure(CommandContext<CommandSourceStack> ctx, String modelId) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModelAppearanceConfig base = ModAttachments.getPlayerAppearance(player);
        ModelAppearanceConfig config;
        if (modelId != null && !modelId.isBlank()) {
            String canonicalId = resolveCanonicalModelId(modelId);
            float perModelRot = ModAttachments.getPlayerModelRotation(player, canonicalId);
            config = base.withModelId(canonicalId).withYawOffsetDeg(perModelRot);
        } else {
            config = base;
        }
        GModFigureEntity spawned = ModNetworking.spawnFigureInFrontOf(player, config);
        String label = spawned.getAppearance().isActive() ? spawned.getAppearance().modelId() : "<default>";
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.spawn", label), false);
        return 1;
    }

    private static int listModels(CommandContext<CommandSourceStack> ctx) {
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager == null) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.no_manager"));
            return 0;
        }
        List<SourceModelDescriptor> models = manager.listModels();
        if (models.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.list_empty"), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.list_header", models.size()), false);
        for (SourceModelDescriptor desc : models) {
            ctx.getSource().sendSuccess(() -> Component.literal(" - " + desc.modelId() + " (" + desc.displayName() + " [" + desc.sourceOrigin() + "])"), false);
        }
        return models.size();
    }

    private static int setBodygroup(CommandContext<CommandSourceStack> ctx, String name, int index)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player).withBodygroup(name, index);
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.bodygroup", name, index), false);
        return 1;
    }

    private static int setSkin(CommandContext<CommandSourceStack> ctx, int index) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player).withSkin(index);
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.skin", index), false);
        return 1;
    }

    private static int setColor(CommandContext<CommandSourceStack> ctx, String rawHex) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String cleaned = rawHex.trim();
        if (cleaned.startsWith("#")) {
            cleaned = cleaned.substring(1);
        } else if (cleaned.startsWith("0x") || cleaned.startsWith("0X")) {
            cleaned = cleaned.substring(2);
        }
        int rgb;
        try {
            rgb = Integer.parseInt(cleaned, 16) & 0x00FFFFFF;
        } catch (NumberFormatException ex) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.invalid_color", rawHex));
            return 0;
        }
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player).withPlayerColorRgb(rgb);
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        String formatted = String.format(Locale.ROOT, "#%06X", rgb);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.color", formatted), false);
        return 1;
    }

    private static int setScale(CommandContext<CommandSourceStack> ctx, float scale) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player).withScale(scale);
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.scale", updated.scale()), false);
        return 1;
    }

    private static int setRotation(CommandContext<CommandSourceStack> ctx, float degrees) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModelAppearanceConfig current = ModAttachments.getPlayerAppearance(player);
        if (!current.isActive()) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.rotate.no_model"));
            return 0;
        }
        ModelAppearanceConfig updated = current.withYawOffsetDeg(degrees);
        ModAttachments.setPlayerAppearance(player, updated);
        ModAttachments.setPlayerModelRotation(player, updated.modelId(), updated.yawOffsetDeg());
        ModNetworking.syncPlayerAppearance(player);
        ModNetworking.syncModelRotationToPlayer(player, updated.modelId(), updated.yawOffsetDeg());
        String formatted = String.format(Locale.ROOT, "%.0f", updated.yawOffsetDeg());
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.rotate", formatted), false);
        return 1;
    }

    private static String resolveCanonicalModelId(String input) {
        String trimmed = input != null ? input.trim() : "";
        if (trimmed.isEmpty()) {
            return "";
        }
        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null) {
            for (SourceModelDescriptor desc : manager.listModels()) {
                if (desc.modelId().equalsIgnoreCase(trimmed)) {
                    return desc.modelId();
                }
            }
        }
        return trimmed;
    }

    private static int setPose(CommandContext<CommandSourceStack> ctx, String mode, String sequence)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String normalizedMode = mode.trim().toUpperCase(Locale.ROOT);
        ModelAppearanceConfig updated = ModAttachments.getPlayerAppearance(player).withPoseMode(normalizedMode);
        if (sequence != null) {
            updated = updated.withSequenceName(sequence.trim());
        }
        ModAttachments.setPlayerAppearance(player, updated);
        ModNetworking.syncPlayerAppearance(player);
        String finalMode = updated.poseMode();
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.pose", finalMode), false);
        return 1;
    }

    private static int undoLastSpawn(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        return GravityGunManager.undoLastSpawn(player) ? 1 : 0;
    }

    private static int despawnTarget(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        return GravityGunManager.despawnTargetedOrHeld(player) ? 1 : 0;
    }

    private static int despawnFigures(CommandContext<CommandSourceStack> ctx, boolean allInDimension, double radius)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        return GravityGunManager.despawnFigures(player, allInDimension, radius);
    }

    private static int weaponGive(CommandContext<CommandSourceStack> ctx, String modelId) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String canonicalId = resolveCanonicalModelId(modelId);
        if (canonicalId.isBlank()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.invalid_model", "Specify a valid weapon model ID"));
            return 0;
        }

        GModWeaponConfig config = WeaponClassifier.buildDefaultConfig(
                SourceModelRegistry.get(),
                canonicalId,
                WeaponSettingsStore.getInstance()
        );
        ItemStack weaponStack = GModWeaponItem.createStack(config);
        if (player.getMainHandItem().isEmpty()) {
            player.setItemInHand(InteractionHand.MAIN_HAND, weaponStack);
        } else if (!player.getInventory().add(weaponStack)) {
            player.drop(weaponStack, false);
        }
        player.inventoryMenu.broadcastChanges();
        ModNetworking.broadcastWeaponAnim(player, InteractionHand.MAIN_HAND, WeaponAnimSlot.DRAW, "");

        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.weapon.give",
                "Gave GMod weapon: %s (%s)",
                config.modelId(),
                config.category().serializedName()
        ), false);
        return 1;
    }

    private static int weaponSetDamage(CommandContext<CommandSourceStack> ctx, float value) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first"));
            return 0;
        }
        ItemStack stack = player.getItemInHand(hand);
        GModWeaponConfig current = GModWeaponItem.getConfig(stack);
        if (!current.isConfigured()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.unconfigured", "Configure the held weapon with a model first"));
            return 0;
        }

        GModWeaponConfig updated = current.isMelee()
                ? current.withMeleeDamage(value)
                : current.withRangedDamage(value);
        GModWeaponItem.applyConfig(stack, updated);
        WeaponSettingsStore.getInstance().saveFromConfig(updated);
        player.inventoryMenu.broadcastChanges();

        float appliedDamage = updated.isMelee() ? updated.meleeDamage() : updated.rangedDamage();
        String formatted = String.format(Locale.ROOT, "%.1f", appliedDamage);
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.weapon.damage",
                "Set %s weapon damage to %s",
                updated.category().serializedName(),
                formatted
        ), false);
        return 1;
    }

    private static int weaponSetFireRate(CommandContext<CommandSourceStack> ctx, float rps) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first"));
            return 0;
        }
        ItemStack stack = player.getItemInHand(hand);
        GModWeaponConfig current = GModWeaponItem.getConfig(stack);
        if (!current.isConfigured()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.unconfigured", "Configure the held weapon with a model first"));
            return 0;
        }

        GModWeaponConfig updated = current.withFireRateRps(rps);
        GModWeaponItem.applyConfig(stack, updated);
        WeaponSettingsStore.getInstance().saveFromConfig(updated);
        player.inventoryMenu.broadcastChanges();

        String formatted = String.format(Locale.ROOT, "%.1f", updated.fireRateRps());
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.weapon.firerate",
                "Set weapon fire rate to %s arrows/s",
                formatted
        ), false);
        return 1;
    }

    private static int weaponSetMode(CommandContext<CommandSourceStack> ctx, String rawMode) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first"));
            return 0;
        }
        ItemStack stack = player.getItemInHand(hand);
        GModWeaponConfig current = GModWeaponItem.getConfig(stack);
        if (!current.isConfigured()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.unconfigured", "Configure the held weapon with a model first"));
            return 0;
        }

        String norm = rawMode != null ? rawMode.trim().toLowerCase(Locale.ROOT) : "";
        GModWeaponConfig updated;
        String modeLabel;
        switch (norm) {
            case "auto" -> {
                WeaponClassifier.ClassificationResult detected =
                        WeaponClassifier.classify(SourceModelRegistry.get(), current.modelId());
                updated = current.withAutoCategory(detected.category());
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_auto_set",
                        updated.category().serializedName()).getString();
            }
            case "melee" -> {
                updated = current.withCategoryOverride(WeaponCategory.MELEE);
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_melee_short").getString();
            }
            case "ranged" -> {
                updated = current.withCategoryOverride(WeaponCategory.RANGED);
                modeLabel = Component.translatable("gui.gmodmodels.weapon.mode_ranged_short").getString();
            }
            default -> {
                ctx.getSource().sendFailure(Component.translatableWithFallback(
                        "command.gmodmodels.weapon.invalid_mode",
                        "Invalid weapon mode '%s' (expected auto, melee, or ranged)",
                        rawMode
                ));
                return 0;
            }
        }

        GModWeaponItem.applyConfig(stack, updated);
        WeaponSettingsStore.getInstance().saveFromConfig(updated);
        player.inventoryMenu.broadcastChanges();
        ModNetworking.broadcastWeaponAnim(player, hand, WeaponAnimSlot.DRAW, "");

        String finalLabel = modeLabel;
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.weapon.mode",
                "Set weapon mode to %s",
                finalLabel
        ), false);
        return 1;
    }

    private static int weaponPlayAnim(CommandContext<CommandSourceStack> ctx, String sequence)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first"));
            return 0;
        }
        ItemStack stack = player.getItemInHand(hand);
        GModWeaponConfig current = GModWeaponItem.getConfig(stack);
        if (!current.isConfigured()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.unconfigured", "Configure the held weapon with a model first"));
            return 0;
        }
        String trimmed = sequence != null ? sequence.trim() : "";
        if (trimmed.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.invalid_anim", "Specify a sequence name"));
            return 0;
        }

        ModNetworking.broadcastWeaponAnim(player, hand, WeaponAnimSlot.CUSTOM, trimmed);
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.weapon.anim",
                "Triggered weapon animation: %s",
                trimmed
        ), false);
        return 1;
    }

    private static int weaponInfo(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        InteractionHand hand = findHeldWeaponHand(player);
        if (hand == null) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.weapon.not_holding", "Hold a GMod Weapon first"));
            return 0;
        }
        GModWeaponConfig config = GModWeaponItem.getConfig(player.getItemInHand(hand));
        if (!config.isConfigured()) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "command.gmodmodels.weapon.info_unconfigured",
                    "Held GMod Weapon is unconfigured (press G to configure)"
            ), false);
            return 1;
        }

        String modeText = config.category().serializedName() + " [" + Component.translatable(
                config.manualCategory() ? "gui.gmodmodels.weapon.info.manual" : "gui.gmodmodels.weapon.info.auto"
        ).getString() + "]";
        String worldText = config.worldModelId().isBlank()
                ? Component.translatable("gui.gmodmodels.weapon.info.same_model").getString()
                : config.worldModelId();
        ISourceModelManager manager = SourceModelRegistry.get();
        WeaponAnimationMap animMap = manager != null ? manager.getWeaponAnimationMap(config.modelId()) : null;
        int seqCount = animMap != null ? animMap.sequenceCount() : 0;

        String summary = String.format(
                Locale.ROOT,
                "Weapon: %s | World: %s | Mode: %s | Melee: %.1f dmg / %.1f spd | Ranged: %.1f dmg / %.1f rps | Seqs: %d",
                config.modelId(),
                worldText,
                modeText,
                config.meleeDamage(),
                config.meleeAttackSpeed(),
                config.rangedDamage(),
                config.fireRateRps(),
                seqCount
        );
        ctx.getSource().sendSuccess(() -> Component.literal(summary), false);
        return 1;
    }

    private static int emotePlay(CommandContext<CommandSourceStack> ctx, String rawId) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String trimmed = rawId != null ? rawId.trim() : "";
        if (trimmed.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "command.gmodmodels.emote.invalid_id", "Specify an emote ID"));
            return 0;
        }
        EmoteDefinition def = EmoteCatalog.getInstance().findById(trimmed);
        String canonicalId = def != null ? def.id() : trimmed;
        String label = (def != null && !def.displayName().isBlank()) ? def.displayName() : canonicalId;
        ModNetworking.startServerEmote(player, canonicalId, player.getYRot());
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.emote.play",
                "Playing emote: %s",
                label
        ), false);
        return 1;
    }

    private static int emoteStop(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ModNetworking.stopServerEmote(player);
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.emote.stop",
                "Stopped emote"
        ), false);
        return 1;
    }

    private static int emoteList(CommandContext<CommandSourceStack> ctx) {
        List<EmoteDefinition> all = EmoteCatalog.getInstance().listAll();
        if (all == null || all.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "command.gmodmodels.emote.list_empty",
                    "No emotes loaded"
            ), false);
            return 0;
        }
        int total = all.size();
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "command.gmodmodels.emote.list_header",
                "Loaded emotes (%s):",
                total
        ), false);
        int limit = Math.min(total, 30);
        for (int i = 0; i < limit; i++) {
            EmoteDefinition def = all.get(i);
            String category = (def.category() != null && !def.category().isBlank())
                    ? def.category()
                    : Component.translatable("command.gmodmodels.emote.list_category_general").getString();
            String line = Component.translatable("command.gmodmodels.emote.list_item",
                    def.id(), def.displayName(), category).getString();
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        if (total > limit) {
            int remaining = total - limit;
            ctx.getSource().sendSuccess(() -> Component.translatable(
                    "command.gmodmodels.emote.list_more", remaining
            ), false);
        }
        return total;
    }

    private static int nextbotSpawn(CommandContext<CommandSourceStack> ctx, String id) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        HitResult hit = player.pick(6.0, 0.0f, false);
        double spawnX;
        double spawnY;
        double spawnZ;
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            Vec3 loc = blockHit.getLocation();
            Direction face = blockHit.getDirection();
            spawnX = loc.x + face.getStepX() * 0.55;
            spawnY = face == Direction.DOWN ? loc.y - GModNextbotEntity.DEFAULT_BASE_HEIGHT_BLOCKS : loc.y;
            spawnZ = loc.z + face.getStepZ() * 0.55;
        } else {
            Vec3 look = player.getLookAngle();
            Vec3 horiz = new Vec3(look.x, 0.0, look.z);
            if (horiz.lengthSqr() < 1.0e-4) {
                horiz = Vec3.directionFromRotation(0.0f, player.getYRot());
            } else {
                horiz = horiz.normalize();
            }
            Vec3 ahead = player.position().add(horiz.scale(2.5));
            spawnX = ahead.x;
            spawnY = player.getY();
            spawnZ = ahead.z;
        }
        GModNextbotEntity spawned = ModNetworking.spawnNextbotAt(player.serverLevel(), player, id, spawnX, spawnY, spawnZ);
        if (spawned == null) {
            return 0;
        }
        String label = spawned.getNextbotId();
        ctx.getSource().sendSuccess(() -> Component.translatable("message.gmodmodels.nextbot.spawned", label), false);
        return 1;
    }

    private static int nextbotList(CommandContext<CommandSourceStack> ctx) {
        List<NextbotDefinition> all = NextbotCatalog.getInstance().listAll();
        if (all == null || all.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.nextbot.list_empty"), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.nextbot.list_header", all.size()), false);
        for (NextbotDefinition def : all) {
            String audioTag = def.hasChaseSound()
                    ? Component.translatable("screen.gmodmodels.nextbot_browser.badge_has_sound").getString()
                    : Component.translatable("screen.gmodmodels.nextbot_browser.badge_no_sound").getString();
            String line = " - " + def.id() + " (" + def.displayName() + ") [" + audioTag + "]";
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return all.size();
    }

    private static int nextbotClear(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        List<GModNextbotEntity> toRemove = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof GModNextbotEntity nextbot && !nextbot.isRemoved()) {
                toRemove.add(nextbot);
            }
        }
        for (GModNextbotEntity nextbot : toRemove) {
            nextbot.despawnWithEffect();
        }
        int count = toRemove.size();
        ctx.getSource().sendSuccess(() -> Component.translatable("command.gmodmodels.nextbot.cleared", count), false);
        return count;
    }

    private static int nextbotDetect(CommandContext<CommandSourceStack> ctx, String rawPath) {
        String cleaned = rawPath != null ? rawPath.trim() : "";
        if ((cleaned.startsWith("\"") && cleaned.endsWith("\"") && cleaned.length() >= 2)
                || (cleaned.startsWith("'") && cleaned.endsWith("'") && cleaned.length() >= 2)) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.nextbot.detect_invalid", rawPath));
            return 0;
        }
        Path path;
        try {
            path = Path.of(cleaned);
        } catch (InvalidPathException ex) {
            ctx.getSource().sendFailure(Component.translatable("command.gmodmodels.nextbot.detect_invalid", cleaned));
            return 0;
        }
        AddonAssetDetector.DetectionResult result = AddonAssetDetector.detectPath(path);
        String confidencePct = String.format(Locale.ROOT, "%.0f%%", result.confidence() * 100.0f);
        String kinds = result.detectedKinds().stream().map(Enum::name).collect(Collectors.joining(", "));
        String ids = result.nextbotIds().isEmpty() ? "-" : String.join(", ", result.nextbotIds());
        String summary = result.primaryKind().name() + " (" + confidencePct + ") [" + kinds + "] IDs: " + ids;
        ctx.getSource().sendSuccess(() -> Component.translatable("message.gmodmodels.nextbot.detected", summary), false);
        for (String reason : result.reasons()) {
            ctx.getSource().sendSuccess(() -> Component.literal(" - " + reason), false);
        }
        return 1;
    }

    private static InteractionHand findHeldWeaponHand(ServerPlayer player) {
        if (player.getMainHandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.MAIN_HAND;
        }
        if (player.getOffhandItem().getItem() instanceof GModWeaponItem) {
            return InteractionHand.OFF_HAND;
        }
        return null;
    }
}
