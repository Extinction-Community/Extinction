package Extinction.planets;

import Extinction.map.Ores;
import Extinction.map.Vents;
import Extinction.map.Resources.GenerationContext;
import Extinction.map.Resources.NoisePreset;
import Extinction.round.BuildCheckpoints;
import Extinction.round.BuildCheckpoints.BlockStep;
import Extinction.round.BuildCheckpoints.UnitStep;
import Extinction.round.Hexes.HexLayoutKind;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Planets;
import mindustry.content.UnitTypes;
import mindustry.game.Team;
import mindustry.type.Planet;
import mindustry.world.Block;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

public final class Erekir extends PlanetConfig {
    @Override public Block getFloor() { return Blocks.crystallineStone; }
    @Override public Block getWall() { return Blocks.duneWall; }
    @Override public HexLayoutKind getHexLayout() { return HexLayoutKind.Circles; }
    @Override public void generateResources(GenerationContext context) {
        Ores.generateOres(context, new NoisePreset[]{
                Ores.orePreset(this.getWall(), 542, 17f, 0.83f, 1f, 0.11f, 100.0f),
                Ores.orePreset(Blocks.arkyciteFloor, 701, 45f, 0.88f, 3.5f, 0.2f, 100.0f),
                Ores.orePreset(Blocks.slag, 359, 45f, 0.88f, 3.5f, 0.2f, 100.0f),
                Ores.orePreset(Blocks.oreBeryllium, 601, 45f, 0.77f, 3.5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.oreTungsten, 709, 35f, 0.7f, 5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.oreCrystalThorium, 811, 40f, 0.75f, 3.5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.wallOreThorium, 811, 40f, 0.72f, 3.5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.wallOreTungsten, 709, 35f, 0.67f, 5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.wallOreGraphite, 312, 35f, 0.65f, 5f, 0.6f, 100.0f),
                Ores.orePreset(Blocks.wallOreBeryllium, 601, 45f, 0.63f, 3.5f, 0.6f, 100.0f),
        });
        Vents.generateVents(context, 4, 5, Blocks.crystallineVent);
    }

    @Override public Planet getPlanet() { return Planets.erekir; }

    @Override public Block getDefaultCore() { return Blocks.coreBastion; }
    @Override public Block getFallenCore() { return Blocks.coreBastion; }
    @Override public String getStartSchematic() { return "bXNjaAF4nGNgZWBlYeBKzs8rSc0r8U0sYGCqrmVgy0lMSs0pZmCKjmVgyUvMTWVgd84sSUxJzWHgTkktTi7KLCjJzM9jYGBk4EnOL0rVTYbKgkQYmICQAQAUXRYu"; } // ? add a starting base for erekir too?
    @Override public void fillStartingItems(CoreBuild core) {
        core.items.add(Items.beryllium, 1100);
        core.items.add(Items.graphite, 410);
        core.items.add(Items.silicon, 410);
        core.items.add(Items.tungsten, 200);
    }
    @Override public void scheduleBuildOrder(Team team, BuildCheckpoints buildCheckpoints) {
        buildCheckpoints.addStep(new UnitStep(UnitTypes.stell), "Stell", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.electrolyzer), "Electrolyzer", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.impactDrill), "Impact drill", team);
        buildCheckpoints.addStep(new UnitStep(UnitTypes.locus), "Locus", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.chemicalCombustionChamber), "CCC", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.largePlasmaBore), "Advanced plasma bore", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.afflict), "Afflict", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.titan), "Titan", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.carbideCrucible), "Carbide", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.surgeCrucible), "Surge alloy", team);
        buildCheckpoints.addStep(new BlockStep(Blocks.phaseSynthesizer), "Phase fabric", team);
    }
}
