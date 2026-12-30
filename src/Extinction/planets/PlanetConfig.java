package Extinction.planets;

import Extinction.round.BuildCheckpoints;
import Extinction.round.Hexes.HexLayoutKind;
import Extinction.map.Resources.GenerationContext;
import mindustry.game.Team;
import mindustry.type.Planet;
import mindustry.world.Block;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

public abstract class PlanetConfig {
    public PlanetConfig() {
    }

    public abstract Block getFloor();
    public abstract Block getWall();
    public abstract HexLayoutKind getHexLayout();
    public abstract void generateResources(GenerationContext context);

    public abstract Planet getPlanet();

    public abstract Block getDefaultCore();
    public abstract Block  getFallenCore();
    public abstract String getStartSchematic();
    public abstract void fillStartingItems(CoreBuild core);
    public abstract void scheduleBuildOrder(Team team, BuildCheckpoints buildCheckpoints);
}