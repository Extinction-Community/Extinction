// /flag: an admin locks an account by hand, through a picker and a confirmation, like /free.
package Extinction.vpn;

import Extinction.players.Players.PlayerNames;
import Extinction.players.StoredPlayers;
import Extinction.shared.Dialogs;

import arc.util.Strings;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.ui.Menus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Hub only in effect: the hub owns the lock list, and a /flag on a match server answers with where to go.
public final class FlagMenu {

    private static final int PICKER_MENU_COLUMNS = 2;

    // Same cap as the /ban picker; a tighter name reaches anyone past it.
    private static final int MAX_PICKER_MATCHES = 20;

    // One picker or confirmation target: the account and the name shown for it.
    private record Target(String uuid, String name) {
    }

    private final PlayerLock lock;
    private final StoredPlayers storedPlayers;

    // True on the hub, which owns the lock list.
    private final boolean hub;

    private final int pickerMenuId;
    private final int confirmMenuId;

    // Admin UUID -> ordered targets shown in their picker.
    private final Map<String, List<Target>> pickerByAdminUuid = new HashMap<>();

    // Admin UUID -> the target their confirmation menu is about.
    private final Map<String, Target> confirmByAdminUuid = new HashMap<>();

    public FlagMenu(PlayerLock lock, StoredPlayers storedPlayers, boolean hub) {
        this.lock = lock;
        this.storedPlayers = storedPlayers;
        this.hub = hub;
        this.pickerMenuId = Menus.registerMenu(this::handlePicker);
        this.confirmMenuId = Menus.registerMenu(this::handleConfirm);
    }

    public void handlePlayerLeave(Player player) {
        if (player != null) {
            pickerByAdminUuid.remove(player.uuid());
            confirmByAdminUuid.remove(player.uuid());
        }
    }

    // No name opens a picker of the online players; a name searches the stored ones, so it reaches leavers too.
    public void handleFlag(String[] args, Player player) {
        if (player == null) {
            return;
        }

        if (!player.admin) {
            player.sendMessage("[scarlet]Only admins can lock accounts.[]");
            return;
        }

        if (!hub) {
            player.sendMessage("[scarlet]Accounts are locked on the hub - use /flag there, or Discord's /flag.[]");
            return;
        }

        String query = String.join(" ", args).trim();

        if (query.isEmpty()) {
            openOnlinePicker(player);
            return;
        }

        storedPlayers.searchPlayerInfo(query, matches -> {
            if (matches.isEmpty()) {
                player.sendMessage(
                        "[scarlet]No player matches '" + query + "'.[]"
                );
                return;
            }

            if (matches.size() == 1) {
                openConfirm(player, new Target(
                        matches.get(0).uuid(),
                        matches.get(0).lastName()
                ));
                return;
            }

            openMatchesPicker(player, query, matches);
        });
    }

    private void openOnlinePicker(Player admin) {
        List<Target> targets = new ArrayList<>();

        Groups.player.each(online -> {
            // Never the admin themself, and never an account that is locked already.
            if (
                    online != null
                            && !online.uuid().equals(admin.uuid())
                            && !lock.isLocked(online.uuid())
            ) {
                targets.add(new Target(
                        online.uuid(),
                        PlayerNames.displayName(online)
                ));
            }
        });

        if (targets.isEmpty()) {
            admin.sendMessage("[scarlet]No other unlocked players are online.[]");
            return;
        }

        targets.sort(
                Comparator.comparing(Target::name, String.CASE_INSENSITIVE_ORDER)
        );

        showPicker(admin, targets, "Select a player to lock.");
    }

    private void openMatchesPicker(
            Player admin,
            String query,
            List<StoredPlayers.PlayerInfo> matches
    ) {
        int shown = Math.min(matches.size(), MAX_PICKER_MATCHES);

        List<Target> targets = new ArrayList<>();

        for (int index = 0; index < shown; index++) {
            targets.add(new Target(
                    matches.get(index).uuid(),
                    matches.get(index).lastName()
            ));
        }

        String description = matches.size() > shown
                ? "[lightgray]" + matches.size() + " players match '" + query
                        + "'. Showing the " + shown
                        + " most recent - refine the name for the rest.[]"
                : "Select a player to lock.";

        showPicker(admin, targets, description);
    }

    private void showPicker(Player admin, List<Target> targets, String description) {
        List<String[]> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();

        for (Target target : targets) {
            currentRow.add(target.name());

            if (currentRow.size() == PICKER_MENU_COLUMNS) {
                rows.add(currentRow.toArray(new String[0]));
                currentRow.clear();
            }
        }

        if (!currentRow.isEmpty()) {
            rows.add(currentRow.toArray(new String[0]));
        }

        rows.add(new String[]{"[red]Cancel"});
        pickerByAdminUuid.put(admin.uuid(), targets);

        Dialogs.menu(
                admin.con,
                pickerMenuId,
                "[scarlet]Lock an account",
                description,
                rows.toArray(new String[0][])
        );
    }

    private void handlePicker(Player admin, int option) {
        if (admin == null) {
            return;
        }

        List<Target> targets = pickerByAdminUuid.remove(admin.uuid());

        if (targets == null || option < 0 || option >= targets.size()) {
            return;
        }

        openConfirm(admin, targets.get(option));
    }

    // Always a confirmation: a lock moves an online player to Fallen at once, and their base stays behind.
    private void openConfirm(Player admin, Target target) {
        if (!admin.admin || admin.con == null || admin.con.kicked || !admin.isAdded()) return;

        if (target.uuid().equals(admin.uuid())) {
            admin.sendMessage("[scarlet]You cannot lock yourself.[]");
            return;
        }

        if (lock.isLocked(target.uuid())) {
            admin.sendMessage("[lightgray]" + target.name() + "[lightgray] is already locked.[]");
            return;
        }

        confirmByAdminUuid.put(admin.uuid(), target);

        Dialogs.menu(
                admin.con,
                confirmMenuId,
                "[accent]Confirm",
                "Lock [white]" + Strings.stripColors(target.name()) + "[]?\n\n"
                        + "[lightgray]The account can watch and use /s, but not build or chat, "
                        + "until an admin frees it with /free.\n"
                        + "A player who is online is moved to the Fallen team at once and leaves their base behind.[]",
                new String[][]{{"[scarlet]Lock", "Cancel"}}
        );
    }

    private void handleConfirm(Player admin, int option) {
        if (admin == null) {
            return;
        }

        Target target = confirmByAdminUuid.remove(admin.uuid());

        if (target == null || option != 0 || !admin.admin) {
            return;
        }

        PlayerLock.LockResult result = lock.lockByHand(target.uuid(), admin.plainName());

        admin.sendMessage(
                (result.locked() ? "[green]" : "[scarlet]") + result.line() + "[]"
        );
    }
}
