package com.gmodmodels.common.item;

import com.gmodmodels.api.GModWeaponConfig;
import com.gmodmodels.api.ISourceModelManager;
import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceModelRegistry;
import com.gmodmodels.api.SourceSequenceEvent;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.client.api.GModClientBridgeRegistry;
import com.gmodmodels.client.api.IGModClientBridge;
import com.gmodmodels.common.entity.GModProjectileEntity;
import com.gmodmodels.common.network.ModNetworking;
import com.gmodmodels.common.registry.ModDataComponents;
import com.gmodmodels.common.registry.ModEntities;
import com.gmodmodels.common.registry.ModItems;
import com.gmodmodels.common.weapon.GModWeaponCombatEvents;
import com.gmodmodels.common.weapon.WeaponClassifier;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.common.weapon.WeaponProjectileSpec;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.ItemAbility;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Dynamic Source/GMod weapon item supporting both melee (full vanilla sword parity, blocking, and charged lunge)
 * and ranged (continuous rapid-fire arrow stream with exact fractional cadence) combat modes.
 *
 * <p>100% dedicated-server safe (no client, LWJGL, or Blaze3D imports).
 */
public class GModWeaponItem extends Item {
    public static final int MAX_USE_DURATION_TICKS = 72000;
    public static final String RAPID_ARROW_TAG = "gmodmodels_rapid_arrow";
    public static final float RAPID_ARROW_SPEED = 3.0f;
    public static final float RAPID_ARROW_INACCURACY = 0.5f;

    private static final float COBWEB_DESTROY_SPEED = 15.0f;
    private static final float SWORD_EFFICIENT_DESTROY_SPEED = 1.5f;

    public GModWeaponItem(Properties properties) {
        super(properties);
    }

