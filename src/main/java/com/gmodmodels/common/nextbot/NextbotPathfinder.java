package com.gmodmodels.common.nextbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Pure-Java 3D voxel A* pathfinder for {@code GModNextbotEntity}.
 *
 * <p>Navigates around solid walls, through doorways and corridors, up stairs/hills, over jumpable
 * ledges/fences, across water when needed (preferring dry bridges), and around lava/fire/cactus
 * hazards. Computes smooth partial paths when targets are far away (up to 50 chunks) or unreachable,
 * and uses string-pulling / line-of-sight simplification so ice-momentum locomotion stays fluid.</p>
 *
 * <p>100% dedicated-server safe and headless unit-testable via {@link WorldView}.</p>
 */
public final class NextbotPathfinder {
    public static final int DEFAULT_MAX_NODES = 650;
    public static final int MAX_SEARCH_RADIUS = 56;
    public static final int MAX_VERTICAL_SEARCH = 16;
    public static final double MAX_UP_STEP = 1.05;
    public static final int MAX_DROP_HEIGHT = 6;
    public static final double DIRECT_LOS_MAX_DIST = 18.0;

    private static final float HEURISTIC_WEIGHT = 1.08f;
    private static final float DIAGONAL_COST = 1.4142135f;
    private static final float STEP_UP_EXTRA_COST = 0.35f;
    private static final float JUMP_EXTRA_COST = 1.65f;
    private static final float DROP_EXTRA_COST_PER_BLOCK = 0.25f;
    private static final float WATER_STEP_MULTIPLIER = 2.3f;

    private static final int[][] DIRS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    public enum CellKind {
        OPEN,
        WATER,
        SOLID,
        TALL_WALL,
        HAZARD
    }

    /**
     * Minimal world collision and hazard abstraction so pathfinding runs both against a live
     * Minecraft {@link Level} and against synthetic in-memory grids in headless JUnit tests.
     */
    public interface WorldView {
        boolean isLoaded(int x, int z);

        int minY();

        int maxY();

        CellKind classifyBlock(int x, int y, int z);

        /**
         * Top collision surface offset inside block {@code (x, y, z)} (typically {@code 0.0} for open,
         * {@code 0.5} for bottom slab, {@code 1.0} for full cube, {@code 1.5} for fence/wall).
         */
        double collisionTopY(int x, int y, int z);
    }

    public record Waypoint(double x, double y, double z, boolean requiresJump, boolean inWater) {
    }

    public record PathResult(List<Waypoint> waypoints, boolean reachesTarget, boolean partial, int nodesExpanded) {
        public static final PathResult EMPTY = new PathResult(List.of(), false, true, 0);

        public boolean isEmpty() {
            return waypoints.isEmpty();
        }
    }

    private static final class Node implements Comparable<Node> {
        final int x;
        final int y; // integer floor block coordinate of surface (floor(surfaceY))
        final int z;
        final double surfaceY;
        final boolean inWater;
        float g;
        float f;
        float h;
        boolean requiresJump;
        boolean closed;
        @Nullable Node parent;

        Node(int x, int y, int z, double surfaceY, boolean inWater, float g, float h, boolean requiresJump, @Nullable Node parent) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.surfaceY = surfaceY;
            this.inWater = inWater;
            this.g = g;
            this.h = h;
            this.f = g + h * HEURISTIC_WEIGHT;
            this.requiresJump = requiresJump;
            this.parent = parent;
        }

