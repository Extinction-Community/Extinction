package Extinction.planets;

import Extinction.map.Ores;
import Extinction.map.Resources.GenerationContext;
import Extinction.map.Resources.NoisePreset;
import Extinction.Config;
import Extinction.round.Hexes.HexLayoutKind;
import Extinction.map.Liquids;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Planets;
import mindustry.type.Planet;
import mindustry.world.Block;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

public final class Serpulo extends PlanetConfig {
    private static final String START_SCHEMATIC_BASE64 =
            "bXNjaAF4nDWTbW7UMBCGJ3Y+vHG85Qi9wEr8RL0DJ0D8cFMjVgpJlE1bqqr34K4Uyrzz0o02T5zMvPPhsVzJVS31nH8U+VAezuN+"
                    + "fdnztl9/Lz+vpR+XeS/z/jmvkp4/3jxfxi2vN59eXiTeFV2c1/28zCLSTvm2TBdxX772EsdlXct2eszTJD5vowQVeihPyybxskx5"
                    + "O615LpN0lzHve9mkuzU+Sb8uj+o5L3dFwv08LflOPw/jspXTfD9O5f4iMZ+307c87os6iPzSv1R66c8Rnohiv4FIeFmZLc1xc3zw"
                    + "RC0VXjQUaomO+oEmB6InolRQGbhKtDxi5fgMgcorHLJy+vdALR6vLJBjIIdA+BZociB6IhKDeGgmRjiyVnkv2XkTgDrWiGYRPCN4"
                    + "RvCI0CgO4mDZI0EPaXxNFDPpmpo1NJFzQ7SEirWKEDT3t1dYVZ3eD2oVPLxMsaZiQ6kGaTSC6K5T1DDWq4Ma+tGjMQ3KBQYiQail"
                    + "QgsFQHNukUBwb381CsKjkybQUqClQAsBtLdCTzrsCeCJmuhpEomBML9Av0C/QL8Av1bRa/xXzUBLqtBZ26jA2gNqdzYyFeAIT6hA"
                    + "p+jRkIP6OeyI+R3YM5sx7I9WXMMODr001jNU2oYKsStMiZYFBEJjQTLauHtIpfcD4QATjtyMiF3BqkW1kUqRStGyVvx3P76fJ8eh"
                    + "rzA3tiEDR3vA8AENYZoDNQdqDtCEu03xQM3Ec4lXDgfJcYXBVNREQ5hmomaiZmKeybqkiDgnCSli85P26ffbH1O0w3m0k6lwXHki"
                    + "wvnIPTgil3+LrVgo";

    public Serpulo() {
        super();
    }

    @Override public Block getFloor() { return Blocks.darksand; }
    @Override public Block getWall() { return Blocks.dirtWall; }
    @Override public HexLayoutKind getHexLayout() { return HexLayoutKind.Compact; }
    @Override public void generateResources(GenerationContext context) {
        // TODO: waiting for vinnys permission to turn these into ores
        Liquids.generateWaterPatches(
                context,
                Config.waterSettings
        );
        Liquids.generateTarPatches(context);
        Ores.generateOres(context, new NoisePreset[]{
            Ores.orePreset(Blocks.oreCopper, 101, 29.94f, 0.82f, 3.10f, 0.13f, 125.0f),
            Ores.orePreset(Blocks.oreLead, 211, 27.44f, 0.83f, 3.10f, 0.16f, 120.0f),
            Ores.orePreset(Blocks.oreCoal, 307, 24.95f, 0.83f, 1.71f, 0.20f, 110.0f),
            Ores.orePreset(Blocks.oreTitanium, 401, 27.44f, 0.86f, 1.98f, 0.12f, 105.0f),
            Ores.orePreset(Blocks.oreThorium, 503, 29.94f, 0.88f, 2.20f, 0.14f, 105.0f),
            Ores.orePreset(Blocks.oreScrap, 353, 24.95f, 0.83f, 2.34f, 0.17f, 110.0f)
        });
    }

    @Override public Planet getPlanet() { return Planets.serpulo; }

    @Override public Block getDefaultCore() { return Blocks.coreShard; }
    @Override public Block getFallenCore() { return Blocks.coreNucleus; }
    @Override public String getStartSchematic() { return START_SCHEMATIC_BASE64; }
    @Override public void fillStartingItems(CoreBuild core) {
        core.items.add(Items.copper, 900);
        core.items.add(Items.lead, 900);
        core.items.add(Items.metaglass, 100);
        core.items.add(Items.graphite, 200);
        core.items.add(Items.titanium, 50);
        core.items.add(Items.scrap, 1000);
        core.items.add(Items.silicon, 400);
    }
}
