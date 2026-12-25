package pathwalker.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import pathwalker.core.Flight.End;
import pathwalker.core.Flight.Glider;

class FlightTest {
    private static final Flight.Air GROUND = (x, y, z) -> y >= 0;

    private static Glider at(double y, double speed) {
        return new Glider(0, y, 0, 0, 0, speed, 0, 0);
    }

    @Test
    void lookingUpIsAsGoodAsAParachute() {
        Glider end = Flight.fly(at(60, 1.5), GROUND, Flight.straight(0, Flight.PARACHUTE, 8), 0, 1000);
        assertEquals(End.LANDED, end.end);
        assertTrue(end.speed() < 0.4 && end.vy > -0.4, end.speed() + " " + end.vy);
    }

    @Test
    void aSteepDiveEndsBadly() {
        assertEquals(End.CRASHED, Flight.fly(at(60, 1), GROUND, Flight.straight(0, 60, 8), 0, 1000).end);
    }

    @Test
    void wallsHurtOnlyAtSpeed() {
        Flight.Air wall = (x, y, z) -> y >= 0 && z < 40;
        assertEquals(End.CRASHED, Flight.fly(at(60, 1.5), wall, Flight.straight(0, 0, 8), 0, 100).end);
        assertEquals(End.LANDED, Flight.fly(at(20, 0.2), (x, y, z) -> y >= 0 && z < 5, Flight.landing(0, 50, 8), 0, 1000).end);
    }

    @Test
    void rocketsClimb() {
        Glider end = Flight.fly(at(1, 0), GROUND, (g, i) -> g.pitch = -50, 20, 30);
        assertEquals(End.FLYING, end.end);
        assertTrue(end.y > 20, "only " + end.y);
    }

    @Test
    void comesDownWhereItShould() {
        for (int yaw = 0; yaw < 360; yaw += 45) {
            Glider from = new Glider(0, 40, 0, 0, 0, 0.8, yaw, 0);
            Glider end = Flight.fly(from, GROUND, Flight.landing(10, 10, 5), 0, 1000);
            assertEquals(End.LANDED, end.end);
            assertTrue(Math.hypot(end.x - 10, end.z - 10) < 7, yaw + " " + end.x + " " + end.z);
        }
    }

    @Test
    void turnsTheShortWay() {
        assertEquals(20, Flight.difference(-170, 170), 1e-9);
        assertEquals(-20, Flight.difference(170, 550), 1e-9);
    }
}