    /**
     * Returns the {@link GModWeaponConfig} stored on {@code stack}, or {@link GModWeaponConfig#DEFAULT}.
     */
    public static GModWeaponConfig getConfig(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return GModWeaponConfig.DEFAULT;
        }
        GModWeaponConfig stored = stack.get(ModDataComponents.WEAPON_CONFIG.get());
        return stored != null ? stored : GModWeaponConfig.DEFAULT;
    }

    /**
     * Applies {@code config} to {@code stack}, synchronizing {@link ModDataComponents#WEAPON_CONFIG}
     * and {@link DataComponents#ATTRIBUTE_MODIFIERS} for melee or ranged combat.
     */
    public static void applyConfig(@Nullable ItemStack stack, @Nullable GModWeaponConfig config) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        GModWeaponConfig normalized = config != null ? config : GModWeaponConfig.DEFAULT;
        stack.set(ModDataComponents.WEAPON_CONFIG.get(), normalized);

        if (normalized.isMelee()) {
            ItemAttributeModifiers modifiers = ItemAttributeModifiers.builder()
                    .add(
                            Attributes.ATTACK_DAMAGE,
                            new AttributeModifier(
                                    Item.BASE_ATTACK_DAMAGE_ID,
                                    normalized.meleeDamage() - 1.0,
                                    AttributeModifier.Operation.ADD_VALUE
                            ),
                            EquipmentSlotGroup.MAINHAND
                    )
                    .add(
                            Attributes.ATTACK_SPEED,
                            new AttributeModifier(
                                    Item.BASE_ATTACK_SPEED_ID,
                                    normalized.meleeAttackSpeed() - 4.0,
                                    AttributeModifier.Operation.ADD_VALUE
                            ),
                            EquipmentSlotGroup.MAINHAND
                    )
                    .build();
            stack.set(DataComponents.ATTRIBUTE_MODIFIERS, modifiers);
        } else {
            stack.set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        }
    }

    /**
     * Creates a configured {@link GModWeaponItem} stack with attributes applied.
     */
    public static ItemStack createStack(@Nullable GModWeaponConfig config) {
        ItemStack stack = new ItemStack(ModItems.GMOD_WEAPON.get());
        applyConfig(stack, config);
        return stack;
    }

    /**
     * Returns {@code true} when {@code player} is actively right-click blocking with a melee {@link GModWeaponItem}.
     */
    public static boolean isWeaponBlocking(@Nullable Player player) {
        if (player == null || !player.isUsingItem()) {
            return false;
        }
        ItemStack activeStack = player.getUseItem();
        if (activeStack == null || activeStack.isEmpty()) {
            InteractionHand usedHand = player.getUsedItemHand();
            activeStack = usedHand != null ? player.getItemInHand(usedHand) : ItemStack.EMPTY;
        }
        return activeStack != null
                && !activeStack.isEmpty()
                && activeStack.getItem() instanceof GModWeaponItem
                && getConfig(activeStack).isMelee();
    }

    @Override
    public boolean canPerformAction(ItemStack stack, ItemAbility itemAbility) {
        return getConfig(stack).isMelee() && ItemAbilities.DEFAULT_SWORD_ACTIONS.contains(itemAbility);
    }

    @Override
    public boolean canAttackBlock(BlockState state, Level level, BlockPos pos, Player player) {
        if (player != null && getConfig(player.getMainHandItem()).isMelee()) {
            return !player.isCreative();
        }
        return super.canAttackBlock(state, level, pos, player);
    }

    @Override
    public float getDestroySpeed(ItemStack stack, BlockState state) {
        if (getConfig(stack).isMelee()) {
            if (state.is(Blocks.COBWEB)) {
                return COBWEB_DESTROY_SPEED;
            }
            if (state.is(BlockTags.SWORD_EFFICIENT)) {
                return SWORD_EFFICIENT_DESTROY_SPEED;
            }
        }
        return super.getDestroySpeed(stack, state);
    }

    @Override
    public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        GModWeaponConfig config = getConfig(stack);
        if (config.isConfigured() && config.isMelee() && !attacker.level().isClientSide()) {
            InteractionHand hand = attacker.getOffhandItem() == stack
                    ? InteractionHand.OFF_HAND
                    : InteractionHand.MAIN_HAND;
            WeaponAnimSlot slot = attacker.isCrouching()
                    ? WeaponAnimSlot.CROUCH_ATTACK
                    : WeaponAnimSlot.PRIMARY_HIT;
            ModNetworking.broadcastWeaponAnim(attacker, hand, slot, "");
        }
        return config.isMelee();
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        GModWeaponConfig config = getConfig(stack);
        if (!config.isConfigured()) {
            if (level.isClientSide()) {
                IGModClientBridge bridge = GModClientBridgeRegistry.get();
                if (bridge != null) {
                    bridge.openWeaponConfigScreen("");
                }
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }

        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseDuration) {
        if (level.isClientSide()) {
            return;
        }
        GModWeaponConfig config = getConfig(stack);
        if (!config.isConfigured() || !config.isRanged()) {
            return;
        }

        int elapsed = getUseDuration(stack, entity) - remainingUseDuration;
        int shots = GModWeaponCombatEvents.computeRapidArrowShotsAtTick(elapsed, config.fireRateRps());
        if (shots <= 0) {
            return;
        }

        InteractionHand hand = entity.getUsedItemHand();
        long gameTick = level.getGameTime();
        ISourceModelManager manager = SourceModelRegistry.get();
        WeaponProjectileSpec spec = WeaponProjectileSpec.resolve(manager, config.modelId(), config.worldModelId());
        float perProjDamage = spec.perProjectileDamage(config.rangedDamage());
        boolean hasAddonSound = hasAddonFiringSound(manager, config.modelId(), config.worldModelId());

        for (int i = 0; i < shots; i++) {
            if (!GModWeaponCombatEvents.tryConsumeRapidFireSlot(entity.getUUID(), gameTick, config.fireRateRps())) {
                break;
            }
            var launch = GModProjectileEntity.computeLaunch(entity, hand, config);
            for (int p = 0; p < spec.pelletCount(); p++) {
                GModProjectileEntity proj = new GModProjectileEntity(ModEntities.GMOD_PROJECTILE.get(), level);
                proj.setOwner(entity);
                proj.configure(spec, perProjDamage);
                proj.launch(launch, spec.speed(), spec.spreadDeg());
                level.addFreshEntity(proj);
            }

            if (!hasAddonSound) {
                playFallbackFiringSound(level, entity, spec.kind());
            }
            ModNetworking.broadcastWeaponAnim(entity, hand, WeaponAnimSlot.PRIMARY_ATTACK, "");
        }
    }

    private static void playFallbackFiringSound(
            Level level,
            LivingEntity entity,
            WeaponProjectileSpec.ProjectileKind kind
    ) {
        SoundEvent sound = switch (kind) {
            case ROCKET -> SoundEvents.FIREWORK_ROCKET_LAUNCH;
            case GRENADE -> SoundEvents.FIRECHARGE_USE;
            case BOLT -> SoundEvents.CROSSBOW_SHOOT;
            case ENERGY -> SoundEvents.TRIDENT_THROW.value();
            default -> SoundEvents.FIREWORK_ROCKET_BLAST;
        };
        float volume = switch (kind) {
            case ROCKET, GRENADE -> 0.90f;
            case SHOTGUN_PELLET -> 0.70f;
            default -> 0.55f;
        };
        float pitch = switch (kind) {
            case ROCKET, GRENADE -> 0.90f + level.getRandom().nextFloat() * 0.15f;
            case BOLT, ENERGY -> 1.05f + level.getRandom().nextFloat() * 0.15f;
            case HEAVY_BULLET, SHOTGUN_PELLET -> 1.15f + level.getRandom().nextFloat() * 0.15f;
            default -> 1.60f + level.getRandom().nextFloat() * 0.20f;
        };
        level.playSound(null, entity.getX(), entity.getY(), entity.getZ(), sound, SoundSource.PLAYERS, volume, pitch);
    }

    private static boolean hasAddonFiringSound(
            @Nullable ISourceModelManager manager,
            @Nullable String modelId,
            @Nullable String worldModelId
    ) {
        if (manager == null || modelId == null || modelId.isBlank()) {
            return false;
        }
        WeaponLuaHints hints = manager.getWeaponLuaHints(modelId, worldModelId);
        if (hints != null) {
            if (!hints.tfa().primarySound().isBlank()
                    && !WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, hints.tfa().primarySound()).isEmpty()) {
                return true;
            }
            for (String emitted : hints.emittedSounds()) {
                String low = emitted.toLowerCase(Locale.ROOT);
                if ((low.contains("fire") || low.contains("shoot") || low.contains("shot")
                        || low.contains("gunshot") || low.contains("blast") || low.contains("launch"))
                        && !WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, emitted).isEmpty()) {
                    return true;
                }
            }
        }
        SourceModelMetadata meta = manager.getMetadata(modelId);
        if (meta != null) {
            for (SourceSequenceMeta seq : meta.sequences()) {
                String nameLower = seq.name().toLowerCase(Locale.ROOT);
                if (nameLower.contains("fire") || nameLower.contains("shoot") || nameLower.contains("attack")) {
                    for (SourceSequenceEvent ev : seq.events()) {
                        if (ev.isSoundEvent()
                                && !WeaponClassifier.resolveSoundPaths(manager, modelId, worldModelId, ev.options()).isEmpty()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        return MAX_USE_DURATION_TICKS;
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.NONE;
    }

    @Override
    public boolean shouldCauseReequipAnimation(ItemStack oldStack, ItemStack newStack, boolean slotChanged) {
        if (slotChanged || !ItemStack.isSameItem(oldStack, newStack)) {
            return true;
        }
        return !getConfig(oldStack).modelId().equals(getConfig(newStack).modelId());
    }

    @Override
    public Component getName(ItemStack stack) {
        GModWeaponConfig config = getConfig(stack);
        if (!config.isConfigured()) {
            return super.getName(stack);
        }

        ISourceModelManager manager = SourceModelRegistry.get();
        if (manager != null) {
            WeaponLuaHints hints = manager.getWeaponLuaHints(config.modelId(), config.worldModelId());
            if (hints != null && !hints.printName().isBlank()) {
                return Component.literal(hints.printName());
            }
        }

        String formatted = formatModelDisplayName(config.modelId());
        return formatted.isEmpty() ? super.getName(stack) : Component.literal(formatted);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        GModWeaponConfig config = getConfig(stack);
        if (!config.isConfigured()) {
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.unconfigured",
                    "Unconfigured - Right-click or press G to customize"
            ).withStyle(ChatFormatting.GRAY));
            return;
        }

        if (config.isMelee()) {
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.mode.melee",
                    "Mode: Melee (Sword)"
            ).withStyle(ChatFormatting.AQUA));
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.melee_stats",
                    "Damage: %s | Attack Speed: %s",
                    formatStat(config.meleeDamage()),
                    formatStat(config.meleeAttackSpeed())
            ).withStyle(ChatFormatting.GRAY));
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.melee_controls",
                    "Hold Right-click: Block (70%%) | N: Lunge"
            ).withStyle(ChatFormatting.DARK_GRAY));
        } else {
            WeaponProjectileSpec spec = WeaponProjectileSpec.resolve(
                    SourceModelRegistry.get(), config.modelId(), config.worldModelId());
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.mode.ranged",
                    "Mode: Ranged (%s)",
                    spec.shortDisplayComponent()
            ).withStyle(ChatFormatting.GOLD));
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.ranged_stats",
                    "Damage: %s | Fire Rate: %s/s",
                    formatStat(config.rangedDamage()),
                    formatStat(config.fireRateRps())
            ).withStyle(ChatFormatting.GRAY));
            tooltip.add(Component.translatableWithFallback(
                    "tooltip.gmodmodels.weapon.ranged_controls",
                    "Hold Right-click: Continuous rapid-fire"
            ).withStyle(ChatFormatting.DARK_GRAY));
        }

        tooltip.add(Component.translatableWithFallback(
                "tooltip.gmodmodels.weapon.model",
                "Model: %s",
                config.modelId()
        ).withStyle(ChatFormatting.DARK_GRAY));
        tooltip.add(Component.translatableWithFallback(
                "tooltip.gmodmodels.weapon.hint",
                "Press G to customize | B: Cycle animations"
        ).withStyle(ChatFormatting.DARK_GRAY));
    }

    /**
     * Derives a clean human-readable weapon name from a Source {@code modelId}.
     */
    public static String formatModelDisplayName(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return "";
        }
        String norm = modelId.trim().replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        String base = slash >= 0 ? norm.substring(slash + 1) : norm;
        if (base.toLowerCase(Locale.ROOT).endsWith(".mdl")) {
            base = base.substring(0, base.length() - 4);
        }
        String lower = base.toLowerCase(Locale.ROOT);
        if ((lower.startsWith("c_") || lower.startsWith("v_") || lower.startsWith("w_")) && base.length() > 2) {
            base = base.substring(2);
        }

        String[] parts = base.split("[_\\-\\s]+");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                out.append(part.substring(1));
            }
        }
        return out.toString();
    }

    private static String formatStat(float value) {
        if (Math.abs(value - Math.round(value)) < 0.05f) {
            return Integer.toString(Math.round(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
