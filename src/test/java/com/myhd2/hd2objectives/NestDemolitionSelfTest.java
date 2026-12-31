package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.CompletionRule;
import com.myhd2.hd2objectives.core.FailureRule;
import com.myhd2.hd2objectives.core.GuardTrigger;
import com.myhd2.hd2objectives.core.NestBore;
import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveDefinition;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.PlacementSource;
import com.myhd2.hd2objectives.server.MissionObjectiveDirector;
import com.myhd2.hd2objectives.server.NestComponent;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NestDemolitionSelfTest {
    private static final int[][] FACINGS = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    @Test
    void noExteriorFaceOrFrontLipIsInside() {
        for (int[] facing : FACINGS) {
            for (int i = 0; i <= 20; i++) {
                for (int j = 0; j <= 20; j++) {
                    for (int end = 0; end <= 1; end++) {
                        double a = i / 20.0, b = j / 20.0;
                        assertFalse(NestBore.contains(facing[0], facing[1], end, a, b));
                        assertFalse(NestBore.contains(facing[0], facing[1], a, end, b));
                        assertFalse(NestBore.contains(facing[0], facing[1], a, b, end));
                    }
                }
            }
        }
        assertFalse(NestBore.contains(0, -1, .5, .5, -.01));
        assertFalse(NestBore.contains(0, -1, .5, .9, .02));
        assertFalse(NestBore.contains(0, -1, .5, .24, .02));
        assertFalse(NestBore.contains(0, -1, .1, .5, .02));
        assertFalse(NestBore.contains(0, -1, .9, .5, .02));
        assertFalse(NestBore.contains(0, -1, .5, .5, .9));
    }

    @Test
    void projectilesStopExactlyOnTheInnerCollisionSurfaces() {
        double[][] backs = {{.5, .82}, {.18, .5}, {.5, .18}, {.82, .5}};
        for (int i = 0; i < FACINGS.length; i++) {
            Fixture f = new Fixture(100);
            int[] facing = FACINGS[i];
            assertEquals(1, f.blast(facing, backs[i][0], .5, backs[i][1], 30, 12, false));
            assertEquals(1, f.nest.nodes().node("n0").hits());
            assertEquals(0, f.nest.nodes().node("n1").hits(), "shell in the same radius");
            assertEquals(0, f.blast(facing, backs[i][0], .5, backs[i][1], 30, 12, false));
            assertEquals(1, f.nest.nodes().destroyedCount());
            assertTrue(NestBore.contains(facing[0], facing[1], .5, .25, .5));
            assertTrue(NestBore.contains(facing[0], facing[1], .5, .85, .5));
        }
        assertTrue(NestBore.contains(0, -1, .12, .5, .25));
        assertTrue(NestBore.contains(0, -1, .88, .5, .25));
    }

    @Test
    void repeatedShellHitsAndLegacyRadiusCannotDamageEvenOneHp() {
        Fixture f = new Fixture(100);
        double[][] shell = {{.5, 1, .5}, {0, .5, .5}, {.5, .5, 1}, {.5, .9, 0}, {-1, 0, 0}};
        for (double[] hit : shell) {
            assertEquals(0, f.blast(FACINGS[0], hit[0], hit[1], hit[2], 30, 3, false));
            assertEquals(0, f.blast(FACINGS[0], hit[0], hit[1], hit[2], 30, 3, true));
            assertEquals(0, f.nest.damageNodes(f.instance, f.director,
                    -89 + hit[0], 61 + hit[1], 76 + hit[2], 3, 1));
        }
        assertEquals(0, f.nest.nodes().node("n0").hits());
        assertEquals(100.0, f.nest.nodes().node("n0").health());
        assertEquals(1, f.blast(FACINGS[0], .5, 1, .5, 40, 3, false));
    }

    @Test
    void unavailableGeometryAndLowForceCannotAuthorizeDamage() {
        Fixture f = new Fixture(100);
        assertEquals(0, f.nest.damageNodesWithBore(f.instance, f.director,
                -88.5, 61.5, 76.5, 6, 1, 50, node -> null));
        assertEquals(0, f.blast(FACINGS[0], .5, .5, .82, 29, 3, false));
        assertFalse(f.nest.damageNodeDirect(f.instance, f.director, "n0", 30, 2));
        assertTrue(f.nest.damageNodeDirect(f.instance, f.director, "n0", 40, 3));
    }

    @Test
    void damagedNodeStillRequiresAValidSecondHit() {
        Fixture f = new Fixture(115);
        assertEquals(0, f.blast(FACINGS[0], .5, .5, .82, 30, 3, false));
        assertEquals(15.0, f.nest.nodes().node("n0").health());
        assertEquals(0, f.blast(FACINGS[0], .5, .5, 1, 30, 3, false));
        assertEquals(1, f.nest.nodes().node("n0").hits());
        assertEquals(1, f.blast(FACINGS[0], .5, .5, .82, 30, 3, false));
        assertEquals(2, f.nest.nodes().node("n0").hits());
    }

    private static final class Fixture {
        private final MissionObjectiveDirector director = new MissionObjectiveDirector(
                UUID.randomUUID(), 5, "test:mission", null, null);
        private final ObjectiveInstance instance;
        private final NestComponent nest;

        Fixture(double hp) {
            var defaults = ObjectiveTypeConfig.NestConfig.DEFAULT;
            var config = new ObjectiveTypeConfig.NestConfig(5, defaults.nodes(), hp, 0, 10,
                    true, 100, 0, 0, 6, defaults.boreDemolitionThreshold(),
                    defaults.shellDemolitionThreshold(), defaults.boreRadius());
            var def = new ObjectiveDefinition("hd2objectives:terminid_nest", ObjectiveType.TERMINID_NEST,
                    ObjectiveCategory.PRIMARY, 24, 24, null, 0, GuardTrigger.NONE, 0,
                    CompletionRule.NODE_COUNT, FailureRule.NONE, 0, "k", "Nest", Set.of(),
                    "21x21", 4, PlacementSource.MISSION_LAYOUT, config);
            instance = director.create(def, -89, 61, 76, PlacementSource.MISSION_LAYOUT, false);
            instance.markStructurePlaced(true);
            nest = (NestComponent) director.componentFor(instance);
        }

        int blast(int[] facing, double dx, double dy, double dz, int force, float radius, boolean full) {
            double x = -89 + dx, y = 61 + dy, z = 76 + dz;
            return nest.damageNodesWithBore(instance, director, x, y, z, radius, 1, force, full, node -> {
                double bx = node.worldX(-89), by = node.worldY(61), bz = node.worldZ(76);
                return new NestComponent.BoreSample(bx + .5, by + .5, bz + .5,
                        NestBore.contains(facing[0], facing[1], x - bx, y - by, z - bz));
            });
        }
    }
}
