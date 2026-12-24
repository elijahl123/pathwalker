package pathwalker.core;

import java.util.function.Predicate;

/**
 * What the player can do at the moment.
 *
 * @param maxFall      longest drop onto land, in blocks
 * @param bucket       carries a water bucket to land longer falls with
 * @param parkour      can sprint, so also jump wide gaps and swim fast
 * @param maxSubmerged longest time in ticks to keep the player's head under water
 * @param refused      leaps and steps onto placed blocks that turned out not to work
 * @param blocks       how many blocks the player can place on the way
 * @param boat         carries a boat to cross wide water with
 * @param mount        the horse that the player rides, or null
 */
public record Skills(int maxFall, boolean bucket, boolean parkour, double maxSubmerged, Predicate<Leap> refused,
                     int blocks, boolean boat, Mount mount) {
    public Skills(int maxFall, boolean bucket, boolean parkour, double maxSubmerged, Predicate<Leap> refused) {
        this(maxFall, bucket, parkour, maxSubmerged, refused, 0, false);
    }

    public Skills(int maxFall, boolean bucket, boolean parkour, double maxSubmerged, Predicate<Leap> refused, int blocks, boolean boat) {
        this(maxFall, bucket, parkour, maxSubmerged, refused, blocks, boat, null);
    }

    /** For riding, where the horse does all the moving. */
    public Skills(Mount mount, Predicate<Leap> refused) {
        this(mount.safeFall(), false, false, Double.POSITIVE_INFINITY, refused, 0, false, mount);
    }
}
