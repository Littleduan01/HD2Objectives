package com.myhd2.hd2objectives;

import com.myhd2.hd2objectives.core.RadarLook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RadarLookTest {
    @Test void tracksRaisedPitchPivotFromEveryApproachToTheValve() {
        // Map-relative valve (3, 0, 1). The north-facing, elevated dish starts 21/16 north.
        for (int a = 0; a < 360; a++) {
            for (double height : new double[]{1.27, 1.62, 2.43}) {
                double dx = -3 - 1.5 * Math.cos(Math.toRadians(a));
                double dz = -1 - 21.0/16 - 1.5 * Math.sin(Math.toRadians(a));
                double dy = 230.0/16 - height;
                double length = Math.sqrt(dx*dx + dy*dy + dz*dz);
                var pose = RadarLook.aim(180, 45, dx, dy, dz, RadarLook.LIFT_MS);
                double yaw = Math.toRadians(pose.yaw()), pitch = Math.toRadians(pose.pitch());
                assertEquals(dx/length, -Math.sin(yaw)*Math.cos(pitch), 1e-6);
                assertEquals(dy/length, -Math.sin(pitch), 1e-6);
                assertEquals(dz/length, Math.cos(yaw)*Math.cos(pitch), 1e-6);
                assertTrue(pose.pitch()<0);
                assertEquals(pose,RadarLook.aim(180,45,dx,dy,dz,5000));
            }
        }
    }

    @Test void crossesNorthByTheShortArcAndHandlesVerticalAim() {
        var start = RadarLook.aim(179, 22, .01, 10, -1, 0);
        assertEquals(179, start.yaw());
        assertEquals(22, start.pitch());
        float yaw = start.yaw(), pitch = start.pitch();
        for (int ms=1; ms<=RadarLook.LIFT_MS; ms++) {
            var next = RadarLook.aim(179,22,.01,10,-1,ms);
            assertTrue(next.yaw()>=yaw && next.yaw()<181);
            assertTrue(next.pitch()<=pitch);
            yaw=next.yaw();
            pitch=next.pitch();
        }
        assertTrue(yaw>180);
        assertEquals(new RadarLook.Angles(81,-90),RadarLook.aim(81,5,0,13,0,380));
    }
}
