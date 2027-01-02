// The start package a new team gets around its first core.
package Extinction.round;

import arc.struct.Seq;
import arc.util.Log;
import mindustry.Vars;
import mindustry.game.Schematic;
import mindustry.game.Schematic.Stile;
import mindustry.game.Schematics;
import mindustry.game.Team;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import Extinction.round.CoreCapture.CoreMarkerFloor;

// The schematic is embedded as Base64, so the plugin stays one jar. It is 15x15 with one Nucleus in its
// middle, at local 7,7; rotations and block configurations are kept.
public final class StartLoadout {
    private static final Schematic START_SCHEMATIC = Schematics.readBase64(Extinction.Config.planet.getStartSchematic());

    private StartLoadout() {
    }

    public static void place(int coreX, int coreY, Team team) {
        Stile schematicCore = START_SCHEMATIC.tiles.find(
                stile -> stile.block instanceof mindustry.world.blocks.storage.CoreBlock);

        if (schematicCore == null) {
            throw new IllegalStateException(
                    "Embedded Evict start schematic does not contain a core.");
        }

        int offsetX = coreX - schematicCore.x;
        int offsetY = coreY - schematicCore.y;

        /*
         * Sort by schematic priority like Mindustry's own loadout placer.
         * tile.setNet() is used instead of plain setBlock() because this package
         * is placed after a player joins an already-running server.
         */
        Seq<Stile> sortedTiles = START_SCHEMATIC.tiles.copy();
        sortedTiles.sort(stile -> -stile.block.schematicPriority);

        CoreMarkerFloor.place(coreX, coreY);

        for (Stile stile : sortedTiles) {
            Tile tile = Vars.world.tile(
                    stile.x + offsetX,
                    stile.y + offsetY);

            if (tile == null) {
                throw new IllegalStateException(
                        "Start schematic reaches outside the map at "
                                + (stile.x + offsetX)
                                + ","
                                + (stile.y + offsetY)
                                + ".");
            }

            tile.setNet(stile.block, team, stile.rotation);

            if (tile.build != null) {
                tile.build.configureAny(stile.config);
            }
        }

        Tile coreTile = Vars.world.tile(coreX, coreY);

        if (coreTile == null
                || !(coreTile.build instanceof CoreBuild core)) {
            throw new IllegalStateException(
                    "Start schematic did not place a Nucleus at "
                            + coreX + "," + coreY + ".");
        }

        fillStartingItems(core);

        Log.info(
                "[EvictMapGenerator] Placed 15x15 start schematic and starting resources for team #@ at @,@.",
                team.id,
                coreX,
                coreY);
    }

    private static void fillStartingItems(CoreBuild core) {
        core.items.clear();
        Extinction.Config.planet.fillStartingItems(core);
    }
}