        @Override
        public int compareTo(Node other) {
            int cmp = Float.compare(this.f, other.f);
            return cmp != 0 ? cmp : Float.compare(this.h, other.h);
        }
    }

    private NextbotPathfinder() {
    }

    /**
     * Wraps a Minecraft {@link Level} in a reusable zero-allocation-per-query {@link WorldView}.
     */
    public static WorldView fromLevel(Level level) {
        return new LevelWorldView(level);
    }

    /**
     * Computes exact peak jump height in blocks for Minecraft gravity ({@code 0.08}) and drag ({@code 0.98}).
     */
    public static double computePeakJumpHeight(float jumpPower) {
        if (!Float.isFinite(jumpPower) || jumpPower <= 0.0f) {
            return 0.0;
        }
        double y = 0.0;
        double vy = jumpPower;
        for (int i = 0; i < 64 && vy > 0.0; i++) {
            y += vy;
            vy = (vy - 0.08) * 0.98;
        }
        return y;
    }

    /**
     * Finds a coherent walkable path from {@code start} toward {@code target}, returning either:
     * <ul>
     *   <li>A fast direct waypoint when there is an unobstructed walkable straight line nearby;</li>
     *   <li>A smoothed complete A* path around walls, through doorways, up stairs, or over jumpable ledges; or</li>
     *   <li>A smoothed partial path toward the best reachable frontier node when the target is far away or unreachable.</li>
     * </ul>
     */
    public static PathResult findPath(
            WorldView world,
            double startX,
            double startY,
            double startZ,
            double targetX,
            double targetY,
            double targetZ,
            float entityWidth,
            float entityHeight,
            boolean canJump,
            float jumpPower,
            int maxNodesExpanded
    ) {
        if (world == null
                || !Double.isFinite(startX) || !Double.isFinite(startY) || !Double.isFinite(startZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetY) || !Double.isFinite(targetZ)) {
            return PathResult.EMPTY;
        }

        float safeWidth = Float.isFinite(entityWidth) ? Math.max(0.4f, entityWidth) : 0.75f;
        float safeHeight = Float.isFinite(entityHeight) ? Math.max(0.8f, entityHeight) : 1.89f;
        int extraRadius = safeWidth > 0.96f ? (int) Math.ceil((safeWidth - 0.92f) * 0.5f) : 0;
        double maxJumpStep = canJump
                ? Math.max(MAX_UP_STEP, computePeakJumpHeight(jumpPower) - 0.12)
                : MAX_UP_STEP;
        int budget = Math.max(32, maxNodesExpanded);

        // 1. Fast straight-line walkable shortcut when close, unobstructed, and safe
        double totalHorizDist = Math.hypot(targetX - startX, targetZ - startZ);
        if (totalHorizDist <= DIRECT_LOS_MAX_DIST
                && Math.abs(targetY - startY) <= MAX_UP_STEP
                && hasDirectWalkableLine(world, startX, startY, startZ, targetX, targetY, targetZ, safeHeight, extraRadius)) {
            boolean goalInWater = world.classifyBlock(floor(targetX), floor(targetY), floor(targetZ)) == CellKind.WATER;
            return new PathResult(
                    List.of(new Waypoint(targetX, targetY, targetZ, false, goalInWater)),
                    true,
                    false,
                    0
            );
        }

        int sx = floor(startX);
        int sz = floor(startZ);
        double snappedStartY = snapToWalkableSurface(world, sx, startY, sz, safeHeight, extraRadius);
        if (Double.isNaN(snappedStartY)) {
            snappedStartY = startY;
        }
        int sy = floor(snappedStartY);

        int gx = floor(targetX);
        int gz = floor(targetZ);
        double snappedGoalY = snapToWalkableSurface(world, gx, targetY, gz, safeHeight, extraRadius);
        if (Double.isNaN(snappedGoalY)) {
            snappedGoalY = targetY;
        }
        int gy = floor(snappedGoalY);

        if (sx == gx && sz == gz && Math.abs(snappedStartY - snappedGoalY) <= 1.25) {
            boolean goalInWater = world.classifyBlock(gx, gy, gz) == CellKind.WATER;
            return new PathResult(
                    List.of(new Waypoint(targetX, snappedGoalY, targetZ, false, goalInWater)),
                    true,
                    false,
                    0
            );
        }

        boolean startWater = world.classifyBlock(sx, sy, sz) == CellKind.WATER;
        float startH = heuristic(sx, snappedStartY, sz, gx, snappedGoalY, gz);
        Node startNode = new Node(sx, sy, sz, snappedStartY, startWater, 0.0f, startH, false, null);

        PriorityQueue<Node> open = new PriorityQueue<>();
        Map<Long, Node> nodes = new HashMap<>(256);
        long startKey = packKey(sx, sy, sz);
        nodes.put(startKey, startNode);
        open.add(startNode);

        Node bestNode = startNode;
        Node reachedNode = null;
        int expanded = 0;

        while (!open.isEmpty() && expanded < budget) {
            Node current = open.poll();
            if (current.closed) {
                continue;
            }
            current.closed = true;
            expanded++;

            if (current != startNode && current.h < bestNode.h - 1.0e-3f) {
                bestNode = current;
            }

            if (current.x == gx && current.z == gz && Math.abs(current.surfaceY - snappedGoalY) <= 1.25) {
                reachedNode = current;
                break;
            }

            for (int[] dir : DIRS) {
                int dx = dir[0];
                int dz = dir[1];
                int nx = current.x + dx;
                int nz = current.z + dz;

                if (Math.abs(nx - sx) > MAX_SEARCH_RADIUS || Math.abs(nz - sz) > MAX_SEARCH_RADIUS) {
                    continue;
                }
                if (!world.isLoaded(nx, nz)) {
                    continue;
                }

                boolean diagonal = (dx != 0 && dz != 0);
                // Strictly prevent diagonal corner clipping between two solid/hazard side blocks
                if (diagonal) {
                    if (!hasFootprintClearance(world, current.x + dx, current.surfaceY, current.z, safeHeight, extraRadius)
                            || !hasFootprintClearance(world, current.x, current.surfaceY, current.z + dz, safeHeight, extraRadius)) {
                        continue;
                    }
                }

                double maxClimb = diagonal ? 0.55 : maxJumpStep;
                double maxDropHere = diagonal ? 1.5 : MAX_DROP_HEIGHT;
                double nextSurfaceY = findLandingSurfaceY(
                        world, nx, current.surfaceY, nz, safeHeight, extraRadius, maxClimb, maxDropHere
                );
                if (Double.isNaN(nextSurfaceY)) {
                    continue;
                }
                if (Math.abs(nextSurfaceY - snappedStartY) > MAX_VERTICAL_SEARCH) {
                    continue;
                }

                double dy = nextSurfaceY - current.surfaceY;
                // When climbing up, verify headroom above current column so Nextbot does not slam its head into a low ceiling
                if (dy > 0.15) {
                    if (!hasFootprintClearance(world, current.x, nextSurfaceY, current.z, safeHeight, extraRadius)) {
                        continue;
                    }
                }

                int ny = floor(nextSurfaceY);
                boolean nextWater = world.classifyBlock(nx, ny, nz) == CellKind.WATER;
                boolean reqJump = dy > MAX_UP_STEP;

                float stepCost = diagonal ? DIAGONAL_COST : 1.0f;
                if (nextWater) {
                    stepCost *= WATER_STEP_MULTIPLIER;
                }
                if (reqJump) {
                    stepCost += JUMP_EXTRA_COST + (float) (dy - MAX_UP_STEP) * 0.6f;
                } else if (dy > 0.15) {
                    stepCost += STEP_UP_EXTRA_COST;
                } else if (dy < -1.1) {
                    stepCost += (float) (-dy - 1.0) * DROP_EXTRA_COST_PER_BLOCK;
                }

                float tentativeG = current.g + stepCost;
                long nKey = packKey(nx, ny, nz);
                Node existing = nodes.get(nKey);
                if (existing != null) {
                    if (existing.closed || tentativeG >= existing.g - 1.0e-4f) {
                        continue;
                    }
                    existing.g = tentativeG;
                    existing.f = tentativeG + existing.h * HEURISTIC_WEIGHT;
                    existing.requiresJump = reqJump;
                    existing.parent = current;
                    // Re-insert into heap (stale entry is skipped via closed/g check)
                    open.add(existing);
                } else {
                    float h = heuristic(nx, nextSurfaceY, nz, gx, snappedGoalY, gz);
                    Node nextNode = new Node(nx, ny, nz, nextSurfaceY, nextWater, tentativeG, h, reqJump, current);
                    nodes.put(nKey, nextNode);
                    open.add(nextNode);
                }
            }
        }

        Node endNode = reachedNode != null ? reachedNode : bestNode;
        if (endNode == startNode) {
            return new PathResult(List.of(), false, true, expanded);
        }

        List<Waypoint> raw = reconstructPath(endNode, reachedNode != null, targetX, snappedGoalY, targetZ);
        List<Waypoint> smoothed = simplifyPath(world, raw, safeHeight, extraRadius);
        return new PathResult(smoothed, reachedNode != null, reachedNode == null, expanded);
    }

    /**
     * Advances the active waypoint index smoothly as the Nextbot reaches or drifts past a corner waypoint.
     */
    public static int advanceWaypointIndex(
            List<Waypoint> waypoints,
            int currentIndex,
            double entityX,
            double entityY,
            double entityZ,
            double arrivalRadius
    ) {
        if (waypoints == null || waypoints.isEmpty()) {
            return 0;
        }
        int idx = Math.max(0, Math.min(currentIndex, waypoints.size()));
        double radius = Math.max(0.5, arrivalRadius);
        double radiusSq = radius * radius;

        while (idx < waypoints.size() - 1) {
            Waypoint wp = waypoints.get(idx);
            double dx = wp.x() - entityX;
            double dy = Math.abs(wp.y() - entityY);
            double dz = wp.z() - entityZ;
            double horizDistSq = dx * dx + dz * dz;

            if (horizDistSq <= radiusSq && dy <= 1.35) {
                idx++;
                continue;
            }

            // Lookahead check for ice-momentum overshoot: if close to a non-jump corner waypoint
            // and already ahead of it along the segment toward the next waypoint, advance cleanly.
            if (!wp.requiresJump() && horizDistSq <= 2.4 && dy <= 1.25) {
                Waypoint next = waypoints.get(idx + 1);
                double segX = next.x() - wp.x();
                double segZ = next.z() - wp.z();
                double segLenSq = segX * segX + segZ * segZ;
                if (segLenSq > 0.25) {
                    double relX = entityX - wp.x();
                    double relZ = entityZ - wp.z();
                    double dot = relX * segX + relZ * segZ;
                    if (dot > 0.0) {
                        double nextDistSq = (next.x() - entityX) * (next.x() - entityX)
                                + (next.z() - entityZ) * (next.z() - entityZ);
                        if (nextDistSq < segLenSq) {
                            idx++;
                            continue;
                        }
                    }
                }
            }
            break;
        }
        return idx;
    }

    /**
     * Checks whether a straight horizontal walk from {@code (x0, y0, z0)} to {@code (x1, y1, z1)}
     * has continuous safe ground support, clear headroom, no hazards, and no steep cliffs or walls.
     */
    public static boolean hasDirectWalkableLine(
            WorldView world,
            double x0,
            double y0,
            double z0,
            double x1,
            double y1,
            double z1,
            float entityHeight,
            int extraRadius
    ) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double dist = Math.hypot(dx, dz);
        if (dist < 0.25) {
            return true;
        }
        int steps = Math.max(2, (int) Math.ceil(dist / 0.35));
        double prevY = y0;
        int prevBx = floor(x0);
        int prevBz = floor(z0);
        // Perpendicular unit vector scaled by minimal entity margin so diagonal pinches are never treated as clear
        double perpX = (-dz / dist) * 0.30;
        double perpZ = (dx / dist) * 0.30;

        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            double px = x0 + dx * t;
            double pz = z0 + dz * t;
            int bx = floor(px);
            int bz = floor(pz);
            if (!world.isLoaded(bx, bz)) {
                return false;
            }
            // Prevent cutting diagonally between two touching solid corner blocks
            if (bx != prevBx && bz != prevBz) {
                if (!hasFootprintClearance(world, bx, prevY, prevBz, entityHeight, extraRadius)
                        || !hasFootprintClearance(world, prevBx, prevY, bz, entityHeight, extraRadius)) {
                    return false;
                }
            }
            // Verify entity shoulder clearance on both sides of the ray
            int leftBx = floor(px + perpX);
            int leftBz = floor(pz + perpZ);
            if ((leftBx != bx || leftBz != bz)
                    && !hasFootprintClearance(world, leftBx, prevY, leftBz, entityHeight, extraRadius)) {
                return false;
            }
            int rightBx = floor(px - perpX);
            int rightBz = floor(pz - perpZ);
            if ((rightBx != bx || rightBz != bz)
                    && !hasFootprintClearance(world, rightBx, prevY, rightBz, entityHeight, extraRadius)) {
                return false;
            }

            double surfaceY = findLandingSurfaceY(world, bx, prevY, bz, entityHeight, extraRadius, MAX_UP_STEP, 2.0);
            if (Double.isNaN(surfaceY)) {
                return false;
            }
            // Avoid swimming straight into water if a dry bridge detour might be preferred,
            // and reject hazards/tall walls implicitly via findLandingSurfaceY.
            if (world.classifyBlock(bx, floor(surfaceY), bz) == CellKind.WATER) {
                return false;
            }
            if (surfaceY - prevY > MAX_UP_STEP || prevY - surfaceY > 2.0) {
                return false;
            }
            if (surfaceY > prevY + 0.15) {
                if (!hasFootprintClearance(world, prevBx, surfaceY, prevBz, entityHeight, extraRadius)) {
                    return false;
                }
            }
            prevY = surfaceY;
            prevBx = bx;
            prevBz = bz;
        }
        return Math.abs(prevY - y1) <= 1.25;
    }

    private static List<Waypoint> reconstructPath(
            Node endNode,
            boolean exactGoal,
            double exactTargetX,
            double exactTargetY,
            double exactTargetZ
    ) {
        List<Waypoint> out = new ArrayList<>();
        Node cursor = endNode;
        while (cursor != null && cursor.parent != null) {
            out.add(new Waypoint(cursor.x + 0.5, cursor.surfaceY, cursor.z + 0.5, cursor.requiresJump, cursor.inWater));
            cursor = cursor.parent;
        }
        Collections.reverse(out);
        if (exactGoal && !out.isEmpty()) {
            Waypoint last = out.get(out.size() - 1);
            out.set(out.size() - 1, new Waypoint(exactTargetX, exactTargetY, exactTargetZ, last.requiresJump(), last.inWater()));
        }
        return out;
    }

    /**
     * Collapses redundant intermediate grid waypoints whenever a safe unobstructed straight line exists,
     * preserving jump waypoints and water transitions so curves remain accurate.
     */
    private static List<Waypoint> simplifyPath(
            WorldView world,
            List<Waypoint> raw,
            float entityHeight,
            int extraRadius
    ) {
        if (raw.size() <= 2) {
            return raw;
        }
        List<Waypoint> smoothed = new ArrayList<>(raw.size());
        int anchorIdx = 0;
        smoothed.add(raw.get(0));

        while (anchorIdx < raw.size() - 1) {
            Waypoint anchor = raw.get(anchorIdx);
            int farthest = anchorIdx + 1;

            // Never string-pull across a jump waypoint or water transition
            if (!anchor.requiresJump() && !anchor.inWater()) {
                int maxLookahead = Math.min(raw.size() - 1, anchorIdx + 10);
                for (int probe = maxLookahead; probe > anchorIdx + 1; probe--) {
                    Waypoint candidate = raw.get(probe);
                    if (candidate.requiresJump() || candidate.inWater()) {
                        continue;
                    }
                    if (Math.abs(candidate.y() - anchor.y()) > 0.6) {
                        continue;
                    }
                    if (containsSpecialNode(raw, anchorIdx + 1, probe)) {
                        continue;
                    }
                    if (hasDirectWalkableLine(
                            world,
                            anchor.x(), anchor.y(), anchor.z(),
                            candidate.x(), candidate.y(), candidate.z(),
                            entityHeight, extraRadius)) {
                        farthest = probe;
                        break;
                    }
                }
            }

            smoothed.add(raw.get(farthest));
            anchorIdx = farthest;
        }
        return smoothed;
    }

    private static boolean containsSpecialNode(List<Waypoint> list, int fromInclusive, int toInclusive) {
        for (int i = fromInclusive; i <= toInclusive; i++) {
            Waypoint wp = list.get(i);
            if (wp.requiresJump() || wp.inWater()) {
                return true;
            }
        }
        return false;
    }

    private static double snapToWalkableSurface(
            WorldView world,
            int x,
            double refY,
            int z,
            float entityHeight,
            int extraRadius
    ) {
        if (!world.isLoaded(x, z)) {
            return Double.NaN;
        }
        return findLandingSurfaceY(world, x, refY, z, entityHeight, extraRadius, 1.5, MAX_DROP_HEIGHT);
    }

    /**
     * Finds the highest valid walkable surface Y at column {@code (x, z)} reachable from {@code currentSurfaceY}
     * within {@code [-maxDrop, +maxClimb]}, returning {@link Double#NaN} if no safe walkable surface exists.
     */
    private static double findLandingSurfaceY(
            WorldView world,
            int x,
            double currentSurfaceY,
            int z,
            float entityHeight,
            int extraRadius,
            double maxClimb,
            double maxDrop
    ) {
        int minY = world.minY();
        int maxY = world.maxY() - 1;
        int topSupport = Math.min(maxY, floor(currentSurfaceY + maxClimb));
        int botSupport = Math.max(minY, floor(currentSurfaceY - maxDrop) - 1);

        double bestSurfaceY = Double.NaN;
        double bestDelta = Double.POSITIVE_INFINITY;

        for (int supportY = topSupport; supportY >= botSupport; supportY--) {
            CellKind kind = world.classifyBlock(x, supportY, z);
            if (kind == CellKind.HAZARD) {
                continue;
            }
            if (kind == CellKind.SOLID || kind == CellKind.TALL_WALL) {
                double topOffset = world.collisionTopY(x, supportY, z);
                if (topOffset <= 0.125) {
                    continue;
                }
                double surfaceY = supportY + topOffset;
                double dy = surfaceY - currentSurfaceY;
                if (dy > maxClimb + 1.0e-4 || dy < -maxDrop - 1.0e-4) {
                    continue;
                }
                if (hasColumnHeadroom(world, x, supportY + 1, surfaceY, z, entityHeight, extraRadius)) {
                    double absDelta = Math.abs(dy);
                    if (absDelta < bestDelta) {
                        bestDelta = absDelta;
                        bestSurfaceY = surfaceY;
                    }
                }
            } else if (kind == CellKind.WATER) {
                // Swimmable water column: treat water surface block as passable floor with headroom above
                CellKind above = world.classifyBlock(x, supportY + 1, z);
                if (above == CellKind.OPEN || above == CellKind.WATER) {
                    double surfaceY = supportY + 0.1;
                    double dy = surfaceY - currentSurfaceY;
                    if (dy <= maxClimb + 1.0e-4 && dy >= -maxDrop - 1.0e-4
                            && hasColumnHeadroom(world, x, supportY, surfaceY, z, entityHeight, extraRadius)) {
                        double absDelta = Math.abs(dy) + 0.25; // slight tie-break preference for solid land
                        if (absDelta < bestDelta) {
                            bestDelta = absDelta;
                            bestSurfaceY = surfaceY;
                        }
                    }
                }
            }
        }
        return bestSurfaceY;
    }

    /**
     * Checks that every block occupied by an entity standing on {@code surfaceY} (from {@code firstCheckY}
     * up to {@code ceil(surfaceY + entityHeight)}) is open or water across the entity's horizontal footprint.
     */
    private static boolean hasColumnHeadroom(
            WorldView world,
            int cx,
            int firstCheckY,
            double surfaceY,
            int cz,
            float entityHeight,
            int extraRadius
    ) {
        int topExclusive = (int) Math.ceil(surfaceY + entityHeight - 1.0e-3);
        int maxY = world.maxY();
        if (topExclusive > maxY) {
            return false;
        }
        for (int ox = -extraRadius; ox <= extraRadius; ox++) {
            for (int oz = -extraRadius; oz <= extraRadius; oz++) {
                int x = cx + ox;
                int z = cz + oz;
                if (!world.isLoaded(x, z)) {
                    return false;
                }
                int startY = (ox == 0 && oz == 0) ? firstCheckY : floor(surfaceY + 0.15);
                for (int y = startY; y < topExclusive; y++) {
                    CellKind k = world.classifyBlock(x, y, z);
                    if (k != CellKind.OPEN && k != CellKind.WATER) {
                        return false;
                    }
                }
                // Check block directly below startY for protruding tall walls (fences/walls extend 0.5 blocks into startY!)
                int belowY = startY - 1;
                if (belowY >= world.minY() && (ox != 0 || oz != 0)) {
                    if (world.classifyBlock(x, belowY, z) == CellKind.TALL_WALL) {
                        double top = belowY + world.collisionTopY(x, belowY, z);
                        if (top > surfaceY + 0.15) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean hasFootprintClearance(
            WorldView world,
            int cx,
            double surfaceY,
            int cz,
            float entityHeight,
            int extraRadius
    ) {
        int startY = floor(surfaceY + 0.15);
        int topExclusive = (int) Math.ceil(surfaceY + entityHeight - 1.0e-3);
        int maxY = world.maxY();
        if (topExclusive > maxY) {
            return false;
        }
        for (int ox = -extraRadius; ox <= extraRadius; ox++) {
            for (int oz = -extraRadius; oz <= extraRadius; oz++) {
                int x = cx + ox;
                int z = cz + oz;
                if (!world.isLoaded(x, z)) {
                    return false;
                }
                for (int y = startY; y < topExclusive; y++) {
                    CellKind k = world.classifyBlock(x, y, z);
                    if (k != CellKind.OPEN && k != CellKind.WATER) {
                        return false;
                    }
                }
                int belowY = startY - 1;
                if (belowY >= world.minY()) {
                    if (world.classifyBlock(x, belowY, z) == CellKind.TALL_WALL) {
                        double top = belowY + world.collisionTopY(x, belowY, z);
                        if (top > surfaceY + 0.15) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static float heuristic(int x, double y, int z, int gx, double gy, int gz) {
        int adx = Math.abs(gx - x);
        int adz = Math.abs(gz - z);
        int min = Math.min(adx, adz);
        int max = Math.max(adx, adz);
        double octile2d = max + 0.41421356 * min;
        return (float) (octile2d + Math.abs(gy - y) * 1.15);
    }

    private static long packKey(int x, int y, int z) {
        return (((long) (x & 0x3FFFFFF)) << 38)
                | (((long) (z & 0x3FFFFFF)) << 12)
                | ((long) (y & 0xFFF));
    }

    private static int floor(double value) {
        int i = (int) value;
        return value < (double) i ? i - 1 : i;
    }

    /**
     * Live Minecraft {@link Level} adapter reusing a single {@link BlockPos.MutableBlockPos}
     * to keep A* queries fast and allocation-free on the server tick thread.
     */
    private static final class LevelWorldView implements WorldView {
        private final Level level;
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        LevelWorldView(Level level) {
            this.level = level;
        }

        @Override
        public boolean isLoaded(int x, int z) {
            cursor.set(x, level.getMinBuildHeight(), z);
            return level.isLoaded(cursor);
        }

        @Override
        public int minY() {
            return level.getMinBuildHeight();
        }

        @Override
        public int maxY() {
            return level.getMaxBuildHeight();
        }

        @Override
        public CellKind classifyBlock(int x, int y, int z) {
            if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
                return CellKind.SOLID;
            }
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return CellKind.SOLID;
            }
            BlockState state = level.getBlockState(cursor);
            FluidState fluid = state.getFluidState();
            if (fluid.is(FluidTags.LAVA)) {
                return CellKind.HAZARD;
            }
            if (isHazardBlock(state)) {
                return CellKind.HAZARD;
            }
            VoxelShape shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) {
                return fluid.is(FluidTags.WATER) ? CellKind.WATER : CellKind.OPEN;
            }
            double maxY = shape.max(Direction.Axis.Y);
            if (maxY <= 0.125) {
                return fluid.is(FluidTags.WATER) ? CellKind.WATER : CellKind.OPEN;
            }
            if (maxY > MAX_UP_STEP) {
                return CellKind.TALL_WALL;
            }
            return CellKind.SOLID;
        }

        @Override
        public double collisionTopY(int x, int y, int z) {
            if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
                return 1.0;
            }
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return 1.0;
            }
            BlockState state = level.getBlockState(cursor);
            VoxelShape shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) {
                return 0.0;
            }
            return shape.max(Direction.Axis.Y);
        }

        private static boolean isHazardBlock(BlockState state) {
            return state.is(Blocks.FIRE)
                    || state.is(Blocks.SOUL_FIRE)
                    || state.is(Blocks.CAMPFIRE)
                    || state.is(Blocks.SOUL_CAMPFIRE)
                    || state.is(Blocks.MAGMA_BLOCK)
                    || state.is(Blocks.CACTUS)
                    || state.is(Blocks.WITHER_ROSE);
        }
    }
}
