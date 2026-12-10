package com.gmodmodels.common.weapon;

import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceSequence;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Maps every sequence on a {@link LoadedSourceModel} (using both sequence name and MDL
 * {@code ACT_VM_*} activity metadata) into semantic {@link WeaponAnimSlot} buckets while preserving
 * the full ordered sequence list for preview and cycling.
 *
 * <p>100% server-safe (no client or LWJGL dependencies).
 */
public final class WeaponAnimationMap {
    public static final WeaponAnimationMap EMPTY = new WeaponAnimationMap(Map.of(), List.of(), Map.of());

    private static final Pattern CROUCH_ATTACK_SUFFIX = Pattern.compile(".*attackc\\d*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK_VARIANT_NAME = Pattern.compile(".*(?:block|parry|deflect)(?:_?hit|_?impact|_?react|\\d+).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RUN_WORD = Pattern.compile("(^|[_\\-])(run|sprint)($|[_\\-\\d])", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRE_WORD = Pattern.compile("(^|[_\\-])(fire|shoot|shot|dryfire|primary)($|[_\\-\\d])", Pattern.CASE_INSENSITIVE);
    private static final Pattern HIT_WORD = Pattern.compile("(^|[_\\-])(hit|hitcenter|hitkill|hit1|hit2|hit3)($|[_\\-\\d])", Pattern.CASE_INSENSITIVE);

    private final Map<WeaponAnimSlot, List<String>> slots;
    private final List<String> allSequences;
    private final Map<String, WeaponAnimSlot> slotsByLowerName;

    private WeaponAnimationMap(
            Map<WeaponAnimSlot, List<String>> slots,
            List<String> allSequences,
            Map<String, WeaponAnimSlot> slotsByLowerName
    ) {
        this.slots = slots;
        this.allSequences = allSequences;
        this.slotsByLowerName = slotsByLowerName;
    }

    public static WeaponAnimationMap analyze(
            @Nullable LoadedSourceModel model,
            @Nullable SourceModelMetadata metadata
    ) {
        if (model == null || model.sequences().isEmpty()) {
            return EMPTY;
        }
        EnumMap<WeaponAnimSlot, List<String>> mutableSlots = new EnumMap<>(WeaponAnimSlot.class);
        List<String> orderedAll = new ArrayList<>(model.sequences().size());
        Map<String, WeaponAnimSlot> byLower = new LinkedHashMap<>(model.sequences().size());

        for (SourceSequence seq : model.sequences()) {
            String seqName = seq.name();
            if (seqName == null || seqName.isBlank()) {
                continue;
            }
            orderedAll.add(seqName);
            SourceSequenceMeta meta = metadata != null ? metadata.findSequenceMeta(seqName) : null;
            WeaponAnimSlot slot = classifySequence(seqName, meta);
            mutableSlots.computeIfAbsent(slot, k -> new ArrayList<>()).add(seqName);
            byLower.putIfAbsent(seqName.toLowerCase(Locale.ROOT), slot);
        }

        EnumMap<WeaponAnimSlot, List<String>> frozenSlots = new EnumMap<>(WeaponAnimSlot.class);
        for (Map.Entry<WeaponAnimSlot, List<String>> entry : mutableSlots.entrySet()) {
            frozenSlots.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new WeaponAnimationMap(
                Collections.unmodifiableMap(frozenSlots),
                List.copyOf(orderedAll),
                Collections.unmodifiableMap(byLower)
        );
    }

    public Map<WeaponAnimSlot, List<String>> slots() {
        return slots;
    }

    public List<String> allSequences() {
        return allSequences;
    }

    public int sequenceCount() {
        return allSequences.size();
    }

    public WeaponAnimSlot slotOf(@Nullable String sequenceName) {
        if (sequenceName == null || sequenceName.isBlank()) {
            return WeaponAnimSlot.CUSTOM;
        }
        return slotsByLowerName.getOrDefault(sequenceName.toLowerCase(Locale.ROOT), WeaponAnimSlot.CUSTOM);
    }

    public List<String> getVariants(WeaponAnimSlot slot) {
        if (slot == null) {
            return List.of();
        }
        List<String> list = slots.get(slot);
        return list != null ? list : List.of();
    }

    public @Nullable String firstOf(WeaponAnimSlot slot) {
        List<String> list = getVariants(slot);
        return list.isEmpty() ? null : list.get(0);
    }

    public boolean hasSlot(WeaponAnimSlot slot) {
        return !getVariants(slot).isEmpty();
    }

    public boolean hasBlocking() {
        return hasSlot(WeaponAnimSlot.BLOCK_LOOP)
                || hasSlot(WeaponAnimSlot.BLOCK_START)
                || hasSlot(WeaponAnimSlot.BLOCK_HIT)
                || hasSlot(WeaponAnimSlot.BLOCK_CROUCH_START);
    }

    public boolean hasLunge() {
        return hasSlot(WeaponAnimSlot.LUNGE) || hasSlot(WeaponAnimSlot.LUNGE_START);
    }

    public boolean hasCrouchVariants() {
        return hasSlot(WeaponAnimSlot.CROUCH_IDLE)
                || hasSlot(WeaponAnimSlot.CROUCH_WALK)
                || hasSlot(WeaponAnimSlot.CROUCH_ATTACK)
                || hasSlot(WeaponAnimSlot.CROUCH_DRAW);
    }

    /**
     * Classifies a single sequence by name and optional MDL activity name.
     */
    public static WeaponAnimSlot classifySequence(String seqName, @Nullable SourceSequenceMeta meta) {
        String name = seqName != null ? seqName.trim().toLowerCase(Locale.ROOT) : "";
        String act = (meta != null && meta.activityName() != null)
                ? meta.activityName().trim().toLowerCase(Locale.ROOT)
                : "";

        // 1. Draw / Holster (check crouch-draw before draw)
        if (name.contains("crouch_draw") || name.contains("draw_crouch") || name.endsWith("cdraw")) {
            return WeaponAnimSlot.CROUCH_DRAW;
        }
        if (name.contains("holster") || name.contains("unequip") || name.contains("putaway")
                || act.startsWith("act_vm_holster")) {
            return WeaponAnimSlot.HOLSTER;
        }
        if (name.contains("draw") || name.contains("deploy") || name.contains("equip")
                || name.contains("pullout") || act.startsWith("act_vm_draw") || act.startsWith("act_vm_deploy")) {
            return WeaponAnimSlot.DRAW;
        }

        // 2. Blocking / Parrying (order: crouch start/end -> start/loop/end -> hit reaction)
        if (name.contains("block_cstart") || name.contains("cblock_start") || name.contains("crouch_block_start")) {
            return WeaponAnimSlot.BLOCK_CROUCH_START;
        }
        if (name.contains("block_cend") || name.contains("cblock_end") || name.contains("crouch_block_end")) {
            return WeaponAnimSlot.BLOCK_CROUCH_END;
        }
        if (name.contains("block_start") || name.contains("parry_start") || name.contains("guard_start")) {
            return WeaponAnimSlot.BLOCK_START;
        }
        if (name.contains("block_loop") || name.contains("block_idle")
                || name.contains("guard_loop") || name.contains("guard_idle")) {
            return WeaponAnimSlot.BLOCK_LOOP;
        }
        if (name.contains("block_end") || name.contains("parry_end") || name.contains("guard_end")) {
            return WeaponAnimSlot.BLOCK_END;
        }
        if (BLOCK_VARIANT_NAME.matcher(name).matches() || name.contains("block_hit") || name.contains("parry")) {
            return WeaponAnimSlot.BLOCK_HIT;
        }

        // 3. Lunge / Charged Heavy (must precede swing/attack so swing_left_charge* maps cleanly)
        if (name.contains("charge_release") || name.contains("charge_attack") || name.contains("heavy_attack")
                || (name.contains("lunge") && !name.contains("start"))) {
            return WeaponAnimSlot.LUNGE;
        }
        if (name.contains("lungestart") || name.contains("lunge_start")
                || name.contains("charge_start") || name.contains("heavy_start")
                || name.contains("windup") || name.contains("charge")) {
            return WeaponAnimSlot.LUNGE_START;
        }

        // 4. Crouch Attack (must precede generic attack / ACT_VM_MISSCENTER!)
        if (name.contains("crouch_attack") || name.contains("attack_crouch")
                || name.contains("cattack") || CROUCH_ATTACK_SUFFIX.matcher(name).matches()) {
            return WeaponAnimSlot.CROUCH_ATTACK;
        }

        // 5. Crouch Jump / Jump
        if (name.contains("crouch_jump") || name.contains("cjump") || name.contains("jump_crouch")) {
            return WeaponAnimSlot.CROUCH_JUMP;
        }
        if (name.contains("jump")) {
            return WeaponAnimSlot.JUMP;
        }

        // 6. Crouch Locomotion & Transitions
        if (name.contains("crouch_start") || name.contains("crouch_in")) {
            return WeaponAnimSlot.CROUCH_START;
        }
        if (name.contains("crouch_end") || name.contains("crouch_out")) {
            return WeaponAnimSlot.CROUCH_END;
        }
        if (name.contains("crouch_walk") || name.contains("cwalk")) {
            return WeaponAnimSlot.CROUCH_WALK;
        }
        if (name.contains("crouch_idle") || name.contains("cidle")) {
            return WeaponAnimSlot.CROUCH_IDLE;
        }

        // 7. Sprint / Run Transitions & Loop (must precede IDLE so sprintidle / ACT_VM_SPRINT_IDLE maps cleanly)
        if (name.contains("run_start") || name.contains("sprint_start") || name.contains("sprint_in")
                || act.equals("act_vm_sprint_enter")) {
            return WeaponAnimSlot.RUN_START;
        }
        if (name.contains("run_end") || name.contains("sprint_end") || name.contains("sprint_out")
                || act.equals("act_vm_sprint_leave")) {
            return WeaponAnimSlot.RUN_END;
        }
        if (name.contains("run_loop") || name.contains("sprint")
                || act.contains("sprint") || RUN_WORD.matcher(name).find()) {
            return WeaponAnimSlot.RUN_LOOP;
        }

        // 8. Walk
        if (name.contains("walk")) {
            return WeaponAnimSlot.WALK;
        }

        // 9. Reload & Inspect
        if (name.contains("reload") || act.startsWith("act_vm_reload")) {
            return WeaponAnimSlot.RELOAD;
        }
        if (name.contains("inspect") || name.contains("fidget") || name.contains("lookat")
                || act.startsWith("act_vm_fidget")) {
            return WeaponAnimSlot.INSPECT;
        }

        // 10. Secondary / Alt Attack
        if (name.contains("secondary") || name.contains("altfire") || name.contains("alt_attack")
                || name.contains("bash") || name.contains("shove") || name.contains("backstab")
                || act.startsWith("act_vm_secondaryattack")) {
            return WeaponAnimSlot.SECONDARY_ATTACK;
        }

        // 11. Melee Hit Confirmation
        if (name.contains("hitcenter") || name.contains("hitkill")
                || act.startsWith("act_vm_hitcenter") || act.startsWith("act_vm_hitkill")
                || HIT_WORD.matcher(name).find()) {
            return WeaponAnimSlot.PRIMARY_HIT;
        }

        // 12. Primary Attack / Fire / Swing / Slash
        if (name.contains("attack") || name.contains("swing") || name.contains("slash")
                || name.contains("stab") || name.contains("misscenter") || name.contains("miss")
                || FIRE_WORD.matcher(name).find()
                || act.startsWith("act_vm_primaryattack")
                || act.startsWith("act_vm_misscenter")
                || act.startsWith("act_vm_missleft")
                || act.startsWith("act_vm_missright")
                || act.startsWith("act_vm_hitleft")
                || act.startsWith("act_vm_hitright")
                || act.startsWith("act_vm_swing")
                || act.startsWith("act_vm_recoil")) {
            return WeaponAnimSlot.PRIMARY_ATTACK;
        }

        // 13. Idle
        if (name.contains("idle") || act.startsWith("act_vm_idle")) {
            return WeaponAnimSlot.IDLE;
        }

        return WeaponAnimSlot.CUSTOM;
    }
}
