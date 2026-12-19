package com.gmodmodels.common.nextbot;

import com.gmodmodels.common.nextbot.NextbotPathfinder.CellKind;
import com.gmodmodels.common.nextbot.NextbotPathfinder.PathResult;
import com.gmodmodels.common.nextbot.NextbotPathfinder.Waypoint;
import com.gmodmodels.common.nextbot.NextbotPathfinder.WorldView;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests for {@link NextbotPathfinder} covering walls, doorways, mazes,
 * stairs, fences/jumps, lava avoidance, bridges/water, diagonal corner clipping,
 * 50-chunk partial paths, oversized Nextbots, and waypoint advancement.
 */
class NextbotPathfinderTest {

    private static final class SyntheticWorld implements WorldView {
        private final int floorY;
        private final Map<Long, CellKind> overrides = new HashMap<>();
        private final Map<Long, Double> topOverrides = new HashMap<>();
        private int unloadedMinX = Integer.MAX_VALUE;

        SyntheticWorld(int floorY) {
            this.floorY = floorY;
        }

        void set(int x, int y, int z, CellKind kind, double topY) {
            long k = key(x, y, z);
            overrides.put(k, kind);
            topOverrides.put(k, topY);
        }

        void setSolid(int x, int y, int z) {
            set(x, y, z, CellKind.SOLID, 1.0);
        }

        void setOpen(int x, int y, int z) {
            set(x, y, z, CellKind.OPEN, 0.0);
        }

        void setFence(int x, int y, int z) {
            set(x, y, z, CellKind.TALL_WALL, 1.5);
        }

        void setLava(int x, int y, int z) {
            set(x, y, z, CellKind.HAZARD, 0.0);
        }

        void setWater(int x, int y, int z) {
            set(x, y, z, CellKind.WATER, 0.0);
        }

