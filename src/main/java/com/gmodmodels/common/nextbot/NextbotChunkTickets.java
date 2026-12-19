package com.gmodmodels.common.nextbot;

import com.gmodmodels.GModModelsMod;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Refcounted server-side chunk ticket manager keeping active Nextbots entity-ticking across unloaded terrain.
 *
 * <p>Uses {@link #TICKET_RADIUS} = 3 so the ticket level is {@code 33 - 3 = 30}, keeping a 3x3 ring of chunks at
 * {@code <= 31} ({@code ENTITY_TICKING}) so chunk border crossings never stall a chase.
 * 100% dedicated-server safe.
 */
@EventBusSubscriber(modid = GModModelsMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class NextbotChunkTickets {
    public static final int MAX_FORCED_CHUNKS = 64;
    /**
     * DistanceManager adds region tickets at {@code ChunkLevel.byStatus(FullChunkStatus.FULL) - distance} (33 - 3 = 30).
     * {@code ENTITY_TICKING} is level 31, so radius 3 keeps the center chunk and all 8 neighbors entity-ticking.
     */
    public static final int TICKET_RADIUS = 3;

    private static final TicketType<ChunkPos> NEXTBOT_TICKET =
            TicketType.create("gmodmodels:nextbot", Comparator.comparingLong(ChunkPos::toLong));

    private static final RefcountTracker<ResourceKey<Level>, ChunkPos> TRACKER =
            new RefcountTracker<>(MAX_FORCED_CHUNKS);

    private NextbotChunkTickets() {
    }

    /**
     * Pure-Java chunk key pairing a dimension identifier with a chunk coordinate.
     */
    public record ChunkKey<D, C>(D dimension, C chunk) {
    }

    /**
     * Ticket delta emitted by {@link RefcountTracker#update} when a chunk transitions between 0 and 1 holders.
     */
    public record TicketChange<D, C>(@Nullable ChunkKey<D, C> toAdd, @Nullable ChunkKey<D, C> toRemove) {
        public static <D, C> TicketChange<D, C> none() {
            return new TicketChange<>(null, null);
        }
    }

    /**
     * Headless refcounted ticket tracker extracted for unit testing without a {@link ServerLevel}.
     */
    public static final class RefcountTracker<D, C> {
        private final int maxForcedChunks;
        private final Map<UUID, ChunkKey<D, C>> entityChunks = new HashMap<>();
        private final Map<ChunkKey<D, C>, Integer> refCounts = new HashMap<>();

        public RefcountTracker(int maxForcedChunks) {
            this.maxForcedChunks = Math.max(0, maxForcedChunks);
        }

        public TicketChange<D, C> update(UUID entityId, D dimension, C chunk, boolean active) {
            if (!active) {
                ChunkKey<D, C> removed = release(entityId);
                return new TicketChange<>(null, removed);
            }
            ChunkKey<D, C> next = new ChunkKey<>(dimension, chunk);
            ChunkKey<D, C> prev = this.entityChunks.get(entityId);
            if (next.equals(prev)) {
                return TicketChange.none();
            }

            boolean nextAlreadyTracked = this.refCounts.containsKey(next);
            if (!nextAlreadyTracked && this.refCounts.size() >= this.maxForcedChunks) {
                if (prev != null && this.refCounts.getOrDefault(prev, 0) <= 1) {
                    // Swap out the entity's unshared previous chunk so moving never fails against the cap.
                    this.refCounts.remove(prev);
                    this.entityChunks.put(entityId, next);
                    this.refCounts.put(next, 1);
                    return new TicketChange<>(next, prev);
                }
                if (prev != null) {
                    // Shared previous chunk cannot free a slot; release this entity so it is not pinned behind.
                    ChunkKey<D, C> removed = release(entityId);
                    return new TicketChange<>(null, removed);
                }
                return TicketChange.none();
            }

            ChunkKey<D, C> toRemove = prev != null ? decrement(prev) : null;
            this.entityChunks.put(entityId, next);
            int newCount = this.refCounts.getOrDefault(next, 0) + 1;
            this.refCounts.put(next, newCount);
            ChunkKey<D, C> toAdd = newCount == 1 ? next : null;
            return new TicketChange<>(toAdd, toRemove);
        }

        public @Nullable ChunkKey<D, C> release(UUID entityId) {
            ChunkKey<D, C> prev = this.entityChunks.remove(entityId);
            if (prev == null) {
                return null;
            }
            return decrement(prev);
        }

        private @Nullable ChunkKey<D, C> decrement(ChunkKey<D, C> key) {
            Integer count = this.refCounts.get(key);
            if (count == null || count <= 1) {
                this.refCounts.remove(key);
                return key;
            }
            this.refCounts.put(key, count - 1);
            return null;
        }

        public int forcedChunkCount() {
            return this.refCounts.size();
        }

        public int trackedEntityCount() {
            return this.entityChunks.size();
        }

        public int refCount(D dimension, C chunk) {
            return this.refCounts.getOrDefault(new ChunkKey<>(dimension, chunk), 0);
        }

        public Set<ChunkKey<D, C>> snapshotForcedChunks() {
            return Set.copyOf(this.refCounts.keySet());
        }

        public void clear() {
            this.entityChunks.clear();
            this.refCounts.clear();
        }
    }

    public static void update(ServerLevel level, UUID entityId, ChunkPos chunkPos, boolean active) {
        TicketChange<ResourceKey<Level>, ChunkPos> change;
        synchronized (TRACKER) {
            change = TRACKER.update(entityId, level.dimension(), chunkPos, active);
        }
        if (change.toRemove() != null) {
            removeTicket(level.getServer(), change.toRemove());
        }
        if (change.toAdd() != null) {
            ChunkPos pos = change.toAdd().chunk();
            level.getChunkSource().addRegionTicket(NEXTBOT_TICKET, pos, TICKET_RADIUS, pos, false);
        }
    }

    public static void release(ServerLevel level, UUID entityId) {
        ChunkKey<ResourceKey<Level>, ChunkPos> removed;
        synchronized (TRACKER) {
            removed = TRACKER.release(entityId);
        }
        if (removed != null) {
            removeTicket(level.getServer(), removed);
        }
    }

    public static void clearAll() {
        synchronized (TRACKER) {
            TRACKER.clear();
        }
    }

    private static void removeTicket(MinecraftServer server, ChunkKey<ResourceKey<Level>, ChunkPos> key) {
        ServerLevel targetLevel = server.getLevel(key.dimension());
        if (targetLevel != null) {
            ChunkPos pos = key.chunk();
            targetLevel.getChunkSource().removeRegionTicket(NEXTBOT_TICKET, pos, TICKET_RADIUS, pos, false);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        Set<ChunkKey<ResourceKey<Level>, ChunkPos>> snapshot;
        synchronized (TRACKER) {
            snapshot = TRACKER.snapshotForcedChunks();
            TRACKER.clear();
        }
        for (ChunkKey<ResourceKey<Level>, ChunkPos> key : snapshot) {
            removeTicket(server, key);
        }
    }
}
