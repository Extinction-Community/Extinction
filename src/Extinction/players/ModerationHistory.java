// What was done to an account - bans, mutes, flags, frees: taken from the hub's reports, stored, read back for Discord's /info.
package Extinction.players;

import Extinction.bans.Bans;
import Extinction.moderation.WordFilter;
import Extinction.shared.PluginLog;
import Extinction.vpn.PlayerLock;

import mindustry.Vars;
import mindustry.net.Administration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

// The table moderation_history of the player database. Only the hub writes it, and no address is stored in it.
public final class ModerationHistory {

    // The verbs, as the history shows them.
    public static final String BANNED = "banned";
    public static final String UNBANNED = "unbanned";
    public static final String MUTED = "muted";
    public static final String UNMUTED = "unmuted";
    public static final String FLAGGED = "flagged";   // a lock an admin set by hand
    public static final String LOCKED = "locked";     // the gate's lock
    public static final String FREED = "freed";
    public static final String WARNED = "warned";

    // Who acted where no admin did: the gate's lock and the automatic free.
    public static final String VPN_CHECK = "VPN check";

    // The reason of the automatic free.
    private static final String AUTO_FREE_REASON = "joined without a VPN";

    // Mindustry's name for an account it holds no name of.
    private static final String UNKNOWN_NAME = "<unknown>";

    private static final String INSERT =
            "INSERT INTO moderation_history (at_ms, uuid, name, verb, actor, reason) "
                    + "VALUES (?, ?, ?, ?, ?, ?)";

    // The same, but only where the verb differs from the account's last ban line; no ban line counts as not banned.
    private static final String INSERT_WHERE_BAN_STATE_CHANGES =
            "INSERT INTO moderation_history (at_ms, uuid, name, verb, actor, reason) "
                    + "SELECT ?, ?, ?, ?, ?, ? "
                    + "WHERE COALESCE((SELECT verb FROM moderation_history "
                    + "WHERE uuid = ? AND verb IN ('banned', 'unbanned') "
                    + "ORDER BY at_ms DESC, id DESC LIMIT 1), 'unbanned') <> ?";

    // One action on one account: when, whose, the name it had then, what, by whom, and why when a reason was given.
    public record Entry(long timeMillis, String uuid, String name, String verb, String actor, String reason) { }

    private final PlayerDb db;

    public ModerationHistory(PlayerDb db) {
        this.db = db;
    }

    static void createSchema(Statement statement) throws SQLException {
        statement.executeUpdate(
                "CREATE TABLE IF NOT EXISTS moderation_history ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "at_ms INTEGER NOT NULL,"
                        + "uuid TEXT NOT NULL,"
                        + "name TEXT NOT NULL,"
                        + "verb TEXT NOT NULL,"
                        + "actor TEXT NOT NULL,"
                        + "reason TEXT NOT NULL DEFAULT ''"
                        + ")"
        );

        statement.executeUpdate(
                "CREATE INDEX IF NOT EXISTS idx_moderation_history_uuid "
                        + "ON moderation_history(uuid)"
        );
    }

    // Main thread. A ban or an unban: one entry for every account it covered. The import of old bans is not history.
    // One of an address names every account ever seen there, so it writes a line only where the ban state changes.
    public void recordBan(Bans.Report report) {
        try {
            if (report == null || report.kind() == Bans.Report.Kind.IMPORT) {
                return;
            }

            long now = System.currentTimeMillis();
            String verb = report.kind() == Bans.Report.Kind.UNBAN ? UNBANNED : BANNED;
            String actor = shownActor(report.origin() == null ? null : report.origin().actor());
            String reason = banReason(report);
            boolean byAddress = report.ips().contains(report.seedLabel());
            List<Entry> entries = new ArrayList<>();

            for (String uuid : report.uuids()) {
                add(entries, now, uuid, storedName(uuid), verb, actor, reason);
            }

            store(entries, byAddress);
        } catch (RuntimeException error) {
            PluginLog.err("Moderation history: could not record an action: @", error.toString());
        }
    }

    // Main thread. A lock by the gate or by hand, and a free. A locked account's later joins are not history.
    public void recordLock(PlayerLock.Event event) {
        try {
            if (event == null || event.kind() == PlayerLock.Event.Kind.JOINED) {
                return;
            }

            long now = System.currentTimeMillis();
            List<Entry> entries = new ArrayList<>();

            switch (event.kind()) {
                case LOCKED -> add(entries, now, event.uuid(), event.name(), LOCKED, VPN_CHECK,
                        event.verdict() == null ? "" : event.verdict().flags());
                case LOCKED_BY_HAND -> add(entries, now, event.uuid(), event.name(), FLAGGED,
                        shownActor(event.actor()), event.reason());
                case FREED -> {
                    boolean automatic = PlayerLock.AUTO_FREE_ACTOR.equals(event.actor());

                    add(entries, now, event.uuid(), event.name(), FREED,
                            automatic ? VPN_CHECK : shownActor(event.actor()),
                            automatic ? AUTO_FREE_REASON : "");
                }
            }

            store(entries, false);
        } catch (RuntimeException error) {
            PluginLog.err("Moderation history: could not record an action: @", error.toString());
        }
    }

