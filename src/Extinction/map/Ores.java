// The six ores: one noise field each over the whole map, then the few tiles every hex is guaranteed.
package Extinction.map;

import Extinction.Config;
import Extinction.map.Resources.Candidate;
import Extinction.map.Resources.CorrectionCounter;
import Extinction.map.Resources.GenerationContext;
import Extinction.map.Resources.HexCenter;
import Extinction.map.Resources.NoisePreset;
import Extinction.map.Resources.TilePoint;
import Extinction.round.Hexes;
import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.blocks.environment.OreBlock;
import mindustry.world.blocks.environment.StaticWall;

import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.function.BooleanSupplier;

public final class Ores {

    // ---------------------------------------------------------------------
    // Placement masks
    // ---------------------------------------------------------------------

    // Ore may generate anywhere inside the playable hex circle.
    private static final int ORE_MAX_RADIUS = Hexes.HEX_RADIUS;
    private static final int ORE_MAX_RADIUS_SQUARED =
            ORE_MAX_RADIUS * ORE_MAX_RADIUS;

    private static final int GUARANTEE_ORE_RADIUS = 32;
    private static final int GUARANTEE_ORE_RADIUS_SQUARED =
            GUARANTEE_ORE_RADIUS * GUARANTEE_ORE_RADIUS;

    private static final int ORE_CORE_SAFE_RADIUS = 4;
    private static final int ORE_CORE_SAFE_RADIUS_SQUARED =
            ORE_CORE_SAFE_RADIUS * ORE_CORE_SAFE_RADIUS;

    // ---------------------------------------------------------------------
    // Global warped-noise presets
    // ---------------------------------------------------------------------

    public static NoisePreset orePreset(
            Block block,
            int seedOffset,
            float scale,
            float treshold,
            float octaves,
            float falloff,
            float richnessScale
    ) {
        return new NoisePreset(
                block,
                seedOffset,
                scale,
                treshold,
                octaves,
                falloff,
                0.0f,
                0.0f,
                richnessScale,
                0.0f
        );
    }

    // ---------------------------------------------------------------------
    // Tiny fairness corrections
    // ---------------------------------------------------------------------

    /**
     * Guarantees should be nearly invisible.
     * A missing ore receives only a tiny local repair.
     */
    private static final int MIN_ORE_TILES_PER_HEX = 3;
    private static final int ORE_FALLBACK_MIN_SIZE = 3;
    private static final int ORE_FALLBACK_MAX_SIZE = 5;
    private static final int ORE_FALLBACK_MAX_LOCAL_RADIUS = 3;

    private Ores() {
    }

    // ---------------------------------------------------------------------
    // The main pass: one noise field per ore over the whole map
    // ---------------------------------------------------------------------

    public static void generateOres(GenerationContext context, NoisePreset[] presets) {
        for (NoisePreset preset : presets) {
            Ores.generateOreNoise(context.seed(), context.centers(), preset);
        }

        Ores.ensureEveryHexHasEveryOre(
                context.seed(),
                context.random(),
                context.centers(),
                context.corrections(),
                presets
        );
    }

