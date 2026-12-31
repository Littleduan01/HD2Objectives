package com.myhd2.hd2objectives.core;

/** The open passage shared by nest collision and blast classification, in block coordinates. */
public final class NestBore {
    public static final double LEFT = 0.12;
    public static final double RIGHT = 0.88;
    public static final double FLOOR = 0.25;
    public static final double CEILING = 0.85;
    public static final double BACK = 0.82;
    private static final double EPSILON = 1.0E-7;

    private NestBore() {}

    /**
     * The front slab faces out along (facingX, facingZ). An impact must pass the lip.
     * Inside the opening a projectile stops exactly on an inner wall, floor or the backstop.
     * Allow rounding on those surfaces, including after subtracting large world coordinates.
     */
    public static boolean contains(int facingX, int facingZ, double x, double y, double z) {
        if (Math.abs(facingX) + Math.abs(facingZ) != 1) return false;
        double across = 0.5 - (x - 0.5) * facingZ + (z - 0.5) * facingX;
        double depth = 0.5 - (x - 0.5) * facingX - (z - 0.5) * facingZ;
        return depth > EPSILON && depth <= BACK + EPSILON
                && across >= LEFT - EPSILON && across <= RIGHT + EPSILON
                && y >= FLOOR - EPSILON && y <= CEILING + EPSILON;
    }
}
