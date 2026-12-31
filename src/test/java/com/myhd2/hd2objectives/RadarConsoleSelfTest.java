package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.RadarConsole;
import com.myhd2.hd2objectives.core.RadarConsole.Stage;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.myhd2.hd2objectives.core.RadarConsole.*;
import static org.junit.jupiter.api.Assertions.*;

class RadarConsoleSelfTest {
    private final UUID a = new UUID(1, 1), b = new UUID(2, 2);

    private static RadarConsole fresh() {
        return new RadarConsole(ObjectiveTypeConfig.RadarConfig.DEFAULT, 800);
    }

    @Test
    void allCodesIncludingFiveIdenticalArrowsWrongKeyResetAndServerSessionOwnership() {
        for (int code = 0; code < CODE_COUNT; code++) {
            var c = fresh();
            assertFalse(c.startUpload());
            assertTrue(c.open(a, 1, code, 1, 80, 10));
            assertFalse(c.open(b, 10, 0, 1, 80, 30));
            assertFalse(c.input(b, c.session(), code & 3, 2));
            assertFalse(c.input(a, c.session() + 1, code & 3, 2));
            assertFalse(c.input(a, c.session(), 255, 2));
            assertTrue(c.input(a, c.session(), code & 3, 3));
            assertTrue(c.input(a, c.session(), ((code >> 2) + 1) & 3, 4));
            assertEquals(0, c.progress());
            assertEquals(12, c.failureTicks(4));
            int old = c.session();
            assertTrue(c.close(a));
            assertTrue(c.open(b, 12, code ^ 3, 0, 0, 0));
            assertEquals(code, c.sequence());
            assertFalse(c.input(b, old, code & 3, 13));
            for (int i = 0; i < 5; i++)
                assertTrue(c.input(b, c.session(), (code >>> (2 * i)) & 3, 14 + i));
            assertEquals(Stage.LOADING, c.stage());
        }
    }

    @Test
    void motionTravelIsMonotonicAndStaysInsideTheModelGuides() {
        assertEquals(0, liftOffset(-80));
        assertEquals(96, liftOffset(300));
        assertEquals(192, liftOffset(620));
        for (int t = 1; t <= 600; t++) assertTrue(liftOffset(t) >= liftOffset(t - 1));
    }

    @Test
    void everyBearingRequiresWThenValveThenUploadWithFortySecondsOfAttendance() {
        for (int yaw = 0; yaw < 360; yaw++) {
            var p = fresh();
            double angle = Math.toRadians(yaw);
            assertTrue(p.open(a, 1, 0, -100 * Math.sin(angle), 100, 100 * Math.cos(angle)));
            for (int i = 0; i < 5; i++) assertTrue(p.input(a, p.session(), UP, 2+i));
            for (int i = 7; i <= 65; i++) p.tick(i, true);
            assertEquals(Stage.LOADING, p.stage());
            assertFalse(p.input(a, p.session(), UP, 65));
            p.tick(66, true);
            assertEquals(Stage.SWITCH, p.stage());
            assertFalse(p.input(a, p.session(), RIGHT, 67));
            assertTrue(p.input(a, p.session(), UP, 67));
            assertNull(p.operator());
            assertEquals(a, p.actor(67));
            assertEquals(UP, p.gesture());
            assertFalse(p.startUpload());
            for (int i = 68; i <= 666; i++) p.tick(i, true);
            assertEquals(Stage.LIFTING, p.stage());
            p.tick(667, true);
            assertEquals(Stage.ALIGN, p.stage());
            assertFalse(p.startUpload());
            assertTrue(p.open(b, 701, 555, 1, 0, 0));
            assertEquals(yaw, p.dish().targetAzimuth(), .0001);
            assertEquals(45, p.dish().elevation(), .0001);
            assertFalse(p.dish().isAligned());
            assertFalse(p.input(b, p.session(), UP, 701));
            int key = yaw % 2 == 0 ? LEFT : RIGHT;
            assertTrue(p.input(b, p.session(), key, 701));
            assertFalse(p.input(b, p.session(), key, 701));
            for (int i = 702; i < 1000; i++) {
                if (p.owns(b)) p.input(b, p.session(), key, i);
                p.tick(i, true);
            }
            assertEquals(Stage.READY, p.stage(), "yaw=" + yaw);
            assertEquals(yaw, p.dish().azimuth(), .0001);
            assertTrue(p.dish().isLinkReady());
            assertNull(p.operator());
            assertTrue(p.startUpload());
            assertFalse(p.startUpload());
            for (int i = 1000; i < 1800; i++) p.tick(i, false);
            assertEquals(0, p.elapsed());
            for (int i = 1800; i < 2599; i++) p.tick(i, true);
            assertEquals(Stage.UPLOADING, p.stage());
            p.tick(2599, true);
            assertEquals(Stage.DONE, p.stage());
            assertEquals(100, p.percent());
            assertFalse(p.startUpload());
            assertFalse(p.open(a, 3000, 0, 1, 0, 0));
        }
    }

    @Test
    void staleOperatorReleasesKeysAndFloodCannotFinishASequenceInOneTick() {
        var p = fresh();
        assertTrue(p.open(a, 1, 0, 1, 20, 1));
        for (int i = 0; i < 4; i++) assertTrue(p.input(a, p.session(), UP, 1));
        assertFalse(p.input(a, p.session(), UP, 1));
        p.tick(601, false);
        assertNull(p.operator());
        assertTrue(p.open(b, 602, 1, 0, 0, 0));
        assertEquals(4, p.progress());
    }
}
