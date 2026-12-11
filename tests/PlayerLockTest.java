// Exercises the lock list's file, a lock set by hand on the hub, the gate around it, and a match server following the list.
package Extinction.vpn;

import Extinction.bans.Bans;

import arc.Core;
import arc.Settings;
import mindustry.Vars;
import mindustry.core.NetServer;
import mindustry.gen.Groups;
import mindustry.gen.MenuCallPacket;
import mindustry.gen.Player;
import mindustry.net.Net;
import mindustry.net.NetConnection;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PlayerLockTest {
    static int checks;
    static void require(boolean condition, String message) { checks++; if (!condition) throw new AssertionError(message); }

    // The hub run leaves these two in the list; the worker run, two folders below, reads them back.
    static final String GATE = uuid(1);
    static final String HAND = uuid(2);

    static final String OLD_LOCKED = uuid(3);
    static final String OLD_VERIFIED = uuid(4);
    static final String NEVER = uuid(5);
    static final String NO_JOIN = uuid(6);
    static final String OFFLINE = uuid(7);
    static final String BLANK = uuid(8);
    static final String NOBODY = uuid(9);
    static final String ONLINE = uuid(10);
    static final String REASONED = uuid(11);
    static final String NO_REASON = uuid(12);

    static final String HEADER = "# Evict lock list - written by the hub, read by the match servers. Do not edit by hand.";
    static final String OLD_LOCKED_LINE = "locked\t" + OLD_LOCKED + "\t1700000000000\t203.0.113.7\tvpnapi: vpn / ip-api: proxy\t[red]Old Name";
    static final String OLD_VERIFIED_LINE = "verified\t" + OLD_VERIFIED + "\t1700000001000\tFreed One";

    static final String HUB_LINE = "Accounts are locked on the hub - use /flag there, or Discord's /flag.";

    // No appeal link is set here, so every notice ends in this.
    static final String HOW = "[accent]To get freed, ask an admin on the server.[]";
    static final String GATE_CHAT = "[scarlet]Your account is locked.[] [lightgray]It is new and joined through a VPN or proxy. "
            + "You can watch and use /s, but not build or chat until an admin frees it.[] " + HOW;
    static final String GATE_DIALOG = "[scarlet]Your account is locked.[]\n\n[lightgray]It is new and joined through a VPN or proxy - "
            + "which is how banned players come back, so a new account on one is checked by a person first.\n\n"
            + "Until an admin frees it you can look around, read the chat and use [white]/s[lightgray] to watch matches, "
            + "but not build, chat or use other commands.[]\n\n" + HOW;
    static final String HAND_CHAT = "[scarlet]Your account is locked.[] [lightgray]There was a problem with the VPN check, "
            + "so an admin has to free it once. You can watch and use /s, but not build or chat until then.[] " + HOW;
    static final String HAND_DIALOG = "[scarlet]Your account is locked.[]\n\n[lightgray]There was a problem with the VPN check, "
            + "so an admin has to free your account once.\n\nUntil then you can look around, read the chat and use "
            + "[white]/s[lightgray] to watch matches, but not build, chat or use other commands.[]\n\n" + HOW;

    public static void main(String[] args) throws Exception {
        Core.settings = new Settings();
        Vars.net = new Net(null) {
            @Override public boolean server() { return true; }
            @Override public void send(Object packet, boolean reliable) { }
        };
        Groups.init();
        Vars.netServer = new NetServer();
        String role = args.length == 1 ? args[0] : "";
        switch (role) {
            case "hub" -> hub();
            case "worker" -> worker();
            default -> throw new IllegalArgumentException("Give the role: hub or worker.");
        }
        System.out.println("Player lock checks passed (" + role + "): " + checks);
    }

    static void hub() throws Exception {
        checkFile();
        List<PlayerLock.Event> events = new ArrayList<>();
        List<Player> parked = new ArrayList<>();
        List<Player> released = new ArrayList<>();
        PlayerLock[] holder = new PlayerLock[1];
        PlayerLock lock = holder[0] = new PlayerLock(true, () -> "", player -> {
            // The order in lockByHand: entry, ban log, park, and only then the notice.
            require(holder[0].isLockedByHand(player.uuid()) && !events.isEmpty()
                    && events.get(events.size() - 1).uuid().equals(player.uuid()), "the entry and the ban log come before the park");
            require(!player.name.startsWith(PlayerLock.NAME_PREFIX) && ((TestPlayer) player).messages.isEmpty(),
                    "a player is parked before the notice and the padlock");
            parked.add(player);
        }, released::add, events::add);
        lock.install();
        require(lock.lockedCount() == 1 && lock.verifiedCount() == 1, "the hub starts from the 1.16.0 file");
        require(lock.isLocked(OLD_LOCKED) && !lock.isLockedByHand(OLD_LOCKED) && lock.isVerified(OLD_VERIFIED), "its lock is the gate's");
        checkLockByHand(lock, events, parked);
        checkOnlineTarget(lock, events, parked);
        checkFree(lock, events, released);
        checkGate(lock, events);
        checkReason(lock, events);

        // A restart reads every kind back, and the worker run finds one lock of each kind.
        PlayerLock restarted = new PlayerLock(true, () -> "", null, null, null);
        restarted.install();
        require(restarted.isLocked(GATE) && !restarted.isLockedByHand(GATE), "the gate's lock is the gate's after a restart");
        require(restarted.isLockedByHand(HAND) && restarted.isLockedByHand(BLANK) && restarted.isLockedByHand(OLD_VERIFIED),
                "a lock set by hand is one after a restart, the blank actor's too");
    }

    // The file: a 1.16.0 one reads and writes back as it was; a lock set by hand has a seventh field.
    static void checkFile() throws Exception {
        Path file = LockList.HUB_FILE.toPath();
        Files.createDirectories(file.toAbsolutePath().getParent());
        writeOldFile(file);
        LockList.Snapshot old = LockList.read(LockList.HUB_FILE);
        require(old.locked().size() == 1 && old.verified().size() == 1, "a 1.16.0 file reads one lock and one verified account");
        LockList.Entry entry = old.locked().get(OLD_LOCKED);
        require(entry.uuid().equals(OLD_LOCKED) && entry.name().equals("[red]Old Name") && entry.ip().equals("203.0.113.7")
                && entry.sinceMillis() == 1700000000000L && entry.reason().equals("vpnapi: vpn / ip-api: proxy"),
                "a 1.16.0 lock reads with the same values");
        require(entry.by().isEmpty() && !entry.byHand(), "a 1.16.0 lock is not one set by hand");
        LockList.Verified verified = old.verified().get(OLD_VERIFIED);
        require(verified.uuid().equals(OLD_VERIFIED) && verified.name().equals("Freed One") && verified.sinceMillis() == 1700000001000L,
                "a 1.16.0 verified account reads with the same values");
        LockList.write(LockList.HUB_FILE, old.locked().values(), old.verified().values());
        require(Files.readAllLines(file, StandardCharsets.UTF_8).size() == 3
                && lines(file).equals(Set.of(HEADER, OLD_LOCKED_LINE, OLD_VERIFIED_LINE)), "written back, the lines are the same");

        LockList.Entry byHand = new LockList.Entry(HAND, "Hand Name", "198.51.100.9", 1700000002000L, "flagged by Mod", "Mod");
        LockList.write(LockList.HUB_FILE, List.of(entry, byHand), old.verified().values());
        String handLine = "locked\t" + HAND + "\t1700000002000\t198.51.100.9\tflagged by Mod\tHand Name\tMod";
        require(handLine.split("\t", -1).length == 7 && lines(file).equals(Set.of(HEADER, OLD_LOCKED_LINE, handLine, OLD_VERIFIED_LINE)),
                "a lock set by hand has seven fields, the first six where they were, beside an unchanged gate line");
        LockList.Snapshot both = LockList.read(LockList.HUB_FILE);
        LockList.Entry read = both.locked().get(HAND);
        require(read.byHand() && read.by().equals("Mod") && read.name().equals("Hand Name") && read.ip().equals("198.51.100.9")
                && read.sinceMillis() == 1700000002000L && read.reason().equals("flagged by Mod"), "it reads back as set by hand");
        require(!both.locked().get(OLD_LOCKED).byHand() && both.verified().containsKey(OLD_VERIFIED), "the lines beside it read as before");
        writeOldFile(file);
    }

    static void checkLockByHand(PlayerLock lock, List<PlayerLock.Event> events, List<Player> parked) throws Exception {
        Path file = LockList.HUB_FILE.toPath();
        Set<String> before = lines(file);
        refused(lock.lockByHand(null, "Mod"), "Give the account's UUID.");
        refused(lock.lockByHand("  ", "Mod"), "Give the account's UUID.");
        refused(lock.lockByHand("SomeName", "Mod"), "A valid player UUID is required.");
        refused(lock.lockByHand("AAAAAAAAAAAAAAAAAAAAAA", "Mod"), "A valid player UUID is required.");
        refused(lock.lockByHand(NEVER, "Mod"), NEVER + " has never joined this server.");
        Vars.netServer.admins.getInfo(NO_JOIN);
        refused(lock.lockByHand(NO_JOIN, "Mod"), NO_JOIN + " has never joined this server.");
        refused(lock.lockByHand(OLD_LOCKED, "Mod"), "Old Name (" + OLD_LOCKED + ") is already locked.");
        require(events.isEmpty() && lock.lockedCount() == 1 && lock.verifiedCount() == 1 && lines(file).equals(before),
                "a refused lock changes nothing");

        // An account that is offline, known to the server through its join.
        Vars.netServer.admins.updatePlayerJoined(OFFLINE, "198.51.100.10", "[gold]Off Line");
        PlayerLock.LockResult result = lock.lockByHand(OFFLINE, "Mod");
        require(result.locked() && result.line().equals("Off Line (" + OFFLINE + ") was locked."), "an offline account is locked");
        require(lock.isLocked(OFFLINE) && lock.isLockedByHand(OFFLINE) && parked.isEmpty(), "it is locked by hand, and nobody is parked");
        require(events.size() == 1, "one entry for the ban log");
        PlayerLock.Event event = events.get(0);
        require(event.kind() == PlayerLock.Event.Kind.LOCKED_BY_HAND && event.name().equals("[gold]Off Line")
                && event.uuid().equals(OFFLINE) && event.ip().equals("198.51.100.10") && event.actor().equals("Mod")
                && event.verdict() == null && event.joins() == 0, "it carries the name, the address and the actor");
        LockList.Entry stored = LockList.read(LockList.HUB_FILE).locked().get(OFFLINE);
        require(stored.byHand() && stored.by().equals("Mod") && stored.reason().equals("flagged by Mod")
                && stored.name().equals("[gold]Off Line") && stored.ip().equals("198.51.100.10"), "and is in the file as set by hand");
        require(lines(file).contains(OLD_LOCKED_LINE), "the gate's line beside it is written back unchanged");
        refused(lock.lockByHand(OFFLINE, "Mod"), "Off Line (" + OFFLINE + ") is already locked.");

        // A verified account is taken all the same, and is verified no longer.
        Vars.netServer.admins.updatePlayerJoined(OLD_VERIFIED, "198.51.100.20", "Freed One");
        require(lock.lockByHand(OLD_VERIFIED, Bans.Origin.CONSOLE).locked() && lock.isLockedByHand(OLD_VERIFIED), "a verified account is locked");
        require(!lock.isVerified(OLD_VERIFIED) && lock.verifiedCount() == 0
                && LockList.read(LockList.HUB_FILE).verified().isEmpty(), "its verified entry is removed");
        require(events.size() == 2 && events.get(1).actor().equals(Bans.Origin.CONSOLE), "the console is named as the actor");

        // A blank actor - control characters and wide spaces count - must not turn the entry into the gate's.
        Vars.netServer.admins.updatePlayerJoined(BLANK, "198.51.100.30", "Blank Actor");
        require(lock.lockByHand(BLANK, "\u3000\u0001 ").locked(), "a blank actor still locks");
        require(lock.isLockedByHand(BLANK), "and is set by hand at once, before any restart");
        LockList.Entry blank = LockList.read(LockList.HUB_FILE).locked().get(BLANK);
        require(blank.byHand() && blank.by().equals("an admin") && blank.reason().equals("flagged by an admin"),
                "a blank actor reads back as set by hand");
        Vars.netServer.admins.updatePlayerJoined(NOBODY, "198.51.100.31", "No Actor");
        require(lock.lockByHand(NOBODY, null).locked() && LockList.read(LockList.HUB_FILE).locked().get(NOBODY).byHand(),
                "no actor at all reads back as set by hand too");
        require(events.get(2).actor().equals("an admin") && events.get(3).actor().equals("an admin"), "the ban log names an admin then");
    }

    static void checkOnlineTarget(PlayerLock lock, List<PlayerLock.Event> events, List<Player> parked) {
        // The last recorded address differs from the connection's, to tell which one is kept.
        Vars.netServer.admins.updatePlayerJoined(ONLINE, "198.51.100.40", "[pink]On Line");
        TestPlayer online = new TestPlayer(ONLINE, "[pink]On Line", "203.0.113.50");
        int before = events.size();
        PlayerLock.LockResult result = lock.lockByHand(ONLINE, "Mod");
        require(result.locked() && result.line().equals("On Line (" + ONLINE + ") was locked."), "an online account is locked");
        require(parked.equals(List.of(online)), "the online player is parked, once");
        require(online.name.equals(PlayerLock.NAME_PREFIX + "[pink]On Line"), "the padlock is on the name");
        require(events.size() == before + 1 && events.get(before).ip().equals("203.0.113.50"), "the entry carries the connection's address");
        require(online.messages.equals(List.of(HAND_CHAT)) && online.menu != null && online.menu.message.equals(HAND_DIALOG),
                "the chat line and the dialog are the ones for a lock set by hand, word for word");
        for (String text : List.of(online.messages.get(0), online.menu.message)) {
            require(text.contains("There was a problem with the VPN check"), "the notice names a problem with the VPN check");
            require(!text.contains("joined through a VPN or proxy") && !text.contains("locked it"),
                    "it says neither that the account joined through a VPN nor that an admin locked it");
        }
        lock.remind(online);
        require(online.messages.size() == 2 && online.messages.get(1).equals(HAND_CHAT), "the reminder is the same line");

        // The gate's texts are as they were.
        TestPlayer gateLocked = new TestPlayer(OLD_LOCKED, "[red]Old Name", "203.0.113.7");
        lock.remind(gateLocked);
        require(gateLocked.messages.equals(List.of(GATE_CHAT)) && GATE_CHAT.contains("joined through a VPN or proxy"),
                "a gate-locked player's reminder still says it joined through a VPN or proxy");
        lock.handlePlayerJoin(gateLocked);
        require(gateLocked.menu != null && gateLocked.menu.message.equals(GATE_DIALOG) && gateLocked.messages.get(1).equals(GATE_CHAT),
                "and its join notice is the gate's, word for word");
    }

    static void checkFree(PlayerLock lock, List<PlayerLock.Event> events, List<Player> released) {
        int before = events.size();
        PlayerLock.FreeResult automatic = lock.free(OFFLINE, PlayerLock.AUTO_FREE_ACTOR, false);
        require(!automatic.freed() && automatic.line().equals("Off Line (" + OFFLINE + ") was locked by an admin - only an admin frees it."),
                "the automatic free refuses a lock set by hand");
        require(lock.isLockedByHand(OFFLINE) && events.size() == before
                && LockList.read(LockList.HUB_FILE).locked().get(OFFLINE).byHand(), "and leaves it as it is");
        PlayerLock.FreeResult gate = lock.free(OLD_LOCKED, PlayerLock.AUTO_FREE_ACTOR, false);
        require(gate.freed() && !lock.isLocked(OLD_LOCKED) && !lock.isVerified(OLD_LOCKED), "the automatic free still frees a gate lock, unverified");
        require(released.size() == 1 && !released.get(0).name.startsWith(PlayerLock.NAME_PREFIX), "the freed player who is online is onboarded");
        PlayerLock.FreeResult admin = lock.free(OFFLINE, "Mod");
        require(admin.freed() && admin.line().equals("Off Line (" + OFFLINE + ") was freed."), "an admin's free lifts a lock set by hand");
        require(!lock.isLocked(OFFLINE) && lock.isVerified(OFFLINE), "and verifies the account");
        require(events.size() == before + 2 && events.get(before + 1).kind() == PlayerLock.Event.Kind.FREED
                && events.get(before + 1).actor().equals("Mod"), "the free is written up as an admin's");
    }

    // A LockGate over a scan that was never started: every verdict is "nothing learned".
    static void checkGate(PlayerLock lock, List<PlayerLock.Event> events) {
        VpnScan scan = new VpnScan(hit -> { }, verdict -> { }, () -> false, (uuid, callback) -> { });
        List<Player> parked = new ArrayList<>();
        List<Player> onboarded = new ArrayList<>();
        LockGate gate = new LockGate(lock, scan, parked::add, onboarded::add);
        lock.lock(GATE, "Gate Name", "203.0.113.60", null, 1);
        Vars.netServer.admins.updatePlayerJoined(HAND, "203.0.113.61", "Hand Name");
        require(lock.lockByHand(HAND, "Mod").locked(), "an account is locked by hand for the gate");

        int before = events.size();
        TestPlayer gateLocked = new TestPlayer(GATE, "Gate Name", "203.0.113.60");
        require(!gate.handlePlayerJoin(gateLocked) && parked.equals(List.of(gateLocked)), "the gate takes a gate-locked join and parks it");
        require(events.size() == before + 1 && events.get(before).kind() == PlayerLock.Event.Kind.JOINED
                && events.get(before).uuid().equals(GATE), "a gate-locked join is written up once");
        require(gateLocked.messages.equals(List.of(GATE_CHAT)), "and told the gate's text");

        TestPlayer handLocked = new TestPlayer(HAND, "Hand Name", "203.0.113.61");
        require(!gate.handlePlayerJoin(handLocked) && parked.equals(List.of(gateLocked, handLocked)),
                "the gate takes a hand-locked join and parks it");
        require(events.size() == before + 1, "a hand-locked join is not written up");
        require(lock.isLockedByHand(HAND) && handLocked.messages.equals(List.of(HAND_CHAT))
                && handLocked.name.startsWith(PlayerLock.NAME_PREFIX), "it stays locked and is told the text for a lock set by hand");
        require(onboarded.isEmpty(), "neither join is onboarded");
    }

    // A reason, which only Discord gives, goes into the event for the ban log and nowhere else.
    static void checkReason(PlayerLock lock, List<PlayerLock.Event> events) throws Exception {
        Path file = LockList.HUB_FILE.toPath();
        int before = events.size();
        Vars.netServer.admins.updatePlayerJoined(REASONED, "198.51.100.50", "With Reason");
        PlayerLock.LockResult result = lock.lockByHand(REASONED, "Mod", "  griefing  ");
        require(result.locked() && result.line().equals("With Reason (" + REASONED + ") was locked."), "a lock with a reason answers like one without");
        require(events.size() == before + 1 && events.get(before).kind() == PlayerLock.Event.Kind.LOCKED_BY_HAND
                && events.get(before).reason().equals("griefing"), "its event carries the reason, trimmed");
        LockList.Entry stored = LockList.read(LockList.HUB_FILE).locked().get(REASONED);
        String line = "locked\t" + REASONED + "\t" + stored.sinceMillis() + "\t198.51.100.50\tflagged by Mod\tWith Reason\tMod";
        require(line.split("\t", -1).length == 7 && lines(file).contains(line),
                "its line in the list is the one without a reason: seven fields, flagged by Mod");
        for (String written : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            require(!written.contains("griefing"), "the reason is not written to the list");
        }

        Vars.netServer.admins.updatePlayerJoined(NO_REASON, "198.51.100.51", "No Reason");
        require(lock.lockByHand(NO_REASON, "Mod", null).locked() && events.get(before + 1).reason().isEmpty(),
                "no reason at all is an empty one");

        // Every other event of this run was made without a reason: the two-argument lock, the gate's lock and join, the frees.
        Set<PlayerLock.Event.Kind> kinds = EnumSet.noneOf(PlayerLock.Event.Kind.class);
        for (int index = 0; index < before; index++) {
            kinds.add(events.get(index).kind());
            require(events.get(index).reason().isEmpty(), "an event made without a reason carries an empty one: " + events.get(index).kind());
        }
        require(kinds.equals(EnumSet.allOf(PlayerLock.Event.Kind.class)), "and every kind of event was among them");
    }

    // Run two folders below the hub's, as on the server: the list is the one the hub run left.
    static void worker() throws Exception {
        Path hubFile = LockList.WORKER_VIEW_FILE.toPath();
        require(Files.exists(hubFile), "the hub's list lies two folders up");
        byte[] before = Files.readAllBytes(hubFile);
        PlayerLock lock = new PlayerLock(false, () -> "", null, null, null);
        lock.install();
        int locked = lock.lockedCount();
        require(lock.isLocked(GATE) && lock.isLocked(HAND), "both accounts are locked on a match server");
        require(!lock.isLockedByHand(GATE) && lock.isLockedByHand(HAND), "and each lock is of its kind");

        PlayerLock.LockResult result = lock.lockByHand(NEVER, "Mod");
        require(!result.locked() && result.line().equals(HUB_LINE), "a match server locks nobody and says where to go");
        require(!lock.lockByHand(GATE, "Mod").locked() && !lock.isLockedByHand(GATE), "not an account on the list either");
        require(lock.lockedCount() == locked && Arrays.equals(before, Files.readAllBytes(hubFile))
                && !LockList.HUB_FILE.exists(), "and changes nothing: not its list, not the hub's file, no file of its own");

        // Two players who were on the match server before it read the lock: no join ran for them.
        TestPlayer gateLocked = new TestPlayer(GATE, "Gate Name", "203.0.113.60");
        TestPlayer handLocked = new TestPlayer(HAND, "Hand Name", "203.0.113.61");
        for (int tick = 0; tick < 59; tick++) lock.update();
        require(gateLocked.name.equals("Gate Name") && handLocked.name.equals("Hand Name") && handLocked.messages.isEmpty(),
                "before the status refresh nothing has happened");
        lock.update();
        require(handLocked.name.equals(PlayerLock.NAME_PREFIX + "Hand Name") && handLocked.messages.equals(List.of(HAND_CHAT))
                && handLocked.menu != null && handLocked.menu.message.equals(HAND_DIALOG),
                "after 60 updates a hand-locked player has the padlock, the chat line and the dialog");
        require(gateLocked.name.equals(PlayerLock.NAME_PREFIX + "Gate Name") && gateLocked.messages.isEmpty() && gateLocked.menu == null,
                "a gate-locked one has the padlock and no message");
        for (int tick = 0; tick < 120; tick++) lock.update();
        require(handLocked.messages.size() == 1 && gateLocked.messages.isEmpty(), "the lock set by hand is announced once");

        lock.remind(gateLocked);
        lock.remind(handLocked);
        require(gateLocked.messages.equals(List.of(GATE_CHAT)) && handLocked.messages.equals(List.of(HAND_CHAT, HAND_CHAT))
                && !GATE_CHAT.equals(HAND_CHAT), "the reminders differ by the kind of lock");
    }

    static void refused(PlayerLock.LockResult result, String line) {
        require(!result.locked() && result.line().equals(line), "refused with: " + line + " - got: " + result.line());
    }

    static void writeOldFile(Path file) throws Exception {
        Files.write(file, List.of(HEADER, OLD_LOCKED_LINE, OLD_VERIFIED_LINE), StandardCharsets.UTF_8);
    }

    // Line order within a group is not kept across a read, so files are compared as sets of lines.
    static Set<String> lines(Path file) throws Exception {
        return new HashSet<>(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    // A player UUID as the server holds it: 16 bytes in Base64.
    static String uuid(int number) {
        byte[] bytes = new byte[16];
        Arrays.fill(bytes, (byte) number);
        return Base64.getEncoder().encodeToString(bytes);
    }

    static final class TestPlayer extends Player {
        final List<String> messages = new ArrayList<>();
        MenuCallPacket menu;
        TestPlayer(String uuid, String nickname, String address) {
            name = nickname;
            con = new NetConnection(address) {
                @Override public void send(Object packet, boolean reliable) { if (packet instanceof MenuCallPacket sent) menu = sent; }
                @Override public void close() { }
            };
            con.player = this;
            con.uuid = uuid;
            add();
        }
        @Override public void sendMessage(String message) { messages.add(message); }
    }
}
