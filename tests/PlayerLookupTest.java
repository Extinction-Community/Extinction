// Checks the moderation history as it is stored and read back, and the messages Discord's /search and /info build from it.
package Extinction.discord;

import Extinction.bans.Bans;
import Extinction.moderation.Warnings;
import Extinction.moderation.WordFilter;
import Extinction.players.ModerationHistory;
import Extinction.players.ModerationHistory.Entry;
import Extinction.players.PlayerDb;
import Extinction.players.StoredPlayers;
import Extinction.vpn.LockList;
import Extinction.vpn.PlayerLock;
import Extinction.vpn.VpnVerdict;
import arc.Core;
import arc.Settings;
import arc.mock.MockApplication;
import mindustry.Vars;
import mindustry.core.NetServer;
import mindustry.gen.Groups;
import mindustry.net.Net;

import java.io.File;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public final class PlayerLookupTest {
    // Invented accounts and an address from the documentation range.
    static final String ACCOUNT = uuid(0);
    static final String SECOND = uuid(1);
    static final String THIRD = uuid(2);
    static final String ADDRESS = "203.0.113.77";
    static final String CHAT = "a whole chat message that is stored nowhere";
    static final long NOW = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli();
    static final String NONE = "—";
    static final BlockingQueue<Runnable> delivered = new LinkedBlockingQueue<>();
    static int checks;
    static void require(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        Core.settings = new Settings();
        Core.app = new MockApplication() {
            @Override public void post(Runnable runnable) { delivered.add(runnable); }
        };
        Vars.net = new Net(null) {
            @Override public boolean server() { return true; }
            @Override public void send(Object packet, boolean reliable) { }
        };
        Groups.init();
        Vars.netServer = new NetServer();
        checkStored();
        checkAge();
        checkDate();
        checkSearch();
        checkInfo();
        checkHostile();
        checkBudget();
        checkMerged();
        checkWarnings();
        System.out.println("Player lookup checks passed: " + checks);
    }

    // What the three feeds hand in, stored in a real player database and read back.
    static void checkStored() throws Exception {
        // Mindustry knows the first account by name and has never seen the second.
        Vars.netServer.admins.getInfo(ACCOUNT).lastName = "[red]Target";
        PlayerDb db = new PlayerDb();
        db.start();
        ModerationHistory history = new ModerationHistory(db);
        require(found(history, ACCOUNT).isEmpty(), "a fresh database holds no history");

        long before = System.currentTimeMillis();
        history.record(ModerationHistory.MUTED, ACCOUNT, "Target", "Mod (Discord)", "spam");
        history.record(ModerationHistory.UNMUTED, ACCOUNT, "Target", "Console", "");
        history.recordLock(PlayerLock.Event.locked("Target", ACCOUNT, ADDRESS, null, 1));
        history.recordLock(PlayerLock.Event.lockedByHand("Target", ACCOUNT, ADDRESS, "the console", "why"));
        history.recordLock(PlayerLock.Event.freed("Target", ACCOUNT, ADDRESS, PlayerLock.AUTO_FREE_ACTOR));
        history.recordLock(PlayerLock.Event.freed("Target", ACCOUNT, ADDRESS, "Mod"));
        history.recordLock(PlayerLock.Event.joined("Target", ACCOUNT, ADDRESS, null, 2));
        history.recordBan(report(Bans.Report.Kind.BAN, List.of(ACCOUNT, SECOND),
                Bans.Origin.now("Mod (Discord)", Bans.Origin.HUB, "griefing"), null));
        history.recordBan(report(Bans.Report.Kind.WORD_FILTER, List.of(ACCOUNT),
                Bans.Origin.now(Bans.Origin.WORD_FILTER_ACTOR, Bans.Origin.HUB),
                WordFilter.Hit.of(WordFilter.Hit.Source.CHAT, "word", CHAT)));
        history.recordBan(report(Bans.Report.Kind.UNBAN, List.of(ACCOUNT),
                Bans.Origin.now(Bans.Origin.CONSOLE, Bans.Origin.HUB), null));
        history.recordBan(report(Bans.Report.Kind.IMPORT, List.of(ACCOUNT), null, null));
        long after = System.currentTimeMillis();

        List<Entry> entries = found(history, ACCOUNT);
        require(entries.size() == 9, "nine actions are stored; a later join and the import are not: " + entries.size());
        String[][] expected = {
                {"unbanned", "Console", "", "[red]Target"},
                {"banned", "Word filter", "\"word\" in chat", "[red]Target"},
                {"banned", "Mod (Discord)", "griefing", "[red]Target"},
                {"freed", "Mod", "", "Target"},
                {"freed", "VPN check", "joined without a VPN", "Target"},
                {"flagged", "Console", "why", "Target"},
                {"locked", "VPN check", "", "Target"},
                {"unmuted", "Console", "", "Target"},
                {"muted", "Mod (Discord)", "spam", "Target"},
        };
        for (int index = 0; index < expected.length; index++) {
            Entry entry = entries.get(index);
            require(entry.verb().equals(expected[index][0]) && entry.actor().equals(expected[index][1])
                    && entry.reason().equals(expected[index][2]) && entry.name().equals(expected[index][3]),
                    "entry " + index + ", newest first, is " + String.join(" | ", expected[index]) + ": " + entry);
            require(entry.uuid().equals(ACCOUNT) && entry.timeMillis() >= before && entry.timeMillis() <= after,
                    "entry " + index + " carries its account and the time it was recorded");
        }

        List<Entry> second = found(history, SECOND);
        require(second.size() == 1 && second.get(0).verb().equals("banned") && second.get(0).name().equals(SECOND)
                && second.get(0).actor().equals("Mod (Discord)") && second.get(0).reason().equals("griefing"),
                "the second account of the ban has its one entry, named by its UUID: " + second);

        // The gate's verdict in its own words, a name hit, a ban nobody signed, and a ban of an address alone.
        history.recordLock(PlayerLock.Event.locked("Third", THIRD, ADDRESS,
                new VpnVerdict(ADDRESS, Map.of("vpnapi", List.of("vpn")), "AS64500", "Example", "ZZ", 0L), 1));
        history.recordBan(report(Bans.Report.Kind.WORD_FILTER, List.of(THIRD),
                Bans.Origin.now(Bans.Origin.WORD_FILTER_ACTOR, Bans.Origin.HUB),
                WordFilter.Hit.of(WordFilter.Hit.Source.NAME, "word", "a name with the word")));
        history.recordBan(report(Bans.Report.Kind.BAN, List.of(THIRD), null, null));
        history.recordBan(report(Bans.Report.Kind.BAN, List.of(), Bans.Origin.now("Mod", Bans.Origin.HUB, "an address"), null));
        List<Entry> third = found(history, THIRD);
        require(third.size() == 3, "three actions on the third account; an address alone is no account: " + third);
        require(third.get(2).verb().equals("locked") && third.get(2).actor().equals("VPN check")
                && third.get(2).reason().equals("vpnapi: vpn"), "the gate's lock carries what the sources said");
        require(third.get(1).verb().equals("banned") && third.get(1).reason().equals("\"word\" in the name"),
                "a name hit says where the word stood");
        require(third.get(0).verb().equals("banned") && third.get(0).actor().equals("An admin") && third.get(0).reason().isEmpty()
                && third.get(0).name().equals(THIRD), "a ban nobody signed is an admin's, without a reason");

        for (List<Entry> stored : List.of(entries, second, third)) {
            for (Entry entry : stored) {
                String all = entry.uuid() + "\n" + entry.name() + "\n" + entry.verb() + "\n" + entry.actor() + "\n" + entry.reason();
                require(!all.contains(ADDRESS) && !all.contains(CHAT), "no entry holds an address or a chat message: " + entry);
            }
        }

        history.recordBan(null);
        history.recordLock(null);
        history.record(ModerationHistory.MUTED, " ", "Target", "Mod", "");
        history.record(ModerationHistory.MUTED, null, "Target", "Mod", "");
        history.record(" ", ACCOUNT, "Target", "Mod", "");
        history.record(null, ACCOUNT, "Target", "Mod", "");
        history.record(ModerationHistory.MUTED, THIRD, null, null, null);
        require(found(history, ACCOUNT).equals(entries), "nothing, no account and no verb record nothing");
        Entry bare = found(history, THIRD).get(0);
        require(bare.verb().equals("muted") && bare.name().isEmpty() && bare.actor().equals("An admin") && bare.reason().isEmpty(),
                "a missing name, actor and reason are stored as empty, an admin and empty");
        require(found(history, null).isEmpty() && found(history, " ").isEmpty(), "no UUID finds nothing");

        // A match server reads the hub's database and never writes it.
        PlayerDb reading = new PlayerDb();
        reading.useHubDatabase(new File("config/evict-players.db"));
        reading.start();
        ModerationHistory onMatchServer = new ModerationHistory(reading);
        onMatchServer.record(ModerationHistory.MUTED, ACCOUNT, "Target", "Mod", "from a match server");
        require(found(onMatchServer, ACCOUNT).equals(entries), "a match server reads the rows and adds none");
        require(found(history, ACCOUNT).equals(entries), "and the hub sees no new row either");

        checkAddressBans(history);
    }

    // A ban or unban of an address names every account ever seen there, banned or not: it writes a line only where
    // it changes the account's ban state as the history knows it. One by UUID always writes its line.
    static void checkAddressBans(ModerationHistory history) throws Exception {
        String a = uuid(30), b = uuid(31), c = uuid(32), d = uuid(33), e = uuid(34);
        Bans.Origin mod = Bans.Origin.now("Mod", Bans.Origin.HUB, "griefing");
        Bans.Origin console = Bans.Origin.now(Bans.Origin.CONSOLE, Bans.Origin.HUB);

        history.recordBan(report(Bans.Report.Kind.BAN, List.of(a), mod, null));
        history.recordBan(addressReport(Bans.Report.Kind.UNBAN, List.of(a, b), console));
        require(verbs(history, a).equals(List.of("unbanned", "banned")), "an address unban frees the banned account: " + verbs(history, a));
        require(verbs(history, b).isEmpty(), "and writes nothing for an account that was never banned: " + verbs(history, b));

        history.recordBan(report(Bans.Report.Kind.BAN, List.of(c), mod, null));
        history.recordBan(addressReport(Bans.Report.Kind.BAN, List.of(a, c, d), mod));
        require(verbs(history, a).equals(List.of("banned", "unbanned", "banned")), "an address ban bans the unbanned account again");
        require(verbs(history, c).equals(List.of("banned")), "writes no second line for an account banned already: " + verbs(history, c));
        require(verbs(history, d).equals(List.of("banned")), "and one for an account without a ban line");
        Entry byAddress = found(history, d).get(0);
        require(byAddress.actor().equals("Mod") && byAddress.reason().equals("griefing") && byAddress.name().equals(d)
                && !byAddress.toString().contains(ADDRESS), "an entry of an address ban is like any other, without the address: " + byAddress);

        history.recordBan(addressReport(Bans.Report.Kind.UNBAN, List.of(a, c, d), console));
        require(verbs(history, a).equals(List.of("unbanned", "banned", "unbanned", "banned"))
                && verbs(history, c).equals(List.of("unbanned", "banned")) && verbs(history, d).equals(List.of("unbanned", "banned")),
                "an address unban frees each of the three");
        history.recordBan(addressReport(Bans.Report.Kind.UNBAN, List.of(a, c, d), console));
        require(verbs(history, a).size() == 4 && verbs(history, c).size() == 2 && verbs(history, d).size() == 2,
                "the same address unban again adds nothing");

        history.recordBan(report(Bans.Report.Kind.UNBAN, List.of(e), console, null));
        require(verbs(history, e).equals(List.of("unbanned")), "an unban by UUID writes its line also without a ban line before it");
    }

    static List<String> verbs(ModerationHistory history, String uuid) throws Exception {
        return found(history, uuid).stream().map(Entry::verb).toList();
    }

    static void checkAge() {
        require(age("2026-07-14T12:00:00Z").equals("4 months, 26 days ago"), "months and days: " + age("2026-07-14T12:00:00Z"));
        require(age("2026-12-07T12:00:00Z").equals("3 days ago"), "three days");
        require(age("2026-12-09T12:00:00Z").equals("1 day ago"), "one day");
        require(age("2025-12-10T12:00:00Z").equals("1 year ago"), "exactly one year");
        require(age("2025-11-05T12:00:00Z").equals("1 year, 1 month ago"), "a year, a month and five days: the days are left out");
        require(age("2024-09-10T12:00:00Z").equals("2 years, 3 months ago"), "years and months");
        require(age("2026-11-10T12:00:00Z").equals("1 month ago"), "exactly one month");
        require(age("2026-09-09T12:00:00Z").equals("3 months, 1 day ago"), "months and one day");
        require(age("2026-12-09T13:00:00Z").equals("23 hours ago"), "23 hours");
        require(age("2026-12-10T11:00:00Z").equals("1 hour ago"), "one hour");
        require(age("2026-12-10T11:59:00Z").equals("1 minute ago"), "one minute");
        require(age("2026-12-10T11:15:30Z").equals("44 minutes ago"), "minutes are whole ones");
        require(age("2026-12-10T11:59:01Z").equals("just now"), "59 seconds");
        require(age("2026-12-10T12:00:00Z").equals("just now") && age("2026-12-11T12:00:00Z").equals("just now"),
                "now and a time after now");
    }

    static String age(String then) {
        return PlayerLookup.age(Instant.parse(then).toEpochMilli(), NOW);
    }

    static void checkDate() {
        require(PlayerLookup.date(Instant.parse("2026-12-10T01:47:00Z").toEpochMilli()).equals("10 December 2026 01:47"), "a date is UTC, day first");
        require(PlayerLookup.date(Instant.parse("2026-07-04T09:05:59Z").toEpochMilli()).equals("4 July 2026 09:05"),
                "a day below ten has no leading zero, an hour has");
    }

    static void checkSearch() {
        long first = Instant.parse("2026-07-14T12:00:00Z").toEpochMilli();
        long last = Instant.parse("2026-12-10T01:47:00Z").toEpochMilli();
        require(PlayerLookup.searchMessage("x", List.of(), uuid -> false).equals("No player matches 'x'."), "no match says so");
        require(PlayerLookup.searchMessage("**x**\n", List.of(), uuid -> false).equals("No player matches '\\*\\*x\\*\\*'."),
                "and the query is made safe");

        String row = "`" + ACCOUNT + "` Target | **admin** `10 December 2026 01:47` `14 July 2026 12:00`";
        String other = "`" + SECOND + "` Second | **player** `10 December 2026 01:47` `14 July 2026 12:00`";
        require(PlayerLookup.searchMessage("t", List.of(stored(ACCOUNT, "[red]Target", first, last)), ACCOUNT::equals).equals(row),
                "one stored player is one row, last seen before first seen: "
                        + PlayerLookup.searchMessage("t", List.of(stored(ACCOUNT, "[red]Target", first, last)), ACCOUNT::equals));
        require(PlayerLookup.searchMessage("t", List.of(stored(ACCOUNT, "Target", first, last), stored(SECOND, "Second", first, last)),
                ACCOUNT::equals).equals(row + "\n" + other), "an admin and a player, in the order they came");

        List<StoredPlayers.PlayerInfo> twelve = new ArrayList<>();
        for (int index = 0; index < 12; index++) twelve.add(stored(uuid(10 + index), "Player " + index, first, last));
        String[] lines = PlayerLookup.searchMessage("player", twelve, uuid -> false).split("\n");
        require(lines.length == 11 && lines[9].startsWith("`" + uuid(19) + "` Player 9 | ") && lines[10].equals("+ 2 more"),
                "twelve players are ten rows and + 2 more");
        require(PlayerLookup.searchMessage("player", twelve.subList(0, 10), uuid -> false).split("\n").length == 10
                && !PlayerLookup.searchMessage("player", twelve.subList(0, 10), uuid -> false).contains("more"), "ten players are ten rows");
        require(PlayerLookup.searchMessage("player", twelve, uuid -> false).length() <= DiscordFormat.MAX_MESSAGE, "within Discord's limit");

        String hostile = PlayerLookup.searchMessage("boss", List.of(stored(ACCOUNT, "**Boss**\n@everyone [x](http://y)", first, last)), uuid -> false);
        require(!hostile.contains("\n") && hostile.startsWith("`" + ACCOUNT + "` \\*\\*Boss\\*\\* @everyone [x]\\("),
                "a hostile name stays one line, escaped: " + hostile);
        require(!hostile.contains("]("), "and holds no masked link");
        String longest = PlayerLookup.searchMessage("x", List.of(stored(ACCOUNT, "`".repeat(60), first, last)), uuid -> false);
        require(longest.startsWith("`" + ACCOUNT + "` " + "\\`".repeat(24) + "… | **player** `"), "a name of backticks is cut and every one escaped");
    }

    static StoredPlayers.PlayerInfo stored(String uuid, String name, long firstSeen, long lastSeen) {
        return new StoredPlayers.PlayerInfo(uuid, name, List.of(name), firstSeen, lastSeen, 0L, 0, 0, 0, 0, 0, 0, 1000, 1000);
    }

    static PlayerLookup.Card card(String name, List<String> otherNames, boolean stored) {
        return new PlayerLookup.Card(ACCOUNT, name, otherNames, false, true, false, false, stored,
                stored ? Instant.parse("2026-07-14T12:00:00Z").toEpochMilli() : 0L,
                stored ? Instant.parse("2026-12-10T01:47:00Z").toEpochMilli() : 0L,
                stored ? 3_723_000L : 0L, stored ? 1042 : 0);
    }

    static void checkInfo() {
        String head = "## Player info"
                + "\n**UUID:** `" + ACCOUNT + "`"
                + "\n**Name:** `Target`"
                + "\n**Other names:** `Old One`, `Older`"
                + "\n**Rank:** player"
                + "\n**Banned:** yes"
                + "\n**Muted:** no"
                + "\n**Locked:** no"
                + "\n**Activity range:** `14 July 2026 12:00` to `10 December 2026 01:47`"
                + "\n**Time in game:** 1h 2m 3s"
                + "\n**Elo:** 1042"
                + "\n## History";
        List<Entry> two = List.of(
                new Entry(Instant.parse("2026-12-07T12:00:00Z").toEpochMilli(), ACCOUNT, "Target", "banned", "Mod (Discord)", "griefing"),
                new Entry(Instant.parse("2026-07-14T12:00:00Z").toEpochMilli(), ACCOUNT, "Target", "unmuted", "Console", ""));
        String message = PlayerLookup.infoMessage(card("Target", List.of("Old One", "Older"), true), two, NOW);
        require(message.equals(head
                + "\n- `Mod (Discord)` banned `Target` 3 days ago with the **reason:** griefing"
                + "\n- `Console` unmuted `Target` 4 months, 26 days ago"), "a stored player with two entries, character for character:\n" + message);
        require(PlayerLookup.infoMessage(card("Target", List.of("Old One", "Older"), true), List.of(), NOW)
                .equals(head + "\nNo moderation actions recorded."), "no entry says so");

        PlayerLookup.Card admin = new PlayerLookup.Card(ACCOUNT, "Target", List.of(), true, false, true, true, true, 0L, 0L, 0L, 1000);
        String state = PlayerLookup.infoMessage(admin, List.of(), NOW);
        require(state.contains("\n**Rank:** admin\n**Banned:** no\n**Muted:** yes\n**Locked:** yes\n"), "rank and state follow the card");
        require(state.contains("\n**Other names:** " + NONE + "\n"), "no other name is a dash");

        String unknown = PlayerLookup.infoMessage(card("", List.of(), false), List.of(), NOW);
        require(unknown.equals("## Player info"
                + "\n**UUID:** `" + ACCOUNT + "`"
                + "\n**Name:** " + NONE
                + "\n**Other names:** " + NONE
                + "\n**Rank:** player"
                + "\n**Banned:** yes"
                + "\n**Muted:** no"
                + "\n**Locked:** no"
                + "\n**Activity range:** " + NONE
                + "\n**Time in game:** " + NONE
                + "\n**Elo:** " + NONE
                + "\n## History"
                + "\nNo moderation actions recorded."), "an account without stored data has five dashes:\n" + unknown);
        require(PlayerLookup.infoMessage(card("Known", List.of(), false), List.of(), NOW).contains("\n**Name:** `Known`\n"),
                "and its name when Mindustry holds one");

        List<String> names = new ArrayList<>();
        for (int index = 1; index <= 13; index++) names.add("Name " + index);
        String many = PlayerLookup.infoMessage(card("Target", names, true), List.of(), NOW);
        require(many.contains("\n**Other names:** `Name 1`, `Name 2`, `Name 3`, `Name 4`, `Name 5`, `Name 6`, `Name 7`, `Name 8`, "
                + "`Name 9`, `Name 10` + 3 more\n"), "thirteen other names are ten and + 3 more");
        require(PlayerLookup.infoMessage(card("Target", names.subList(0, 10), true), List.of(), NOW)
                .contains("`Name 10`\n**Rank:**"), "ten other names are all shown");
    }

    // Nothing a player or an admin chose may add a line, bold text or a link, or end its code span.
    static void checkHostile() {
        String hostileName = "[red]**Bo`ss**\n``x";
        String span = "`**Bo'ss** ''x`";
        require(DiscordFormat.codeSpan(hostileName).equals(span), "a code span: colour out, one line, an apostrophe for a backtick: "
                + DiscordFormat.codeSpan(hostileName));
        require(DiscordFormat.codeSpan(null).equals("`(unnamed)`") && DiscordFormat.codeSpan(" \n ").equals("`(unnamed)`")
                && DiscordFormat.codeSpan("[red]").equals("`(unnamed)`"), "nothing to show is (unnamed)");
        require(DiscordFormat.codeSpan("n".repeat(60)).equals("`" + "n".repeat(48) + "…`"), "a code span is cut at 48 characters");
        require(DiscordFormat.playerName("**Boss**").equals("\\*\\*Boss\\*\\*") && DiscordFormat.playerName(null).equals("(unnamed)")
                && DiscordFormat.playerText(" ").equals("(empty)") && DiscordFormat.playerText("a\n`b`").equals("a \\`b\\`"),
                "playerName and playerText return what they returned");

        List<Entry> entries = List.of(new Entry(NOW - 3_600_000L, ACCOUNT, hostileName, "ban`ned**", "Mod `**x**`\n(Discord)",
                "[red]**bad**\n`base` @everyone"));
        String message = PlayerLookup.infoMessage(card(hostileName, List.of(hostileName, "plain"), true), entries, NOW);
        String[] lines = message.split("\n");
        require(lines.length == 13, "hostile text adds no line: " + lines.length);
        require(lines[2].equals("**Name:** " + span) && lines[3].equals("**Other names:** " + span + ", `plain`"),
                "the name and an old name are one code span each");
        require(lines[12].equals("- `Mod '**x**' (Discord)` ban\\`ned\\*\\* " + span
                + " 1 hour ago with the **reason:** \\*\\*bad\\*\\* \\`base\\` @everyone"), "the history line: " + lines[12]);
        require(!lines[2].contains("\\") && !lines[3].contains("\\") && !lines[12].substring(0, lines[12].indexOf(" ban")).contains("\\"),
                "no backslash inside a code span");
        for (String line : lines) {
            // An escaped backtick is text; what is left after the code spans are taken out may hold none.
            String outside = line.replace("\\`", "").replaceAll("`[^`]*`", "");
            require(!outside.contains("`"), "every code span is closed where it was opened: " + line);
        }
    }

    static void checkBudget() {
        List<Entry> entries = new ArrayList<>();
        for (int index = 0; index < 60; index++) {
            entries.add(new Entry(NOW - index * 86_400_000L, ACCOUNT, "Target", "banned", "Mod", "r".repeat(300)));
        }
        String message = PlayerLookup.infoMessage(card("Target", List.of("Old One"), true), entries, NOW);
        String[] lines = message.split("\n");
        long shown = Arrays.stream(lines).filter(line -> line.startsWith("- ")).count();
        String last = lines[lines.length - 1];
        require(message.length() <= DiscordFormat.MAX_MESSAGE, "60 long entries stay within Discord's limit: " + message.length());
        require(last.matches("\\+ \\d+ more") && shown >= 1, "the last line counts what is left out: " + last);
        require(shown + Long.parseLong(last.substring(2, last.length() - 5)) == 60, "shown and left out are all 60");
        require(lines[12].startsWith("- `Mod` banned `Target` just now"), "the newest entry comes first");
        String next = "- `Mod` banned `Target` " + PlayerLookup.age(NOW - shown * 86_400_000L, NOW) + " with the **reason:** " + "r".repeat(300);
        require(message.length() - last.length() + next.length() + 20 > DiscordFormat.MAX_MESSAGE, "and no further line would have fitted");

        String few = PlayerLookup.infoMessage(card("Target", List.of(), true), entries.subList(0, 3), NOW);
        require(few.split("\n").length == 15 && !few.contains("more"), "three entries are three lines and nothing is left out");
    }

    static void checkMerged() {
        long since = NOW - 10 * 86_400_000L;
        LockList.Entry gate = new LockList.Entry(ACCOUNT, "Target", ADDRESS, since, "vpnapi: vpn", "");
        LockList.Entry byHand = new LockList.Entry(ACCOUNT, "Target", ADDRESS, since, "locked by hand", "the console");
        Entry banned = new Entry(since, ACCOUNT, "Target", "banned", "Mod", "");
        Entry warned = new Entry(since, ACCOUNT, "Target", "warned", "Mod", "stop");
        Entry newer = new Entry(since + 5000L, ACCOUNT, "Target", "muted", "Mod", "");
        Entry older = new Entry(since - 5000L, ACCOUNT, "Target", "unmuted", "Mod", "");

        List<Entry> fromList = PlayerLookup.merged(List.of(), List.of(), gate);
        require(fromList.equals(List.of(new Entry(since, ACCOUNT, "Target", "locked", "VPN check", "vpnapi: vpn"))),
                "a lock the history does not hold is shown from the lock list: " + fromList);
        require(PlayerLookup.merged(List.of(), List.of(), byHand).equals(List.of(new Entry(since, ACCOUNT, "Target", "flagged", "Console", ""))),
                "a lock by hand is flagged by who set it, without a reason");
        require(PlayerLookup.merged(List.of(), List.of(), null).isEmpty(), "no lock, no line");

        for (String verb : List.of("locked", "flagged")) {
            for (long time : new long[]{since - 1000L, since, since + 60_000L}) {
                Entry recorded = new Entry(time, ACCOUNT, "Target", verb, "Mod", "");
                require(PlayerLookup.merged(List.of(recorded), List.of(), gate).equals(List.of(recorded)),
                        "a recorded " + verb + " entry from the lock's time means no second line: " + (time - since));
            }
            Entry before = new Entry(since - 1001L, ACCOUNT, "Target", verb, "Mod", "");
            require(PlayerLookup.merged(List.of(before), List.of(), gate).size() == 2,
                    "a recorded " + verb + " entry more than a second older is an earlier lock");
        }
        require(PlayerLookup.merged(List.of(banned), List.of(), gate).size() == 2, "another verb at that time is no lock entry");
        require(PlayerLookup.merged(List.of(), List.of(new Entry(since, ACCOUNT, "Target", "locked", "Mod", "")), gate).size() == 2,
                "only what was recorded counts, not a warning");

        List<Entry> all = PlayerLookup.merged(List.of(older, banned, newer), List.of(warned), gate);
        require(all.equals(List.of(newer, banned, warned, new Entry(since, ACCOUNT, "Target", "locked", "VPN check", "vpnapi: vpn"), older)),
                "warnings are in, newest first, and the same time keeps recorded, warned, lock: " + all);
    }

    // The warning list as the hub writes it, by hand: the history entries come from there, reason included.
    static void checkWarnings() throws Exception {
        String mine = UUID.randomUUID().toString();
        String theirs = UUID.randomUUID().toString();
        long time = Instant.parse("2026-10-18T22:15:30Z").toEpochMilli();
        Properties list = new Properties();
        list.setProperty("ids", mine + "," + theirs);
        warning(list, mine, ACCOUNT, "Target", "Mod One", "stop that", time);
        warning(list, theirs, SECOND, "Second", "Mod Two", "something else", time + 1000L);
        Files.createDirectories(Path.of("config"));
        try (Writer writer = Files.newBufferedWriter(Path.of("config", "evict-warnings.properties"))) {
            list.store(writer, null);
        }

        Warnings warnings = new Warnings(true, null, null);
        require(warnings.historyEntries(ACCOUNT).equals(List.of(new Entry(time, ACCOUNT, "Target", "warned", "Mod One", "stop that"))),
                "a warning comes back as a history entry with its actor, time and reason: " + warnings.historyEntries(ACCOUNT));
        require(warnings.historyEntries(THIRD).isEmpty() && warnings.historyEntries(null).isEmpty() && warnings.historyEntries(" ").isEmpty(),
                "another account's warning does not, and no UUID has none");
    }

    static void warning(Properties list, String id, String uuid, String name, String actor, String reason, long time) {
        list.setProperty(id + ".id", id);
        list.setProperty(id + ".uuid", uuid);
        list.setProperty(id + ".name", name);
        list.setProperty(id + ".actor", actor);
        list.setProperty(id + ".server", "hub");
        list.setProperty(id + ".reason", reason);
        list.setProperty(id + ".time", Long.toString(time));
        list.setProperty(id + ".accepted", "true");
    }

    static Bans.Report report(Bans.Report.Kind kind, List<String> uuids, Bans.Origin origin, WordFilter.Hit hit) {
        return new Bans.Report(kind, "Target", List.of("Target"), uuids, List.of(ADDRESS), origin, hit);
    }

    // A ban or unban of the address itself: the address is its seed label and stands in its list of addresses.
    static Bans.Report addressReport(Bans.Report.Kind kind, List<String> uuids, Bans.Origin origin) {
        return new Bans.Report(kind, ADDRESS, List.of("Target"), uuids, List.of(ADDRESS), origin, null);
    }

    // Everything recorded so far is written before the read runs: one thread, in the order queued.
    static List<Entry> found(ModerationHistory history, String uuid) throws Exception {
        List<List<Entry>> result = new ArrayList<>();
        history.find(uuid, result::add);
        Runnable callback = delivered.poll(10, TimeUnit.SECONDS);
        if (callback == null) throw new AssertionError("the database did not answer");
        callback.run();
        return result.get(0);
    }

    // 16 bytes as Mindustry writes a UUID.
    static String uuid(int value) {
        byte[] bytes = new byte[16];
        Arrays.fill(bytes, (byte) value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
