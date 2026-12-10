package com.gmodmodels.common.weapon;

import com.gmodmodels.api.SourceModelMetadata;
import com.gmodmodels.api.SourceSequenceMeta;
import com.gmodmodels.api.WeaponAnimSlot;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.model.SourceBone;
import com.gmodmodels.source.model.SourceSequence;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WeaponAnimationMapTest {

    @Test
    void mapsAll29Dishonored2SequencesAccurately() {
        List<String> names = List.of(
                "dh2_draw", "dh2_idle", "dh2_walk", "dh2_holster",
                "dh2_crouch_draw", "dh2_crouch_start", "dh2_crouch_idle", "dh2_crouch_end", "dh2_crouch_walk",
                "dh2_run_start", "dh2_run_loop", "dh2_run_end",
                "dh2_jump", "dh2_cjump",
                "dh2_attack1", "dh2_attack2", "dh2_attack3", "dh2_attack4",
                "dh2_attackC1", "dh2_attackC2",
                "dh2_block_start", "dh2_block_loop", "dh2_block_end",
                "dh2_block_cstart", "dh2_block1", "dh2_block2", "dh2_block_cend",
                "dh2_lungestart", "dh2_lunge"
        );
        List<SourceSequence> seqs = new ArrayList<>();
        List<SourceSequenceMeta> metas = new ArrayList<>();
        for (String n : names) {
            String act = n.startsWith("dh2_attack") ? "ACT_VM_MISSCENTER"
                    : (n.equals("dh2_holster") ? "ACT_VM_HOLSTER" : "");
            boolean snap = n.startsWith("dh2_attack");
            seqs.add(new SourceSequence(n, 60.0f, 0, List.of()));
            metas.add(new SourceSequenceMeta(n, act, -1, 1, snap ? 0x02 : 0, snap ? 0.0f : 0.2f, 0.2f, snap, false, List.of()));
        }
        LoadedSourceModel model = dummyModel("test/dh2_sword", seqs);
        SourceModelMetadata metadata = SourceModelMetadata.create("default", "", "models/weapons/dh2_sword.mdl", new Vector3f(), new Vector3f(), metas);

        WeaponAnimationMap map = WeaponAnimationMap.analyze(model, metadata);
        assertEquals(29, map.sequenceCount());
        assertEquals(names, map.allSequences());
        assertTrue(map.hasBlocking());
        assertTrue(map.hasLunge());
        assertTrue(map.hasCrouchVariants());

        assertEquals(List.of("dh2_draw"), map.getVariants(WeaponAnimSlot.DRAW));
        assertEquals(List.of("dh2_crouch_draw"), map.getVariants(WeaponAnimSlot.CROUCH_DRAW));
        assertEquals(List.of("dh2_holster"), map.getVariants(WeaponAnimSlot.HOLSTER));
        assertEquals(List.of("dh2_idle"), map.getVariants(WeaponAnimSlot.IDLE));
        assertEquals(List.of("dh2_walk"), map.getVariants(WeaponAnimSlot.WALK));
        assertEquals(List.of("dh2_crouch_start"), map.getVariants(WeaponAnimSlot.CROUCH_START));
        assertEquals(List.of("dh2_crouch_idle"), map.getVariants(WeaponAnimSlot.CROUCH_IDLE));
        assertEquals(List.of("dh2_crouch_walk"), map.getVariants(WeaponAnimSlot.CROUCH_WALK));
        assertEquals(List.of("dh2_crouch_end"), map.getVariants(WeaponAnimSlot.CROUCH_END));
        assertEquals(List.of("dh2_run_start"), map.getVariants(WeaponAnimSlot.RUN_START));
        assertEquals(List.of("dh2_run_loop"), map.getVariants(WeaponAnimSlot.RUN_LOOP));
        assertEquals(List.of("dh2_run_end"), map.getVariants(WeaponAnimSlot.RUN_END));
        assertEquals(List.of("dh2_jump"), map.getVariants(WeaponAnimSlot.JUMP));
        assertEquals(List.of("dh2_cjump"), map.getVariants(WeaponAnimSlot.CROUCH_JUMP));
        assertEquals(List.of("dh2_attack1", "dh2_attack2", "dh2_attack3", "dh2_attack4"), map.getVariants(WeaponAnimSlot.PRIMARY_ATTACK));
        assertEquals(List.of("dh2_attackC1", "dh2_attackC2"), map.getVariants(WeaponAnimSlot.CROUCH_ATTACK));
        assertEquals(List.of("dh2_block_start"), map.getVariants(WeaponAnimSlot.BLOCK_START));
        assertEquals(List.of("dh2_block_loop"), map.getVariants(WeaponAnimSlot.BLOCK_LOOP));
        assertEquals(List.of("dh2_block_end"), map.getVariants(WeaponAnimSlot.BLOCK_END));
        assertEquals(List.of("dh2_block_cstart"), map.getVariants(WeaponAnimSlot.BLOCK_CROUCH_START));
        assertEquals(List.of("dh2_block1", "dh2_block2"), map.getVariants(WeaponAnimSlot.BLOCK_HIT));
        assertEquals(List.of("dh2_block_cend"), map.getVariants(WeaponAnimSlot.BLOCK_CROUCH_END));
        assertEquals(List.of("dh2_lungestart"), map.getVariants(WeaponAnimSlot.LUNGE_START));
        assertEquals(List.of("dh2_lunge"), map.getVariants(WeaponAnimSlot.LUNGE));
        assertTrue(map.getVariants(WeaponAnimSlot.CUSTOM).isEmpty());
    }

    @Test
    void mapsRangedAndActivityDrivenSequences() {
        List<SourceSequence> seqs = List.of(
                new SourceSequence("vm_pullout", 30.0f, 0, List.of()),
                new SourceSequence("idle01", 30.0f, SourceSequence.STUDIO_LOOPING, List.of()),
                new SourceSequence("fire1", 30.0f, 0, List.of()),
                new SourceSequence("fire2", 30.0f, 0, List.of()),
                new SourceSequence("reload_tac", 30.0f, 0, List.of()),
                new SourceSequence("fidget_check", 30.0f, 0, List.of()),
                new SourceSequence("seq_special_flip", 30.0f, 0, List.of()),
                new SourceSequence("mystery_action", 30.0f, 0, List.of())
        );
        List<SourceSequenceMeta> metas = List.of(
                new SourceSequenceMeta("vm_pullout", "ACT_VM_DRAW", -1, 1, 0, 0.2f, 0.2f, false, false, List.of()),
                new SourceSequenceMeta("mystery_action", "ACT_VM_HITCENTER", -1, 1, 0, 0.2f, 0.2f, false, false, List.of())
        );
        SourceModelMetadata meta = SourceModelMetadata.create("weapon", "", "models/weapons/c_rifle.mdl", new Vector3f(), new Vector3f(), metas);
        WeaponAnimationMap map = WeaponAnimationMap.analyze(dummyModel("test/rifle", seqs), meta);

        assertEquals(WeaponAnimSlot.DRAW, map.slotOf("vm_pullout"));
        assertEquals(WeaponAnimSlot.IDLE, map.slotOf("idle01"));
        assertEquals(List.of("fire1", "fire2"), map.getVariants(WeaponAnimSlot.PRIMARY_ATTACK));
        assertEquals(WeaponAnimSlot.RELOAD, map.slotOf("reload_tac"));
        assertEquals(WeaponAnimSlot.INSPECT, map.slotOf("fidget_check"));
        assertEquals(WeaponAnimSlot.PRIMARY_HIT, map.slotOf("mystery_action"));
        assertEquals(WeaponAnimSlot.CUSTOM, map.slotOf("seq_special_flip"));
    }

    private static LoadedSourceModel dummyModel(String id, List<SourceSequence> sequences) {
        SourceBone bone = new SourceBone(0, "root", -1, new Vector3f(), new Quaternionf(), new Matrix4f(), 0, null);
        return new LoadedSourceModel(
                id, id, List.of(bone), List.of(), List.of(), new int[0][],
                List.of(), sequences, List.of(), 0.025f, 0.0f,
                new Vector3f(), new Vector3f(), new Vector3f()
        );
    }
}