    private static void generateOreNoise(
            int seed,
            List<HexCenter> centers,
            NoisePreset preset
    ) {
        Log.info("[EvictMapGenerator] Generating @: falloff=@ octaves=@ scale=@ treshold=@", preset.block(), preset.falloff(), preset.octaves(), preset.scale(), preset.threshold());

        int width = Vars.world.width();
        int height = Vars.world.height();

        for (int yLoop = 0; yLoop < height; yLoop++) {
            for (int xLoop = 0; xLoop < width; xLoop++) {
                // java lambda functions dislike for loop indexes
                int x = xLoop;
                int y = yLoop;

                Tile tile = Vars.world.tile(x, y);

                if (tile == null ) { continue; }
                BooleanSupplier passes = () -> {
                    return Resources.passesThreshold(seed, preset, x, y);
                };

                // floor ores
                if (
                    preset.block() instanceof OreBlock ore && !ore.wallOre
                    && tile.block().isAir()
                    && canCarryOreOverlay(tile)
                    && insideOreMask(x, y, centers)
                ) {
                    if (passes.getAsBoolean()) {
                        tile.setOverlay(preset.block());
                    }
                }

                // wall ores
                if (
                    preset.block() instanceof OreBlock ore && ore.wallOre
                    && tile.block() == Config.planet.getWall()
                ) {
                    if (passes.getAsBoolean()) {
                        boolean hasAirSides = false;

                        for (int xOffset = -1; xOffset <= 1; xOffset ++) {
                            for (int yOffset = -1; yOffset <= 1; yOffset ++) {
                                if (xOffset == 0 && yOffset == 0) { continue; } // no direction
                                if (!(xOffset == 0 || yOffset == 0)) { continue; } // diagonals
                                Tile side = Vars.world.tile(x + xOffset, y + yOffset);
                                if (side != null && side.block() == Blocks.air) {
                                    hasAirSides = true;
                                }
                            }
                        }

                        if (hasAirSides) {
                        tile.setOverlay(preset.block());
                        }
                    }
                }

                // custom floors
                if(preset.block() instanceof Floor floor
                    && insideOreMask(x, y, centers)
                    && !(floor instanceof OreBlock)
                    && tile.block() == Blocks.air
                ) {
                    if (passes.getAsBoolean()) {
                        tile.setFloor(floor);
                    }
                }

                // walls
                if(preset.block() instanceof StaticWall wall
                    && tile.block() == Blocks.air
                    && insideOreMask(x, y, centers)
                ) {
                    if (passes.getAsBoolean()) {
                        tile.setBlock(wall);
                    }
                }

            }
        }
    }

    // ---------------------------------------------------------------------
    // Ore guarantees: tiny fallback only
    // ---------------------------------------------------------------------

    private static void ensureEveryHexHasEveryOre(
            int seed,
            Random random,
            List<HexCenter> centers,
            CorrectionCounter corrections,
            NoisePreset[] orePresets
    ) {
        for (HexCenter center : centers) {
            for (NoisePreset preset : orePresets) {
                if (!(preset.block() instanceof OreBlock ore && !ore.wallOre)) { continue; }

                int existingTiles = countOreTiles(center, preset.block());

                if (existingTiles >= MIN_ORE_TILES_PER_HEX) {
                    continue;
                }

                TilePoint start = bestOreFallbackStart(
                        seed,
                        center,
                        preset,
                        false
                );

                if (start == null) {
                    start = bestOreFallbackStart(
                            seed,
                            center,
                            preset,
                            true
                    );
                }

                if (start == null) {
                    continue;
                }

                int targetSize = Math.max(
                        MIN_ORE_TILES_PER_HEX - existingTiles,
                        Resources.inclusiveRandom(
                                random,
                                ORE_FALLBACK_MIN_SIZE,
                                ORE_FALLBACK_MAX_SIZE
                        )
                );

                int placed = growOrePatch(
                        seed,
                        preset,
                        center,
                        start,
                        targetSize,
                        ORE_FALLBACK_MAX_LOCAL_RADIUS
                );

                if (placed > 0) {
                    corrections.oreFallbackRepairs++;
                }
            }
        }
    }

    private static int countOreTiles(
            HexCenter center,
            Block oreOverlay
    ) {
        int count = 0;

        for (
                int y = center.y() - GUARANTEE_ORE_RADIUS;
                y <= center.y() + GUARANTEE_ORE_RADIUS;
                y++
        ) {
            for (
                    int x = center.x() - GUARANTEE_ORE_RADIUS;
                    x <= center.x() + GUARANTEE_ORE_RADIUS;
                    x++
            ) {
                if (!insideGuaranteeOreMaskForCenter(x, y, center)) {
                    continue;
                }

                Tile tile = Vars.world.tile(x, y);

                if (tile != null && tile.overlay() == oreOverlay) {
                    count++;
                }
            }
        }

        return count;
    }