        void fillSolidBox(int x0, int y0, int z0, int x1, int y1, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        setSolid(x, y, z);
                    }
                }
            }
        }

        @Override
        public boolean isLoaded(int x, int z) {
            return x < unloadedMinX;
        }

        @Override
        public int minY() {
            return 0;
        }

        @Override
        public int maxY() {
            return 128;
        }

        @Override
        public CellKind classifyBlock(int x, int y, int z) {
            CellKind k = overrides.get(key(x, y, z));
            if (k != null) {
                return k;
            }
            return y <= floorY ? CellKind.SOLID : CellKind.OPEN;
        }

        @Override
        public double collisionTopY(int x, int y, int z) {
            Double top = topOverrides.get(key(x, y, z));
            if (top != null) {
                return top;
            }
            return y <= floorY ? 1.0 : 0.0;
        }

        private static long key(int x, int y, int z) {
            return (((long) (x & 0x3FFFFFF)) << 38)
                    | (((long) (z & 0x3FFFFFF)) << 12)
                    | ((long) (y & 0xFFF));
        }
    }

    @Test
    void directOpenGroundUsesZeroNodeLosShortcut() {
        SyntheticWorld world = new SyntheticWorld(63);
        PathResult res = NextbotPathfinder.findPath(
                world, 0.5, 64.0, 0.5, 10.5, 64.0, 4.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget());
        assertFalse(res.partial());
        assertEquals(0, res.nodesExpanded());
        assertEquals(1, res.waypoints().size());
        assertEquals(10.5, res.waypoints().get(0).x(), 1.0e-4);
        assertEquals(4.5, res.waypoints().get(0).z(), 1.0e-4);
    }

    @Test
    void routesAroundSolidWallInsteadOfWalkingStraightIntoIt() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Solid 3-tall wall at x = 5 from z = -3 to z = +4
        world.fillSolidBox(5, 64, -3, 5, 66, 4);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 9.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget(), "Should route around wall to target");
        assertFalse(res.partial());
        assertTrue(res.waypoints().size() >= 2, "Path around wall must include detour waypoints");
        // Verify no waypoint lands inside the wall
        for (Waypoint wp : res.waypoints()) {
            boolean insideWall = ((int) Math.floor(wp.x()) == 5)
                    && wp.z() >= -3.0 && wp.z() <= 5.0
                    && wp.y() < 66.5;
            assertFalse(insideWall, "Waypoint must not pass through solid wall: " + wp);
        }
        // Shortest detour goes around z = -4 (distance 4 from z=0) rather than z = +5 (distance 5)
        boolean wentAroundNorth = res.waypoints().stream().anyMatch(wp -> wp.z() < -3.0);
        assertTrue(wentAroundNorth, "Expected shorter detour around z = -4");
    }

    @Test
    void routesThroughStandard1x2MinecraftDoorwayIntoHouse() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Enclosed room x in [4..10], z in [-3..3], walls 3 blocks tall + roof
        world.fillSolidBox(4, 64, -3, 10, 66, -3);
        world.fillSolidBox(4, 64, 3, 10, 66, 3);
        world.fillSolidBox(4, 64, -3, 4, 66, 3);
        world.fillSolidBox(10, 64, -3, 10, 66, 3);
        // Carve a 1x2 doorway on the south wall at (7, 64..65, 3), leaving lintel at y=66
        world.setOpen(7, 64, 3);
        world.setOpen(7, 65, 3);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 7.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget(), "Default Nextbot (0.75x1.89) must enter 1x2 doorway");
        boolean passedDoor = res.waypoints().stream().anyMatch(wp -> wp.z() > 2.5);
        assertTrue(passedDoor, "Path should go around wall and through doorway at z=3");
    }

    @Test
    void giantNextbotRejectsNarrowDoorwayAndTakesWideOpening() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Wall at x = 5 from z = -5..5
        world.fillSolidBox(5, 64, -5, 5, 68, 5);
        // Narrow 1x2 doorway at z = 0 (too small for giant 1.6x3.5 Nextbot)
        world.setOpen(5, 64, 0);
        world.setOpen(5, 65, 0);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 9.5, 64.0, 0.5,
                1.6f, 3.5f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget());
        // Must go completely around the wall (|z| > 5), NOT through the narrow z=0 door
        boolean wentThroughNarrowDoor = res.waypoints().stream()
                .anyMatch(wp -> Math.abs(wp.x() - 5.5) < 0.7 && Math.abs(wp.z() - 0.5) < 0.7);
        assertFalse(wentThroughNarrowDoor, "Giant Nextbot must not route through a 1x2 doorway");
    }

    @Test
    void navigatesMultiTurnMazeCoherently() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Build an S-shaped corridor maze between x=0 and x=12
        world.fillSolidBox(-1, 64, -1, 13, 66, -1); // top outer wall
        world.fillSolidBox(-1, 64, 7, 13, 66, 7);   // bottom outer wall
        world.fillSolidBox(-1, 64, -1, -1, 66, 7);  // left outer wall
        world.fillSolidBox(13, 64, -1, 13, 66, 7);  // right outer wall
        // First baffle at x=4 blocking z=0..4 (gap at z=5..6)
        world.fillSolidBox(4, 64, 0, 4, 66, 4);
        // Second baffle at x=8 blocking z=2..6 (gap at z=0..1)
        world.fillSolidBox(8, 64, 2, 8, 66, 6);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 1.5, 11.5, 64.0, 5.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget(), "Should solve S-shaped maze");
        assertTrue(res.waypoints().stream().anyMatch(wp -> wp.z() >= 5.0 && wp.x() <= 6.0));
        assertTrue(res.waypoints().stream().anyMatch(wp -> wp.z() <= 2.0 && wp.x() >= 6.0));
    }

    @Test
    void climbsStaircaseWithoutUnnecessaryJumping() {
        SyntheticWorld world = new SyntheticWorld(63);
        // 4-step staircase going +X: x=3 (y=64), x=4 (y=65), x=5 (y=66), x=6..8 (y=67)
        world.setSolid(3, 64, 0);
        world.fillSolidBox(4, 64, 0, 4, 65, 0);
        world.fillSolidBox(5, 64, 0, 5, 66, 0);
        world.fillSolidBox(6, 64, 0, 8, 67, 0);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 7.5, 68.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(res.reachesTarget());
        assertFalse(res.waypoints().stream().anyMatch(Waypoint::requiresJump),
                "1-block stairs should use step-up without requiring jumps");
    }

    @Test
    void avoidsLavaTrenchAndPrefersDryBridgeOverWater() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Lava trench at x = 4, z = -2..2
        for (int z = -2; z <= 2; z++) {
            world.setLava(4, 63, z);
            world.setLava(4, 64, z);
        }

        PathResult lavaRes = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 7.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(lavaRes.reachesTarget());
        for (Waypoint wp : lavaRes.waypoints()) {
            assertFalse((int) Math.floor(wp.x()) == 4 && wp.z() >= -2.0 && wp.z() <= 3.0,
                    "Must route around lava trench, got: " + wp);
        }

        // River across x = 4..6 with a dry bridge at z = 2
        SyntheticWorld riverWorld = new SyntheticWorld(63);
        for (int x = 4; x <= 6; x++) {
            for (int z = -5; z <= 5; z++) {
                if (z != 2) {
                    riverWorld.setWater(x, 63, z);
                }
            }
        }
        PathResult bridgeRes = NextbotPathfinder.findPath(
                riverWorld, 1.5, 64.0, 0.5, 8.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(bridgeRes.reachesTarget());
        assertFalse(bridgeRes.waypoints().stream().anyMatch(Waypoint::inWater),
                "Should prefer nearby dry bridge over swimming through water");
    }

    @Test
    void doesNotCutDiagonallyThroughSolidWallCorners() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Two diagonal solid pillars touching at corner between (2,0) and (3,1)
        world.fillSolidBox(3, 64, 0, 3, 66, 0);
        world.fillSolidBox(2, 64, 1, 2, 66, 1);
        // Block everything else except the diagonal pinch
        world.fillSolidBox(0, 64, -1, 5, 66, -1);
        world.fillSolidBox(0, 64, 2, 5, 66, 2);
        world.fillSolidBox(0, 64, 0, 0, 66, 1);
        world.fillSolidBox(5, 64, 0, 5, 66, 1);
        world.fillSolidBox(3, 64, 0, 3, 66, 0);
        world.fillSolidBox(2, 64, 1, 2, 66, 1);
        world.fillSolidBox(1, 64, 1, 1, 66, 1);
        world.fillSolidBox(4, 64, 0, 4, 66, 0);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 4.5, 64.0, 1.5,
                0.75f, 1.89f, false, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertFalse(res.reachesTarget(), "Must never squeeze diagonally between touching corner pillars");
    }

    @Test
    void fenceRespectsJumpCapabilityAndMarksJumpWaypoint() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Continuous fence barrier across x = 4 (walled in north/south so jumping is the only path)
        world.fillSolidBox(0, 64, -2, 8, 66, -2);
        world.fillSolidBox(0, 64, 2, 8, 66, 2);
        world.fillSolidBox(0, 64, -2, 0, 66, 2);
        world.fillSolidBox(8, 64, -2, 8, 66, 2);
        for (int z = -1; z <= 1; z++) {
            world.setFence(4, 64, z);
        }

        PathResult noJump = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 6.5, 64.0, 0.5,
                0.75f, 1.89f, false, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertFalse(noJump.reachesTarget(), "Cannot cross fence when canJump=false");

        PathResult withJump = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 6.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertTrue(withJump.reachesTarget(), "Should jump over 1.5-block fence when canJump=true and jumpPower=0.55");
        assertTrue(withJump.waypoints().stream().anyMatch(Waypoint::requiresJump),
                "Fence climb waypoint must be flagged requiresJump=true");
    }

    @Test
    void returnsCoherentPartialPathAroundWallFor50ChunkDistantTarget() {
        SyntheticWorld world = new SyntheticWorld(63);
        // Wall blocking immediate front while target is 500 blocks (31+ chunks) away!
        world.fillSolidBox(4, 64, -3, 4, 66, 3);

        PathResult res = NextbotPathfinder.findPath(
                world, 1.5, 64.0, 0.5, 500.5, 64.0, 0.5,
                0.75f, 1.89f, true, 0.55f, NextbotPathfinder.DEFAULT_MAX_NODES
        );
        assertFalse(res.isEmpty());
        assertTrue(res.partial());
        assertFalse(res.reachesTarget());
        assertTrue(res.nodesExpanded() <= NextbotPathfinder.DEFAULT_MAX_NODES);
        // End of partial path must make substantial progress PAST the wall at x = 4
        Waypoint last = res.waypoints().get(res.waypoints().size() - 1);
        assertTrue(last.x() > 10.0, "Partial path should navigate around wall and advance well past x=4, got: " + last);
    }

    @Test
    void advanceWaypointIndexAdvancesOnArrivalAndIceDriftOvershoot() {
        List<Waypoint> path = List.of(
                new Waypoint(5.5, 64.0, 0.5, false, false),
                new Waypoint(5.5, 64.0, 6.5, false, false),
                new Waypoint(10.5, 64.0, 6.5, false, false)
        );
        // Still approaching first waypoint
        assertEquals(0, NextbotPathfinder.advanceWaypointIndex(path, 0, 2.0, 64.0, 0.5, 0.7));
        // Inside arrival radius of first waypoint -> advances to index 1
        assertEquals(1, NextbotPathfinder.advanceWaypointIndex(path, 0, 5.2, 64.0, 0.7, 0.7));
        // Overshot slightly wide past corner (x=6.4, z=1.3 -> dist 1.2 from wp0, already heading toward wp1 at z=6.5)
        assertEquals(1, NextbotPathfinder.advanceWaypointIndex(path, 0, 6.4, 64.0, 1.3, 0.7));
        // Final waypoint index never exceeds size - 1
        assertEquals(2, NextbotPathfinder.advanceWaypointIndex(path, 2, 10.5, 64.0, 6.5, 0.7));
    }
}
