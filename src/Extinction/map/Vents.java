package Extinction.map;

import java.util.*;
import java.util.function.Consumer;

import Extinction.map.Resources.GenerationContext;
import Extinction.map.Resources.HexCenter;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.world.Block;
import mindustry.world.Tile;

public final class Vents {
    private static final int VENT_MAX_RADIUS = 34;
    private static final int VENT_MAX_RADIUS_SQUARED = VENT_MAX_RADIUS * VENT_MAX_RADIUS;

    private static final int VENT_SAFE_RADIUS = 6;
    private static final int VENT_SAFE_RADIUS_SQUARED = VENT_SAFE_RADIUS * VENT_SAFE_RADIUS;

    private static final int VENT_SIZE = 3;

    public static void generateVents(GenerationContext context, int minVents, int maxVents, Block ventBlock) {
        for (HexCenter center : context.centers()) {
            Map<Point2, Integer> listPositions = new HashMap<>();
            List<Point2> possibillities = new ArrayList<>();

            // find all possible positions for vents and keep in a set
            Geometry.circle(center.x(), center.y(), VENT_MAX_RADIUS, (bottomLeftX, bottomLeftY) -> {
                Point2 bottomLeft = new Point2(bottomLeftX, bottomLeftY);

                if (Resources.squaredDistance(center.x(), center.y(), bottomLeftX + VENT_SIZE - 1,
                        bottomLeftY + VENT_SIZE - 1) >= VENT_MAX_RADIUS_SQUARED) {
                    return;
                }
                // make sure we stay away from core
                if (Resources.squaredDistance(center.x(), center.y(), bottomLeftX + VENT_SIZE - 1,
                        bottomLeftY + VENT_SIZE - 1) <= VENT_SAFE_RADIUS_SQUARED) {
                    return;
                }
                // TODO: this is a bit performance heavy i guess, there is probably a smarter way
                for (int ventX = 0; ventX < VENT_SIZE; ventX++) {
                    for (int ventY = 0; ventY < VENT_SIZE; ventY++) {
                        Point2 position = bottomLeft.cpy();
                        position.add(new Point2(ventX, ventY));
                        Tile tile = Vars.world.tile(position.x, position.y);
                        if (tile == null) { return; } // shouldn't be but it doesn't hurt to check
                        if (!tile.block().isAir()) { return; } // make sure we staw away from walls
                        if (tile.floor().isLiquid) { return; } // make sure we stay away from liquid puddles
                    }
                }


                possibillities.add(bottomLeft);
                listPositions.put(bottomLeft, possibillities.size() - 1);

            });

            // O(1) removal by swapping last element and this vent position then removing it
            // from the array
            Consumer<Point2> removePosition = (Point2 position) -> {
                Integer index = listPositions.remove(position);
                if (index == null)
                    return;
                Point2 last = possibillities.remove(possibillities.size() - 1);
                if (index < possibillities.size()) {
                    possibillities.set(index, last);
                    listPositions.put(last, index);
                }
            };

            int ventCount = context.random().nextInt(minVents, maxVents + 1);
            for (int ventI = 0; ventI < ventCount; ventI++) {
                // each time we pick a random valid position, place a vent there and remove all
                // surrounding valid positions if present

                if (possibillities.size() == 0) {
                    Log.warn("Can't fit more vents into the hex");
                    continue;
                }
                Point2 bottomLeft = possibillities.get(context.random().nextInt(possibillities.size()));

                for (int ventX = 0; ventX < VENT_SIZE; ventX++) {
                    for (int ventY = 0; ventY < VENT_SIZE; ventY++) {
                        Point2 position = bottomLeft.cpy();
                        position.add(new Point2(ventX, ventY));
                        Tile.setFloor(Vars.world.tile(position.x, position.y), ventBlock, Blocks.air);
                    }
                }

                // region where new vents' bottom left positions can't be located
                for (int limitX = -2; limitX < VENT_SIZE; limitX++) {
                    for (int limitY = -2; limitY < VENT_SIZE; limitY++) {
                        Point2 position = bottomLeft.cpy();
                        position.add(new Point2(limitX, limitY));
                        removePosition.accept(position);
                    }
                }
            }
        }
    }
}
