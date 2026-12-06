package Extinction.round;

import arc.struct.*;
import mindustry.content.*;
import mindustry.game.EventType.BlockBuildEndEvent;
import mindustry.game.EventType.UnitCreateEvent;
import mindustry.game.Team;
import mindustry.type.UnitType;
import mindustry.world.Block;
import mindustry.gen.Player;

public final class BuildCheckpoints {
    private final Seq<ObjectSet<UnitType>> unitGroups = new Seq<>();
    private int offensiveT2Group;
    private int t3Group;
    private int t4Group;
    private int t5Group;

    private final ObjectMap<Integer, ObjectSet<Step>> buildOrders = new ObjectMap<Integer, ObjectSet<Step>>();
    private final ObjectMap<Step, String> stepNames = new ObjectMap<Step, String>();

    private final RoundTime roundTime;

    private ObjectMap<Integer, String> completedStepsLog = new ObjectMap<>();

    public BuildCheckpoints(RoundTime roundTime) {
        this.roundTime = roundTime;
    }

    // The unit groups are filled on first use, not in the constructor: the plugin object is created
    // before the game has loaded its units.
    private void ensureUnitGroups() {
        if (unitGroups.size > 0) {
            return;
        }

        offensiveT2Group = addUnitGroup(ObjectSet.with(
                UnitTypes.atrax, UnitTypes.mace));
        t3Group = addUnitGroup(ObjectSet.with(
                UnitTypes.fortress, UnitTypes.quasar, UnitTypes.spiroct, UnitTypes.zenith,
                UnitTypes.mega, UnitTypes.bryde, UnitTypes.cyerce));
        t4Group = addUnitGroup(ObjectSet.with(
                UnitTypes.scepter, UnitTypes.vela, UnitTypes.arkyid, UnitTypes.antumbra,
                UnitTypes.quad, UnitTypes.sei, UnitTypes.aegires));
        t5Group = addUnitGroup(ObjectSet.with(
                UnitTypes.reign, UnitTypes.corvus, UnitTypes.toxopid, UnitTypes.eclipse,
                UnitTypes.oct, UnitTypes.omura, UnitTypes.navanax));
    }

    private int addUnitGroup(ObjectSet<UnitType> units) {
        unitGroups.add(units);
        return unitGroups.size - 1;
    }

    public void beginRound() {
        completedStepsLog.clear();
        stepNames.clear();
        buildOrders.clear();
    }

    private Integer getUnitGroup(UnitType unit) {
        ensureUnitGroups();

        int groupIndex = 0;
        for (ObjectSet<UnitType> group : unitGroups) {
            if (group.contains(unit)) {
                return groupIndex;
            }
            groupIndex++;
        }

        return -1;
    }

    private void addStep(Step step, String name, Team team) {
        stepNames.put(step, name);
        buildOrders.get(team.id).add(step);
    }

    // TODO: more build orders
    public void scheduleDomeRush(Team team) {
        ensureUnitGroups();

        if (!buildOrders.containsKey(team.id)) {
            buildOrders.put(team.id, new ObjectSet<Step>());
            completedStepsLog.put(team.id, "");
        }

        addStep(new BlockStep(Blocks.blastDrill), "Airblast", team);
        addStep(new UnitStep(UnitTypes.poly), "Polies", team);
        addStep(new BlockStep(Blocks.plastaniumCompressor), "Plastanium", team);
        addStep(new BlockStep(Blocks.surgeSmelter), "Surge alloy", team);
        addStep(new BlockStep(Blocks.siliconCrucible), "Crucible", team);
        addStep(new BlockStep(Blocks.overdriveDome), "Overdrive Dome", team);

        addStep(new UnitGroupStep(offensiveT2Group), "Offensive T2", team);
        addStep(new UnitGroupStep(t3Group), "T3", team);
        addStep(new UnitGroupStep(t4Group), "T4", team);
        addStep(new UnitGroupStep(t5Group), "T5", team);
    }

    public void showCheckpoints(Player player) {
        String log = completedStepsLog.get(player.team().id, ""); // player might not have been registered yet
        if (log.length() > 0) {
            player.sendMessage(log);
        } else {
            player.sendMessage("No build steps completed yet!");
        }
    }

    public void checkForStep(Step checkStep, Team team) {
        if (!buildOrders.containsKey(team.id))
            scheduleDomeRush(team);

        ObjectSet<Step> steps = buildOrders.get(team.id);
        Step step = steps.get(checkStep);

        if (step != null) {
            steps.remove(step);
            announce(team, step);
        }
    }

    public void handleBlockBuilt(BlockBuildEndEvent e) {
        if (e.breaking)
            return; // skip block breaking

        checkForStep(new BlockStep(e.tile.block()), e.team);
    }

    public void handleUnitCreated(UnitCreateEvent e) {
        checkForStep(new UnitStep(e.unit.type), e.unit.team);
        checkForStep(new UnitGroupStep(getUnitGroup(e.unit.type)), e.unit.team);
    }

    public void handleTeamCreated(Team team) {
        scheduleDomeRush(team);
    }

    private void announce(Team team, Step step) {
        // TODO: checkpoint highscores or even world records?
        String newLog = completedStepsLog.get(team.id);
        newLog = newLog + "[accent]" + stepNames.get(step) + ":[] " + RoundTime
                .formatDuration(roundTime.roundRuntimeMillis()) + "\n";
        completedStepsLog.put(team.id, newLog);
    }

    private interface Step {
    }

    private record BlockStep(Block block) implements Step {
    }

    private record UnitStep(UnitType unit) implements Step {
    }

    private record UnitGroupStep(Integer group) implements Step {
    }

}