    // Main thread. One action on one account, as the caller names it: a mute or an unmute.
    public void record(String verb, String uuid, String name, String actor, String reason) {
        try {
            if (verb == null || verb.isBlank()) {
                return;
            }

            List<Entry> entries = new ArrayList<>();
            add(entries, System.currentTimeMillis(), uuid, name, verb, shownActor(actor), reason);
            store(entries, false);
        } catch (RuntimeException error) {
            PluginLog.err("Moderation history: could not record an action: @", error.toString());
        }
    }

    // Every entry of one account, newest first. The callback runs on the main thread.
    public void find(String uuid, Consumer<List<Entry>> callback) {
        db.enqueue(() -> db.deliver(callback, load(uuid)));
    }

    // An actor as the history and the ban log name it.
    public static String shownActor(String actor) {
        String name = actor == null || actor.isBlank() ? Bans.Origin.UNKNOWN_ADMIN : actor;

        return switch (name) {
            case Bans.Origin.CONSOLE -> "Console";
            case Bans.Origin.WORD_FILTER_ACTOR -> "Word filter";
            case Bans.Origin.UNKNOWN_ADMIN -> "An admin";
            default -> name;
        };
    }

    // The filter's word and where it stood - never the chat message itself -, or the reason the admin gave.
    private static String banReason(Bans.Report report) {
        return switch (report.kind()) {
            case WORD_FILTER -> {
                WordFilter.Hit hit = report.wordFilterHit();

                yield hit == null
                        ? ""
                        : "\"" + hit.word() + "\" in " + (hit.source() == WordFilter.Hit.Source.CHAT ? "chat" : "the name");
            }
            case BAN -> report.origin() == null || report.origin().reason() == null ? "" : report.origin().reason();
            default -> "";
        };
    }

    // The name Mindustry holds for the account; the UUID stands in for an account the server has never seen.
    private static String storedName(String uuid) {
        Administration.PlayerInfo known = Vars.netServer == null || uuid == null
                ? null
                : Vars.netServer.admins.getInfoOptional(uuid);
        String name = known == null ? null : known.lastName;

        return name == null || name.isBlank() || UNKNOWN_NAME.equals(name) ? uuid : name;
    }

    // An entry needs its account: without a UUID nothing is added.
    private static void add(List<Entry> entries, long now, String uuid, String name, String verb, String actor, String reason) {
        if (uuid == null || uuid.isBlank()) {
            return;
        }

        entries.add(new Entry(now, uuid, name == null ? "" : name, verb, actor, reason == null ? "" : reason));
    }

    // One job for all entries of one action; on a match server connectForWrite() is null and nothing is written.
    // onlyWhereBanStateChanges: a ban or unban of an address writes a line only where it changes the account's ban
    // state as the history knows it; an account with no ban line counts as not banned.
    private void store(List<Entry> entries, boolean onlyWhereBanStateChanges) {
        if (entries.isEmpty()) {
            return;
        }

        db.enqueue(() -> {
            try (Connection connection = db.connectForWrite()) {
                if (connection == null) return;
                try (PreparedStatement statement = connection.prepareStatement(
                        onlyWhereBanStateChanges ? INSERT_WHERE_BAN_STATE_CHANGES : INSERT)) {
                    for (Entry entry : entries) {
                        statement.setLong(1, entry.timeMillis());
                        statement.setString(2, entry.uuid());
                        statement.setString(3, entry.name());
                        statement.setString(4, entry.verb());
                        statement.setString(5, entry.actor());
                        statement.setString(6, entry.reason());

                        if (onlyWhereBanStateChanges) {
                            statement.setString(7, entry.uuid());
                            statement.setString(8, entry.verb());
                        }

                        statement.executeUpdate();
                    }
                }
            }
        });
    }

    private List<Entry> load(String uuid) throws SQLException {
        List<Entry> result = new ArrayList<>();

        if (uuid == null || uuid.isBlank()) {
            return result;
        }

        try (
                Connection connection = db.connect();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT at_ms, uuid, name, verb, actor, reason FROM moderation_history "
                                + "WHERE uuid = ? ORDER BY at_ms DESC, id DESC"
                )
        ) {
            statement.setString(1, uuid);

            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new Entry(
                            rows.getLong("at_ms"),
                            rows.getString("uuid"),
                            rows.getString("name"),
                            rows.getString("verb"),
                            rows.getString("actor"),
                            rows.getString("reason")
                    ));
                }
            }
        }

        return result;
    }
}
