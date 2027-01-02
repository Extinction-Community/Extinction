// Discord's /search and /info: stored players found by name, and one account's card with its moderation history.
package Extinction.discord;

import Extinction.moderation.Mutes;
import Extinction.moderation.Warnings;
import Extinction.players.ModerationHistory;
import Extinction.players.Players;
import Extinction.players.StoredPlayers;
import Extinction.round.RoundTime;
import Extinction.shared.PluginLog;
import Extinction.vpn.LockList;
import Extinction.vpn.PlayerLock;

import mindustry.Vars;
import mindustry.net.Administration;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;

// The answers are built as Discord markdown and sent as built, so every name, actor and reason is made safe on its
// own here. No address is shown. Dates are UTC.
public final class PlayerLookup {

    // Players on one /search answer, and other names on one card, before the rest become "+ N more".
    private static final int MAX_LISTED = 10;

    // Room kept below Discord's limit for the last line, "+ N more".
    private static final int LAST_LINE_ROOM = 20;

    // The dash the ban log prints for "none".
    private static final String NONE = "—";

    // Mindustry's name for an account it holds no name of.
    private static final String UNKNOWN_NAME = "<unknown>";

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("d MMMM yyyy HH:mm", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private final StoredPlayers storedPlayers;
    private final ModerationHistory history;
    private final Warnings warnings;
    private final Mutes mutes;
    private final PlayerLock lock;

    public PlayerLookup(StoredPlayers storedPlayers, ModerationHistory history, Warnings warnings, Mutes mutes, PlayerLock lock) {
        this.storedPlayers = storedPlayers;
        this.history = history;
        this.warnings = warnings;
        this.mutes = mutes;
        this.lock = lock;
    }

    // Main thread. answer gets the finished message once, on the main thread.
    public void search(String name, Consumer<String> answer) {
        String query = name == null ? "" : name.trim();

        if (query.isEmpty()) {
            answer.accept("Give a player's name, or a part of it.");
            return;
        }

        storedPlayers.searchPlayerInfo(query, matches -> guarded(answer, () ->
                answer.accept(searchMessage(query, matches, PlayerLookup::isAdmin))));
    }

    public void info(String uuid, Consumer<String> answer) {
        String id = uuid == null ? "" : uuid.trim();

        if (id.isEmpty()) {
            answer.accept("Give the account's UUID.");
            return;
        }

        if (!Players.isUuid(id)) {
            answer.accept("A valid player UUID is required.");
            return;
        }

        storedPlayers.findPlayerInfoByUuid(id, stored -> guarded(answer, () ->
                history.find(id, recorded -> guarded(answer, () ->
                        answer.accept(infoMessage(card(id, stored), entries(id, recorded), System.currentTimeMillis()))))));
    }

    // The database hands its result back on the main thread, outside any try: nothing may be thrown from there
    // into the server's main loop.
    private static void guarded(Consumer<String> answer, Runnable step) {
        try {
            step.run();
        } catch (Throwable error) {
            PluginLog.err("Discord lookup failed: @", error.toString());
            answer.accept("That did not work; check the server console.");
        }
    }

    private static boolean isAdmin(String uuid) {
        Administration.PlayerInfo known = Vars.netServer == null ? null : Vars.netServer.admins.getInfoOptional(uuid);

        return known != null && known.admin;
    }

    // Main thread: what the server knows about the account right now, with or without a stored player.
    private Card card(String id, StoredPlayers.PlayerInfo stored) {
        Administration.PlayerInfo known = Vars.netServer == null ? null : Vars.netServer.admins.getInfoOptional(id);
        String name = "";
        List<String> otherNames = List.of();

        if (stored != null) {
            name = stored.lastName();
            otherNames = stored.knownNames().stream().filter(other -> !other.equals(stored.lastName())).toList();
        } else if (known != null && known.lastName != null && !known.lastName.isBlank()
                && !UNKNOWN_NAME.equals(known.lastName)) {
            name = known.lastName;
        }

        return new Card(
                id,
                name,
                otherNames,
                known != null && known.admin,
                Vars.netServer != null && Vars.netServer.admins.isIDBanned(id),
                mutes.isMuted(id),
                lock.isLocked(id),
                stored != null,
                stored == null ? 0L : stored.firstSeenMillis(),
                stored == null ? 0L : stored.lastSeenMillis(),
                stored == null ? 0L : stored.totalPlaytimeMillis(),
                stored == null ? 0 : stored.elo()
        );
    }

    // What was recorded, the warnings from their own list, and a current lock the history holds no entry for.
    private List<ModerationHistory.Entry> entries(String id, List<ModerationHistory.Entry> recorded) {
        LockList.Entry current = null;

        for (LockList.Entry entry : lock.lockedEntries()) {
            if (id.equals(entry.uuid())) {
                current = entry;
                break;
            }
        }

        return merged(recorded, warnings.historyEntries(id), current);
    }

    // What /info shows above the history; stored is false for an account the player database does not hold.
    record Card(String uuid, String name, List<String> otherNames, boolean admin, boolean banned, boolean muted,
                boolean locked, boolean stored, long firstSeenMillis, long lastSeenMillis, long playtimeMillis, int elo) { }

    static String searchMessage(String query, List<StoredPlayers.PlayerInfo> matches, Predicate<String> isAdmin) {
        if (matches.isEmpty()) {
            return "No player matches '" + DiscordFormat.playerText(query) + "'.";
        }

        List<String> lines = new ArrayList<>();

        for (StoredPlayers.PlayerInfo match : matches.subList(0, Math.min(MAX_LISTED, matches.size()))) {
            lines.add("`" + match.uuid() + "` "
                    + DiscordFormat.playerName(match.lastName()).replace("](", "]\\(")
                    + " | **" + (isAdmin.test(match.uuid()) ? "admin" : "player") + "** `"
                    + date(match.lastSeenMillis()) + "` `" + date(match.firstSeenMillis()) + "`");
        }

        if (matches.size() > MAX_LISTED) {
            lines.add("+ " + (matches.size() - MAX_LISTED) + " more");
        }

        return String.join("\n", lines);
    }

    // The card, then the history newest first for as long as the message stays within Discord's limit.
    static String infoMessage(Card card, List<ModerationHistory.Entry> entries, long nowMillis) {
        StringBuilder message = new StringBuilder()
                .append("## Player info")
                .append("\n**UUID:** `").append(card.uuid()).append('`')
                .append("\n**Name:** ").append(card.name().isEmpty() ? NONE : DiscordFormat.codeSpan(card.name()))
                .append("\n**Other names:** ").append(otherNames(card.otherNames()))
                .append("\n**Rank:** ").append(card.admin() ? "admin" : "player")
                .append("\n**Banned:** ").append(yesOrNo(card.banned()))
                .append("\n**Muted:** ").append(yesOrNo(card.muted()))
                .append("\n**Locked:** ").append(yesOrNo(card.locked()))
                .append("\n**Activity range:** ").append(card.stored()
                        ? "`" + date(card.firstSeenMillis()) + "` to `" + date(card.lastSeenMillis()) + "`"
                        : NONE)
                .append("\n**Time in game:** ").append(card.stored() ? RoundTime.formatDuration(card.playtimeMillis()) : NONE)
                .append("\n**Elo:** ").append(card.stored() ? Integer.toString(card.elo()) : NONE)
                .append("\n## History");

        if (entries.isEmpty()) {
            return message.append("\nNo moderation actions recorded.").toString();
        }

        int shown = 0;

        for (ModerationHistory.Entry entry : entries) {
            String line = historyLine(entry, nowMillis);

            if (message.length() + 1 + line.length() + LAST_LINE_ROOM > DiscordFormat.MAX_MESSAGE) {
                break;
            }

            message.append('\n').append(line);
            shown++;
        }

        if (shown < entries.size()) {
            message.append("\n+ ").append(entries.size() - shown).append(" more");
        }

        return message.toString();
    }

    private static String otherNames(List<String> names) {
        if (names.isEmpty()) {
            return NONE;
        }

        List<String> spans = new ArrayList<>();

        for (String name : names.subList(0, Math.min(MAX_LISTED, names.size()))) {
            spans.add(DiscordFormat.codeSpan(name));
        }

        String listed = String.join(", ", spans);

        return names.size() > MAX_LISTED ? listed + " + " + (names.size() - MAX_LISTED) + " more" : listed;
    }

    private static String yesOrNo(boolean value) {
        return value ? "yes" : "no";
    }

    private static String historyLine(ModerationHistory.Entry entry, long nowMillis) {
        String line = "- " + DiscordFormat.codeSpan(entry.actor()) + " " + DiscordFormat.escapeMarkdown(entry.verb())
                + " " + DiscordFormat.codeSpan(entry.name()) + " " + age(entry.timeMillis(), nowMillis);

        return entry.reason() == null || entry.reason().isBlank()
                ? line
                : line + " with the **reason:** " + DiscordFormat.playerText(entry.reason());
    }

    // A current lock is shown from the lock list unless the history holds its entry: one set before this version has none.
    static List<ModerationHistory.Entry> merged(List<ModerationHistory.Entry> recorded,
                                                List<ModerationHistory.Entry> warned, LockList.Entry lock) {
        List<ModerationHistory.Entry> all = new ArrayList<>(recorded);
        all.addAll(warned);

        if (lock != null && recorded.stream().noneMatch(entry -> isLock(entry)
                && entry.timeMillis() >= lock.sinceMillis() - 1000L)) {
            all.add(lock.byHand()
                    ? new ModerationHistory.Entry(lock.sinceMillis(), lock.uuid(), lock.name(), ModerationHistory.FLAGGED,
                            ModerationHistory.shownActor(lock.by()), "")
                    : new ModerationHistory.Entry(lock.sinceMillis(), lock.uuid(), lock.name(), ModerationHistory.LOCKED,
                            ModerationHistory.VPN_CHECK, lock.reason()));
        }

        // Newest first; the sort is stable, so entries of the same time keep the order above.
        all.sort(Comparator.comparingLong(ModerationHistory.Entry::timeMillis).reversed());
        return all;
    }

    private static boolean isLock(ModerationHistory.Entry entry) {
        return ModerationHistory.LOCKED.equals(entry.verb()) || ModerationHistory.FLAGGED.equals(entry.verb());
    }

    // "4 months, 26 days ago": the largest unit that is not zero, and for years and months the one below it.
    static String age(long thenMillis, long nowMillis) {
        OffsetDateTime then = Instant.ofEpochMilli(thenMillis).atOffset(ZoneOffset.UTC);
        OffsetDateTime now = Instant.ofEpochMilli(nowMillis).atOffset(ZoneOffset.UTC);

        if (!then.isBefore(now)) {
            return "just now";
        }

        long years = ChronoUnit.YEARS.between(then, now);
        OffsetDateTime rest = then.plusYears(years);
        long months = ChronoUnit.MONTHS.between(rest, now);
        rest = rest.plusMonths(months);
        long days = ChronoUnit.DAYS.between(rest, now);
        rest = rest.plusDays(days);
        long hours = ChronoUnit.HOURS.between(rest, now);
        rest = rest.plusHours(hours);
        long minutes = ChronoUnit.MINUTES.between(rest, now);

        if (years > 0L) {
            return counted(years, "year") + (months > 0L ? ", " + counted(months, "month") : "") + " ago";
        }

        if (months > 0L) {
            return counted(months, "month") + (days > 0L ? ", " + counted(days, "day") : "") + " ago";
        }

        if (days > 0L) {
            return counted(days, "day") + " ago";
        }

        if (hours > 0L) {
            return counted(hours, "hour") + " ago";
        }

        return minutes > 0L ? counted(minutes, "minute") + " ago" : "just now";
    }

    private static String counted(long count, String unit) {
        return count + " " + unit + (count == 1L ? "" : "s");
    }

    // "10 December 2026 01:47", UTC.
    static String date(long millis) {
        return DATE.format(Instant.ofEpochMilli(millis));
    }
}