    private static TilePoint bestOreFallbackStart(
            int seed,
            HexCenter center,
            NoisePreset preset,
            boolean allowOverwrite
    ) {
        TilePoint best = null;
        float bestNoise = -Float.MAX_VALUE;

        for (
                int y = center.y() - GUARANTEE_ORE_RADIUS;
                y <= center.y() + GUARANTEE_ORE_RADIUS;
                y++
        ) {
            for (
                    int x = center.x() - GUARANTEE_ORE_RADIUS;
                    x <= center.x() + GUARANTEE_ORE_RADIUS;
                    x++
            ) {
                TilePoint point = new TilePoint(x, y);
                Tile tile = Vars.world.tile(x, y);

                if (
                        tile == null
                                || tile.block() != Blocks.air
                                || !canCarryOreOverlay(tile)
                                || !insideGuaranteeOreMaskForCenter(x, y, center)
                                || (!allowOverwrite && tile.overlay() != Blocks.air)
                ) {
                    continue;
                }

                float noise = Resources.sample(seed, preset, x, y);

                if (noise > bestNoise) {
                    bestNoise = noise;
                    best = point;
                }
            }
        }

        return best;
    }

    private static int growOrePatch(
            int seed,
            NoisePreset preset,
            HexCenter center,
            TilePoint start,
            int targetSize,
            @SuppressWarnings("SameParameterValue") int localRadius
    ) {
        PriorityQueue<Candidate> queue = Resources.candidateQueue();
        Set<TilePoint> queued = new HashSet<>();
        Set<TilePoint> placed = new HashSet<>();

        queue.add(Resources.candidate(seed, preset, start));
        queued.add(start);

        while (!queue.isEmpty() && placed.size() < targetSize) {
            TilePoint point = queue.remove().point();

            if (
                    placed.contains(point)
                            || !Resources.insideLocalRadius(point, start, localRadius)
            ) {
                continue;
            }

            Tile tile = Vars.world.tile(point.x(), point.y());

            if (
                    tile == null
                            || tile.block() != Blocks.air
                            || !canCarryOreOverlay(tile)
                            || !insideGuaranteeOreMaskForCenter(point.x(), point.y(), center)
            ) {
                continue;
            }

            tile.setOverlay(preset.block());
            placed.add(point);

            Resources.enqueueNeighbours(seed, preset, point, queue, queued);
        }

        return placed.size();
    }

    // ---------------------------------------------------------------------
    // Placement masks
    // ---------------------------------------------------------------------

    private static boolean insideOreMask(
            int x,
            int y,
            List<HexCenter> centers
    ) {
        // TODO: generalize masks between liquids and ores
        int closestDistanceSquared =
                closestCenterDistanceSquared(x, y, centers);

        return closestDistanceSquared >= ORE_CORE_SAFE_RADIUS_SQUARED
                && closestDistanceSquared <= ORE_MAX_RADIUS_SQUARED;
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private static boolean canCarryOreOverlay(Tile tile) {
        return tile.floor() == Config.planet.getFloor()
                || tile.floor() == Blocks.darksandWater;
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private static boolean insideGuaranteeOreMaskForCenter(
            int x,
            int y,
            HexCenter center
    ) {
        int distanceSquared = Resources.squaredDistance(x, y, center.x(), center.y());

        return distanceSquared >= ORE_CORE_SAFE_RADIUS_SQUARED
                && distanceSquared <= GUARANTEE_ORE_RADIUS_SQUARED;
    }

    private static int closestCenterDistanceSquared(
            int x,
            int y,
            List<HexCenter> centers
    ) {
        int closest = Integer.MAX_VALUE;

        for (HexCenter center : centers) {
            int distanceSquared = Resources.squaredDistance(x, y, center.x(), center.y());

            if (distanceSquared < closest) {
                closest = distanceSquared;
            }
        }

        return closest;
    }
}
