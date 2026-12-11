// Checks Discord mute commands, permission gates, main-thread dispatch and safe moderation log payloads without networking.
package Extinction.discord;

import Extinction.Config;
import Extinction.bans.Bans;
import Extinction.bans.RemoteBan;
import Extinction.matches.MatchAdmins;
import Extinction.moderation.Mutes;
import Extinction.vpn.PlayerLock;

import arc.Core;
import arc.Settings;
import arc.mock.MockApplication;
import arc.util.Log;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.core.NetServer;
import mindustry.gen.Groups;
import mindustry.net.Net;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

public final class ModerationDiscordTest {
    static int checks;
    static void require(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        checkDefinitions();
        checkDispatch();
        checkLog();
        checkChannel();
        checkMatchAdminReports();
        checkBanTarget();
        System.out.println("Discord moderation checks passed: " + checks);
    }

    // The refusal comes before anything touches the server, so no server is needed here.
    static void checkBanTarget() {
        RemoteBan remote = new RemoteBan(null);
        for (String target : List.of("SomeName", "Mr.X", "name:with:colons", "AAAAAAAAAAAAAAAAAAAAAA", "AAAAAAAAAAA=")) {
            require(remote.ban(target, "Mod", "reason").startsWith("A valid player UUID"), "/ban refuses " + target);
        }
        for (String target : List.of("AAAAAAAAAAAAAAAAAAAAAA==", "1.2.3.4", "2001:db8::1")) {
            require(!remote.ban(target, "Mod", "reason").startsWith("A valid player UUID"), "/ban takes " + target);
        }
    }

    static void checkDefinitions() throws Exception {
        Method definitions = DiscordApi.class.getDeclaredMethod("definitions");
        definitions.setAccessible(true);
        Jval commands = Jval.read((String) definitions.invoke(null));
        Set<String> names = new HashSet<>();
        for (Jval command : commands.asArray()) {
            String name = command.getString("name");
            names.add(name);
            for (Jval option : command.get("options").asArray()) {
                require(option.getString("description").length() <= 100,
                        name + ": Discord takes 100 characters for the description of " + option.getString("name"));
            }
            require(command.getString("description").length() <= 100, name + ": Discord takes 100 characters for a command's description");
            if (name.equals("approve")) {
                require(command.getString("default_member_permissions").equals("8"), "approve is hidden behind Administrator");
                require(!command.getBool("dm_permission", true), "approve is guild-only");
                Jval approveOptions = command.get("options");
                require(approveOptions.asArray().size == 1, "approve takes only the code");
                Jval code = approveOptions.asArray().first();
                require(code.getString("name").equals("code") && code.getInt("type", -1) == 3
                        && code.getBool("required", false), "approve requires a string code");
                require(code.getString("description").equals("The code from the match's chat or kick screen."),
                        "the code option says where the code is, and nothing of the word add");
                require(code.getString("description").length() <= 100, "Discord takes 100 characters for an option's description");
                continue;
            }
            if (name.equals("help")) {
                require(command.getString("default_member_permissions").equals("4") && !command.getBool("dm_permission", true),
                        "help has the staff gate and is guild-only");
                require(command.get("options").isArray() && command.get("options").asArray().size == 0, "help takes no option");
                continue;
            }
            if (name.equals("search")) {
                require(command.getString("default_member_permissions").equals("4") && !command.getBool("dm_permission", true),
                        "search has the staff gate and is guild-only");
                Jval searchOptions = command.get("options");
                require(searchOptions.asArray().size == 1, "search takes only the name");
                Jval searched = searchOptions.asArray().first();
                require(searched.getString("name").equals("name") && searched.getInt("type", -1) == 3
                        && searched.getBool("required", false), "search requires a string name");
                continue;
            }
            require(command.getString("default_member_permissions").equals("4")
                    && command.get("options").asArray().first().getString("name").equals("target"),
                    name + " keeps its staff gate and its target option");
            if (name.equals("info")) {
                require(!command.getBool("dm_permission", true), "info is guild-only");
                Jval infoOptions = command.get("options");
                Jval account = infoOptions.asArray().first();
                require(infoOptions.asArray().size == 1 && account.getInt("type", -1) == 3 && account.getBool("required", false),
                        "info requires one string target");
                require(account.getString("description").contains("UUID"), "info asks for a UUID rather than a name");
            }
            if (name.equals("ban")) {
                Jval banOptions = command.get("options");
                require(banOptions.asArray().size == 2 && banOptions.asArray().get(1).getString("name").equals("reason")
                        && banOptions.asArray().get(1).getBool("required", false), "ban's second option is its reason, and it is required");
            }
            if (!Set.of("flag", "mute", "unmute").contains(name)) continue;
            require(command.getString("default_member_permissions").equals("4"), name + " has staff visibility gate");
            require(!command.getBool("dm_permission", true), name + " is guild-only");
            Jval options = command.get("options");
            boolean reasoned = !name.equals("unmute");
            require(options.asArray().size == (reasoned ? 2 : 1), name + (reasoned ? " takes the target and a reason" : " takes only the target"));
            Jval target = options.asArray().first();
            require(target.getString("name").equals("target") && target.getInt("type", -1) == 3
                    && target.getBool("required", false), name + " requires a string target");
            require(target.getString("description").contains("UUID"), name + " asks for UUID rather than a name");
            if (!reasoned) continue;
            Jval reason = options.asArray().get(1);
            require(reason.getString("name").equals("reason") && reason.getInt("type", -1) == 3
                    && reason.has("required") && !reason.getBool("required", true), name + " takes a reason that may stay empty");
            require(reason.getInt("max_length", -1) == 200
                    && reason.getString("description").equals("Why - it goes into the ban log. May stay empty."),
                    name + "'s reason is cut at 200 characters and says that it may stay empty");
        }
        require(names.equals(Set.of("ban", "unban", "free", "flag", "mute", "unmute", "approve", "help", "search", "info")),
                "old and new Discord commands coexist");
    }

    static void checkDispatch() throws Exception {
        // No ban-log channel is known: no channel rule, and every acknowledgement is for the caller alone.
        Config.discordBanLogChannel = "";
        boolean[] onMain = {false};
        int[] posts = {0};
        Core.app = new MockApplication() {
            @Override public void post(Runnable action) {
                posts[0]++;
                onMain[0] = true;
                try { action.run(); } finally { onMain[0] = false; }
            }
        };
        List<String> calls = new ArrayList<>();
        List<String> flags = new ArrayList<>();
        DiscordCommands discord = new DiscordCommands(
                (target, actor, reason) -> { throw new AssertionError("mute dispatched as ban"); },
                (target, actor) -> { throw new AssertionError("mute dispatched as unban"); },
                (target, actor) -> { throw new AssertionError("mute dispatched as free"); },
                (target, actor, reason) -> {
                    require(onMain[0], "flag callback runs on game thread");
                    flags.add("flag:" + target + ":" + actor);
                    return "Target (player-uuid) was locked.";
                },
                (target, actor, reason) -> {
                    require(onMain[0], "mute callback runs on game thread");
                    calls.add("mute:" + target + ":" + actor);
                    return "Muted **Target** [x](http://y) @everyone.";
                },
                (target, actor) -> {
                    require(onMain[0], "unmute callback runs on game thread");
                    calls.add("unmute:" + target + ":" + actor);
                    return "Unmuted Target.";
                },
                (argument, answer) -> { throw new AssertionError("dispatched as search"); },
                (argument, answer) -> { throw new AssertionError("dispatched as info"); });
        DiscordApi api = (DiscordApi) field(discord, "api");
        FakeHttp http = new FakeHttp();
        set(api, "client", http);
        set(api, "applicationId", "application");
        Config.discordCommandGuild = "guild";
        Config.discordCommandRole = "staff";
        run(discord, interaction("mute", "guild", "staff", false));
        run(discord, interaction("unmute", "guild", "staff", false));
        require(calls.equals(List.of("mute:player-uuid:Mod **Name** (Discord)",
                "unmute:player-uuid:Mod **Name** (Discord)")), "distinct actions preserve UUID and moderator attribution");
        require(posts[0] == 2, "permitted actions post to main thread once");
        require(http.bodies.size() == 4, "each interaction acknowledges and answers");
        Jval ack = Jval.read(http.bodies.get(0));
        require(ack.getInt("type", -1) == 5 && ack.get("data").getInt("flags", -1) == 64, "deferred acknowledgement is ephemeral");
        Jval answer = Jval.read(http.bodies.get(1));
        require(answer.getString("content").contains("\\*\\*Target\\*\\*"), "player markup in answer is escaped");
        require(answer.getString("content").contains("[x]\\(http://y)"), "and a masked link in a name is broken");
        require(answer.get("allowed_mentions").get("parse").asArray().size == 0, "reply suppresses mentions");
        for (String command : List.of("mute", "unmute")) {
            run(discord, interaction(command, "other-guild", "staff", true));
            run(discord, interaction(command, "guild", "other-role", false));
        }
        require(calls.size() == 2 && posts[0] == 2, "wrong guild and missing role never dispatch either action");
        require(Jval.read(http.bodies.get(http.bodies.size() - 1)).getString("content")
                .equals("You may not use this command."), "permission failure explains refusal");
        run(discord, interaction("mute", "guild", "", true));
        require(calls.size() == 3, "Discord administrator can use commands with a role configured");
        Config.discordCommandRole = "";
        run(discord, interaction("unmute", "guild", "staff", false));
        require(calls.size() == 3, "unset role requires Administrator rather than opening access");
        run(discord, interaction("unmute", "guild", "", true));
        require(calls.size() == 4, "Administrator works when no role configured");

        // /flag: a permitted one reaches its own action, on the main thread, with the UUID and the moderator.
        int postsBeforeFlag = posts[0];
        run(discord, interaction("flag", "guild", "", true));
        require(flags.equals(List.of("flag:player-uuid:Mod **Name** (Discord)")), "flag keeps the UUID and names the moderator");
        require(posts[0] == postsBeforeFlag + 1, "a permitted flag posts to the main thread once");
        require(lastAnswer(http).equals("Target (player-uuid) was locked."), "the flag action's line is the answer");

        checkReasonsAndChannelRule(onMain, posts);
        checkLookups(onMain, posts);

        // /approve: the role alone is not enough, Discord's Administrator permission is.
        Config.discordCommandRole = "staff";
        int postsBefore = posts[0];
        run(discord, approve("guild", "staff", false));
        require(posts[0] == postsBefore, "approve by the role alone posts nothing to the main thread");
        require(lastAnswer(http).equals("Only members with Discord's Administrator permission may use /approve."),
                "the role without Administrator reads why");
        run(discord, approve("other-guild", "", true));
        require(posts[0] == postsBefore && lastAnswer(http).equals("You may not use this command."),
                "approve from another Discord server is refused like every command");
        run(discord, approve("guild", "", true));
        require(posts[0] == postsBefore + 1, "an Administrator's approve runs on the main thread, once");
        require(lastAnswer(http).equals("No match server is waiting for that code. The player gets a new one by rejoining the match."),
                "an Administrator reaches MatchAdmins.approve, which finds no match server here");
        require(calls.size() == 4, "approve runs none of the five other actions");

        // The same command with a match server waiting for that very code: the answer is no longer "no such
        // code", so the option named code did reach MatchAdmins.approve. The account is no hub admin here.
        Path folder = Path.of("duel-workers", "duel-6568");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("status.properties"), "state=running\n");
        Files.writeString(folder.resolve("admin-requests.properties"),
                "ABCDEF.uuid=AAAAAAAAAAAAAAAAAAAAAA\\=\\=\nABCDEF.fingerprint=n4bQgYhMfWWaL+qgxVrQFaO/TxsrC4Is0V1sFbDwCgg\nABCDEF.name=Boss\n");
        Core.settings = new Settings();
        Vars.net = new Net(null);
        Groups.init();
        Vars.netServer = new NetServer();
        try {
            run(discord, approve("guild", "", true));
            require(posts[0] == postsBefore + 2, "the second approve runs on the main thread too");
            require(!lastAnswer(http).equals("No match server is waiting for that code. The player gets a new one by rejoining the match."),
                    "with a match server waiting for the code, /approve does not answer that nobody waits");
            require(lastAnswer(http).equals("That account is not an admin on the hub, so it gets no admin rights on a match server."),
                    "it found the code and its account, which is no admin on this hub");
            run(discord, approve("guild", "staff", false));
            require(posts[0] == postsBefore + 2 && lastAnswer(http).equals("Only members with Discord's Administrator permission may use /approve."),
                    "a waiting code changes nothing for the role alone");
        } finally {
            // The ban checks below need a hub that is not up yet.
            Vars.netServer = null;
        }
        require(!Files.exists(Path.of("config", "evict-match-admins.properties")), "and nothing was stored");
    }

    // Reasons for /flag and /mute, then the channel rule. Its own DiscordCommands and requests, so that the counts
    // in checkDispatch stay what they were.
    static void checkReasonsAndChannelRule(boolean[] onMain, int[] posts) throws Exception {
        List<String> ran = new ArrayList<>();
        DiscordCommands discord = new DiscordCommands(
                (target, actor, reason) -> { throw new AssertionError("dispatched as ban"); },
                (target, actor) -> { throw new AssertionError("dispatched as unban"); },
                (target, actor) -> { throw new AssertionError("dispatched as free"); },
                (target, actor, reason) -> {
                    require(onMain[0], "flag callback runs on game thread");
                    ran.add("flag:" + target + ":" + reason);
                    return "Target (player-uuid) was locked.";
                },
                (target, actor, reason) -> {
                    require(onMain[0], "mute callback runs on game thread");
                    ran.add("mute:" + target + ":" + reason);
                    return "Target (player-uuid) was muted.";
                },
                (target, actor) -> { throw new AssertionError("dispatched as unmute"); },
                (argument, answer) -> { throw new AssertionError("dispatched as search"); },
                (argument, answer) -> { throw new AssertionError("dispatched as info"); });
        DiscordApi api = (DiscordApi) field(discord, "api");
        FakeHttp http = new FakeHttp();
        set(api, "client", http);
        set(api, "applicationId", "application");
        String roleBefore = Config.discordCommandRole;
        Config.discordCommandRole = "staff";
        try {
            // Rule off: a reason arrives trimmed, none arrives empty, and the answer is private in any channel.
            Jval[] sent = exchange(discord, http, interaction("mute", "guild", "staff", false, "any-channel", "  spam  "));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Target (player-uuid) was muted."), "without a known channel the answer is private");
            exchange(discord, http, interaction("flag", "guild", "staff", false, "any-channel", "  spam  "));
            exchange(discord, http, interaction("mute", "guild", "staff", false, "any-channel", null));
            sent = exchange(discord, http, interaction("flag", "guild", "staff", false, null, null));
            require(onlyCaller(sent[0]), "without a known channel a missing channel id changes nothing");
            require(ran.equals(List.of("mute:player-uuid:spam", "flag:player-uuid:spam", "mute:player-uuid:", "flag:player-uuid:")),
                    "a reason reaches /mute and /flag trimmed, and none as an empty one");

            // Rule on: the commands answer in the ban log's channel only, and there for everyone.
            Config.discordBanLogChannel = "staff-channel";
            int ranBefore = ran.size();
            int postsBefore = posts[0];
            sent = exchange(discord, http, interaction("mute", "guild", "staff", false, "staff-channel", null));
            require(ran.size() == ranBefore + 1 && posts[0] == postsBefore + 1, "in the right channel a permitted mute runs on the main thread once");
            require(forChannel(sent[0]), "its acknowledgement carries no flags: the answer is for the channel");
            require(content(sent[1]).equals("Target (player-uuid) was muted."), "and the answer is the action's line");

            sent = exchange(discord, http, interaction("mute", "guild", "staff", false, "other-channel", null));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Wrong channel."), "a wrong channel reads Wrong channel., for the caller alone");
            sent = exchange(discord, http, interaction("mute", "guild", "other-role", false, "other-channel", null));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Wrong channel."), "without permission too: the channel is checked first");
            sent = exchange(discord, http, interaction("mute", "guild", "staff", false, null, null));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Wrong channel."), "no channel id is a wrong channel");
            sent = exchange(discord, http, approve("guild", "", true, "other-channel"));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Wrong channel."), "an Administrator's /approve in a wrong channel reads the same");
            require(ran.size() == ranBefore + 1 && posts[0] == postsBefore + 1, "a wrong channel runs nothing and posts nothing to the main thread");
            for (int index = 0; index < http.bodies.size(); index++) {
                require(!http.bodies.get(index).contains("staff-channel"), "no request to Discord names the channel");
            }

            sent = exchange(discord, http, interaction("mute", "guild", "other-role", false, "staff-channel", null));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("You may not use this command."),
                    "in the right channel a refusal for the permission stays private");
            sent = exchange(discord, http, approve("guild", "staff", false, "staff-channel"));
            require(onlyCaller(sent[0]) && content(sent[1]).equals("Only members with Discord's Administrator permission may use /approve."),
                    "and so does /approve by the role alone");
            require(ran.size() == ranBefore + 1 && posts[0] == postsBefore + 1, "neither refusal reaches the main thread");
            sent = exchange(discord, http, approve("guild", "", true, "staff-channel"));
            require(forChannel(sent[0]) && posts[0] == postsBefore + 2, "an Administrator's /approve answers the channel, after one post to the main thread");
            require(content(sent[1]).equals("No match server is waiting for that code. The player gets a new one by rejoining the match."),
                    "with the answer /approve gives here");
        } finally {
            Config.discordBanLogChannel = "";
            Config.discordCommandRole = roleBefore;
        }
    }

    // /help, /search and /info: their answers go out as built, under the channel rule and the permission check of
    // every command. Its own DiscordCommands and requests, as above.
    static void checkLookups(boolean[] onMain, int[] posts) throws Exception {
        String help = "## Commands\n- help\n- search\n- info\n- flag\n- free\n- mute\n- unmute\n- ban\n- unban\n- approve";
        String built = "`id` **bold** name";
        List<String> ran = new ArrayList<>();
        DiscordCommands discord = new DiscordCommands(
                (target, actor, reason) -> { throw new AssertionError("dispatched as ban"); },
                (target, actor) -> { throw new AssertionError("dispatched as unban"); },
                (target, actor) -> { throw new AssertionError("dispatched as free"); },
                (target, actor, reason) -> { throw new AssertionError("dispatched as flag"); },
                (target, actor, reason) -> {
                    ran.add("mute:" + target);
                    return "Muted **Target**";
                },
                (target, actor) -> { throw new AssertionError("dispatched as unmute"); },
                (argument, answer) -> {
                    ran.add("search:" + argument + ":" + onMain[0]);
                    if (argument.equals("boom")) throw new IllegalStateException("boom");
                    answer.accept(built);
                },
                (argument, answer) -> {
                    ran.add("info:" + argument + ":" + onMain[0]);
                    answer.accept(built);
                });
        DiscordApi api = (DiscordApi) field(discord, "api");
        FakeHttp http = new FakeHttp();
        set(api, "client", http);
        set(api, "applicationId", "application");
        String roleBefore = Config.discordCommandRole;
        Config.discordCommandRole = "staff";
        try {
            // Rule off: private answers in any channel.
            int postsBefore = posts[0];
            Jval[] sent = exchange(discord, http, lookup("help", null, null, "staff", "any-channel"));
            require(posts[0] == postsBefore && ran.isEmpty(), "/help posts nothing to the main thread and runs nothing");
            require(onlyCaller(sent[0]) && content(sent[1]).equals(help), "/help answers the eleven lines");
            require(!content(sent[1]).contains("\\"), "with no backslash in them");

            sent = exchange(discord, http, lookup("search", "name", " Tar ", "staff", "any-channel"));
            require(ran.equals(List.of("search:Tar:true")) && posts[0] == postsBefore + 1,
                    "/search hands its name on trimmed, on the main thread, once");
            require(content(sent[1]).equals(built), "and its answer goes out as built, not escaped");

            sent = exchange(discord, http, lookup("info", "target", " player-uuid ", "staff", "any-channel"));
            require(ran.equals(List.of("search:Tar:true", "info:player-uuid:true")) && posts[0] == postsBefore + 2,
                    "/info hands its target on trimmed, on the main thread, once");
            require(content(sent[1]).equals(built), "and its answer goes out as built, not escaped");

            sent = exchange(discord, http, lookup("search", "name", "boom", "staff", "any-channel"));
            require(content(sent[1]).equals("That did not work; check the server console."), "a lookup that throws says so");

            sent = exchange(discord, http, lookup("mute", "target", "player-uuid", "staff", "any-channel"));
            require(content(sent[1]).equals("Muted \\*\\*Target\\*\\*"), "an existing command right afterwards is still sent escaped");

            // Rule on: the three answer in the ban log's channel only, and only for staff.
            Config.discordBanLogChannel = "staff-channel";
            int ranBefore = ran.size();
            postsBefore = posts[0];
            for (String command : List.of("help", "search", "info")) {
                String option = command.equals("help") ? null : command.equals("search") ? "name" : "target";
                sent = exchange(discord, http, lookup(command, option, "Tar", "staff", "other-channel"));
                require(onlyCaller(sent[0]) && content(sent[1]).equals("Wrong channel."), "/" + command + " in a wrong channel reads Wrong channel.");
                sent = exchange(discord, http, lookup(command, option, "Tar", "other-role", "staff-channel"));
                require(onlyCaller(sent[0]) && content(sent[1]).equals("You may not use this command."),
                        "/" + command + " without permission is refused");
            }
            require(ran.size() == ranBefore && posts[0] == postsBefore, "and neither runs anything");
            sent = exchange(discord, http, lookup("help", null, null, "staff", "staff-channel"));
            require(forChannel(sent[0]) && content(sent[1]).equals(help), "in the right channel /help answers for everyone");
            sent = exchange(discord, http, lookup("search", "name", "Tar", "staff", "staff-channel"));
            require(forChannel(sent[0]) && content(sent[1]).equals(built), "and so does /search");
        } finally {
            Config.discordBanLogChannel = "";
            Config.discordCommandRole = roleBefore;
        }
    }

    // One command with one option, or with none when option is null. Not an Administrator: the role decides.
    static Jval lookup(String command, String option, String value, String role, String channel) {
        return Jval.read("{\"id\":\"interaction\",\"token\":\"interaction-token\",\"guild_id\":\"guild\",\"channel_id\":\"" + channel
                + "\",\"type\":2,\"data\":{\"name\":\"" + command + "\""
                + (option == null ? "" : ",\"options\":[{\"name\":\"" + option + "\",\"value\":\"" + value + "\"}]") + "},"
                + "\"member\":{\"roles\":[\"" + role + "\"],\"permissions\":\"0\",\"user\":{\"global_name\":\"Mod **Name**\",\"username\":\"mod\"}}}");
    }

    // One interaction through run(): exactly two requests go out, the acknowledgement and then the answer.
    static Jval[] exchange(DiscordCommands discord, FakeHttp http, Jval payload) throws Exception {
        int before = http.bodies.size();
        run(discord, payload);
        require(http.bodies.size() == before + 2, "one interaction is one acknowledgement and one answer");
        return new Jval[]{Jval.read(http.bodies.get(before)), Jval.read(http.bodies.get(before + 1))};
    }

    static boolean onlyCaller(Jval acknowledgement) {
        return acknowledgement.getInt("type", -1) == 5 && acknowledgement.get("data").getInt("flags", -1) == 64;
    }

    static boolean forChannel(Jval acknowledgement) {
        return acknowledgement.getInt("type", -1) == 5 && acknowledgement.get("data").isObject() && !acknowledgement.get("data").has("flags");
    }

    static String content(Jval answer) {
        return answer.getString("content");
    }

    static String lastAnswer(FakeHttp http) {
        return Jval.read(http.bodies.get(http.bodies.size() - 1)).getString("content");
    }

    static Jval interaction(String command, String guild, String role, boolean administrator) {
        return interaction(command, guild, role, administrator, "staff-channel", null);
    }

    // channel null leaves channel_id out of the payload; reason null leaves the reason option out.
    static Jval interaction(String command, String guild, String role, boolean administrator, String channel, String reason) {
        return Jval.read("{\"id\":\"interaction\",\"token\":\"interaction-token\",\"guild_id\":\"" + guild
                + "\"," + (channel == null ? "" : "\"channel_id\":\"" + channel + "\",") + "\"type\":2,\"data\":{\"name\":\"" + command
                + "\",\"options\":[{\"name\":\"target\",\"value\":\" player-uuid \"}"
                + (reason == null ? "" : ",{\"name\":\"reason\",\"value\":\"" + reason + "\"}") + "]},"
                + "\"member\":{\"roles\":[\"" + role + "\"],\"permissions\":\"" + (administrator ? "8" : "0")
                + "\",\"user\":{\"global_name\":\"Mod **Name**\",\"username\":\"mod\"}}}");
    }

    static Jval approve(String guild, String role, boolean administrator) {
        return approve(guild, role, administrator, "staff-channel");
    }

    static Jval approve(String guild, String role, boolean administrator, String channel) {
        return Jval.read("{\"id\":\"interaction\",\"token\":\"interaction-token\",\"guild_id\":\"" + guild
                + "\",\"channel_id\":\"" + channel
                + "\",\"type\":2,\"data\":{\"name\":\"approve\",\"options\":[{\"name\":\"code\",\"value\":\" abcdef \"}]},"
                + "\"member\":{\"roles\":[\"" + role + "\"],\"permissions\":\"" + (administrator ? "8" : "0")
                + "\",\"user\":{\"global_name\":\"Mod **Name**\",\"username\":\"mod\"}}}");
    }

    static void run(DiscordCommands discord, Jval payload) throws Exception {
        Class<?> interaction = Class.forName("Extinction.discord.DiscordCommands$Interaction");
        Method parse = interaction.getDeclaredMethod("parse", Jval.class);
        parse.setAccessible(true);
        Method run = DiscordCommands.class.getDeclaredMethod("run", interaction);
        run.setAccessible(true);
        run.invoke(discord, parse.invoke(null, payload));
    }

    @SuppressWarnings("unchecked")
    static void checkLog() throws Exception {
        BanLog log = new BanLog();
        Deque<String> pending = (Deque<String>) field(log, "pending");
        log.logModeration("warned", "Target", "uuid", "Mod", "hub", "reason");
        require(pending.isEmpty(), "unconfigured log is harmless");
        Config.discordBanLogWebhookUrl = "https://discord.com/api/webhooks/test/test";
        log.start();
        log.logModeration("warned", "[red]**Target**\n@everyone", "uuid+/=", "Mod **Name** (Discord)",
                "port-6568", "[orange]Stop **that**\n@everyone");
        log.logModeration("muted", "Target", "uuid+/=", Bans.Origin.CONSOLE, "hub", "");
        log.logModeration("unmuted", "Target", "uuid+/=", "Mod", "hub", null);
        require(pending.size() == 3, "warn, mute and unmute queue separate log messages");
        Jval warning = Jval.read(pending.poll());
        String content = warning.getString("content");
        require(content.startsWith("Mod \\*\\*Name\\*\\* (Discord) warned [red]\\*\\*Target\\*\\* @everyone"),
                "moderator and target markup escaped while target colours retained");
        require(content.contains("with the **reason:** Stop \\*\\*that\\*\\* @everyone"), "reason colour stripped, markup escaped, newline flattened");
        require(content.contains("\n**Server:** port-6568\n**uuid:** `uuid+/=`"), "origin and UUID retained");
        require(content.split("\n").length == 3, "user-controlled newlines cannot inject log lines");
        require(warning.get("allowed_mentions").get("parse").asArray().size == 0, "log suppresses all mentions");
        String mute = Jval.read(pending.poll()).getString("content");
        String unmute = Jval.read(pending.poll()).getString("content");
        require(mute.startsWith("Console muted Target") && !mute.contains("reason:"), "console mute omits absent reason");
        require(unmute.startsWith("Mod unmuted Target") && !unmute.contains("reason:"), "unmute omits null reason");

        // A lock set by hand, word for word, and the free entry it is modelled on.
        String lockedUuid = "AAAAAAAAAAAAAAAAAAAAAA==";
        String lockedLines = "\n**Server:** hub\n**uuid:** `" + lockedUuid + "`\n**ip:** `203.0.113.77`";
        require(pending.isEmpty(), "the queue is empty before the lock entries");
        log.logLock(PlayerLock.Event.lockedByHand("[red]**Target**", lockedUuid, "203.0.113.77", "Mod **Name** (Discord)"));
        log.logLock(PlayerLock.Event.lockedByHand("Target", lockedUuid, "203.0.113.77", Bans.Origin.CONSOLE));
        log.logLock(PlayerLock.Event.freed("Target", lockedUuid, "203.0.113.77", "Mod **Name** (Discord)"));
        require(pending.size() == 3, "two locks by hand and a free queue one entry each");
        require(Jval.read(pending.poll()).getString("content").equals(
                "Mod \\*\\*Name\\*\\* (Discord) locked [red]\\*\\*Target\\*\\*" + lockedLines),
                "a lock by hand names the Discord moderator, markup escaped, the target's colours kept");
        require(Jval.read(pending.poll()).getString("content").equals("Console locked Target" + lockedLines),
                "the console's lock by hand reads Console locked");
        require(Jval.read(pending.poll()).getString("content").equals(
                "Mod \\*\\*Name\\*\\* (Discord) freed Target" + lockedLines),
                "the free entry keeps its wording");

        // With a reason, which only Discord gives: one more piece on the first line, cleaned like every reason.
        log.logLock(PlayerLock.Event.lockedByHand("Target", lockedUuid, "203.0.113.77", "Mod", "[red]bad **base**\n@everyone"));
        String reasoned = Jval.read(pending.poll()).getString("content");
        require(reasoned.equals("Mod locked Target with the **reason:** bad \\*\\*base\\*\\* @everyone" + lockedLines),
                "a lock by hand with a reason names it, colour stripped, markup escaped, newline flattened");
        require(reasoned.split("\n").length == 4, "a reason cannot add a line to the entry");

        // A mute with a reason reaches the ban log; no server is up here, so the name falls back to the UUID.
        Mutes mutes = new Mutes(true, null, log, null);
        String mutedLines = "\n**Server:** hub\n**uuid:** `" + lockedUuid + "`";
        require(mutes.mute(lockedUuid, "Mod (Discord)", "  spam  ").equals(lockedUuid + " (" + lockedUuid + ") was muted."),
                "a mute with a reason answers like one without");
        require(pending.size() == 1 && Jval.read(pending.poll()).getString("content").equals(
                "Mod (Discord) muted " + lockedUuid + " with the **reason:** spam" + mutedLines), "and its entry carries the reason, trimmed");
        require(mutes.unmute(lockedUuid, "Mod (Discord)").equals(lockedUuid + " (" + lockedUuid + ") was unmuted."), "the unmute answers as before");
        require(pending.size() == 1 && Jval.read(pending.poll()).getString("content").equals(
                "Mod (Discord) unmuted " + lockedUuid + mutedLines), "and its entry has no reason");
        require(mutes.mute(lockedUuid, "Mod (Discord)").contains("was muted")
                && Jval.read(pending.poll()).getString("content").equals("Mod (Discord) muted " + lockedUuid + mutedLines),
                "a mute without a reason is written up as before");

        // The six entries about admins on match servers, word for word.
        String uuid = "AAAAAAAAAAAAAAAAAAAAAA==";
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.REFUSED, 6568, uuid, "[red]Boss", "203.0.113.77", "", 0)).equals(
                "Admin check: [red]Boss was refused - this admin account is approved for another game installation"
                        + "\n**Server:** port-6568\n**uuid:** `" + uuid + "`\n**ip:** `203.0.113.77`"), "a refusal names the account, the port and the address");
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.UNAPPROVED, 6569, uuid, "Boss", "203.0.113.77", "", 0)).equals(
                "Admin check: Boss is a hub admin and plays without admin rights until /approve"
                        + "\n**Server:** port-6569\n**uuid:** `" + uuid + "`"), "an unapproved hub admin is written up without an address");
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.APPROVED, 6568, uuid, "Boss", "", "Mod **Name** (Discord)", 1)).equals(
                "Mod \\*\\*Name\\*\\* (Discord) approved Boss as an admin on a match server"
                        + "\n**Server:** port-6568\n**uuid:** `" + uuid + "`"), "a first approval names who approved whom");
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.APPROVED, 6568, uuid, "Boss", "", Bans.Origin.CONSOLE, 3)).equals(
                "Console approved another game installation of Boss (3 now)"
                        + "\n**Server:** port-6568\n**uuid:** `" + uuid + "`"), "another installation says how many there are now");
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.REMOVED, 0, uuid, "Boss", "", "", 0)).equals(
                "Admin check: Boss lost the approvals on match servers - no longer an admin on the hub"
                        + "\n**uuid:** `" + uuid + "`"), "a demotion names no port and no actor");
        require(BanLog.matchAdminMessage(report(MatchAdmins.Kind.REMOVED, 0, uuid, "Boss", "", Bans.Origin.CONSOLE, 0)).equals(
                "Console removed the approvals of Boss on match servers"
                        + "\n**uuid:** `" + uuid + "`"), "the console's forget names the console");
        String hostile = BanLog.matchAdminMessage(report(MatchAdmins.Kind.REFUSED, 6568, uuid, "**Boss**\n@everyone [x](http://y)", "203.0.113.77", "", 0));
        require(hostile.startsWith("Admin check: \\*\\*Boss\\*\\* @everyone [x]\\(http://y) was refused") && hostile.split("\n").length == 4,
                "a name a player chose cannot add a line, a link or bold text");

        // Through the queue like every entry, and only while a webhook is set.
        log.logMatchAdmin(report(MatchAdmins.Kind.UNAPPROVED, 6568, uuid, "Boss", "", "", 0));
        log.logMatchAdmin(null);
        require(pending.size() == 1, "an entry is queued, nothing for nothing");
        Jval queued = Jval.read(pending.poll());
        require(queued.getString("content").startsWith("Admin check: Boss is a hub admin")
                && queued.get("allowed_mentions").get("parse").asArray().size == 0, "queued like the others, mentions off");
        BanLog off = new BanLog();
        off.logMatchAdmin(report(MatchAdmins.Kind.UNAPPROVED, 6568, uuid, "Boss", "", "", 0));
        require(((Deque<String>) field(off, "pending")).isEmpty(), "without a webhook nothing is queued");
    }

    // The channel rule's source: DiscordWebhook remembers the channel Discord answered from, BanLog stores it.
    static void checkChannel() throws Exception {
        String url = "https://discord.com/api/webhooks/test/test";
        String other = "https://discord.com/api/webhooks/other/other";

        LateHttp http = new LateHttp();
        DiscordWebhook webhook = new DiscordWebhook(messageId -> { }, http);
        webhook.configure(url, "");
        require(webhook.channelId().isEmpty(), "no channel is known before Discord answered a send");
        answered(webhook, http, false, 200, "{\"id\":\"1\",\"channel_id\":\"123\"}");
        require(webhook.channelId().equals("123"), "a posted message names its channel");
        for (String body : new String[]{"{\"id\":\"2\"}", "", "   ", null, "not json", "[1,2]"}) {
            answered(webhook, http, false, 200, body);
            require(webhook.channelId().equals("123"), "a reply without a channel teaches nothing: " + body);
        }
        answered(webhook, http, false, 500, "{\"channel_id\":\"999\"}");
        require(webhook.channelId().equals("123"), "a failed send teaches nothing");
        answered(webhook, http, true, 200, "{\"id\":\"3\",\"channel_id\":\"456\"}");
        require(webhook.channelId().equals("456"), "an edit names its channel as a post does");
        webhook.configure(url, "");
        require(webhook.channelId().isEmpty(), "configuring the webhook forgets the channel");

        Config.discordBanLogWebhookUrl = url;
        Config.discordBanLogChannel = "";
        BanLog log = new BanLog();
        log.start();
        DiscordWebhook hook = (DiscordWebhook) field(log, "webhook");
        look(log);
        require(Config.discordBanLogChannel.isEmpty() && log.statusLine().endsWith(", channel=not known yet"),
                "before an entry was posted the channel is not known, and the status says so");
        set(hook, "channelId", "123");
        look(log);
        require(Config.discordBanLogChannel.equals("123"), "one look stores the channel Discord answered from");
        require("123".equals(settings().getProperty("discord.banlog.channel")), "and it is written to the settings file");
        look(log);
        require(Config.discordBanLogChannel.equals("123") && log.statusLine().endsWith(", channel=123"),
                "a second look changes nothing, and the status ends with the channel");
        require(log.configure(url) && Config.discordBanLogChannel.equals("123"), "the same webhook URL again keeps the channel");
        look(log);
        require(Config.discordBanLogChannel.equals("123"), "also after the next look");
        require(log.configure(other) && Config.discordBanLogChannel.isEmpty() && Config.discordBanLogWebhookUrl.equals(other),
                "another webhook URL forgets the channel");
        require("".equals(settings().getProperty("discord.banlog.channel")), "in the settings file too");
        set(hook, "channelId", "789");
        look(log);
        require(Config.discordBanLogChannel.equals("789"), "and the new webhook's first entry teaches the new one");
        require(!log.configure("not a webhook") && Config.discordBanLogChannel.equals("789"), "a refused URL changes nothing");
        log.disable();
        require(Config.discordBanLogChannel.isEmpty() && Config.discordBanLogWebhookUrl.isEmpty(), "banlog off forgets the channel");
        require(log.statusLine().equals("not set (use 'banlog <webhook-url>')"), "and the not-set status line is as it was");

        // An answer still on its way when the webhook is changed or removed belongs to the old one: no channel is
        // stored for it, nothing is written to the settings file and the line about the channel is not printed.
        LateHttp late = new LateHttp();
        set(hook, "client", late);
        Path file = Path.of("config", "evict-map-generator.properties");
        List<String> printed = new ArrayList<>();
        Log.LogHandler console = Log.logger;
        Log.logger = (level, text) -> printed.add(text);
        try {
            require(log.configure(url), "the ban log takes its webhook again");
            hook.post("{}");
            require(log.configure(other), "and another one before Discord answered");
            byte[] written = Files.readAllBytes(file);
            late.answer(200, "{\"id\":\"4\",\"channel_id\":\"123\"}");
            require(hook.channelId().isEmpty(), "an answer that arrives after another webhook URL teaches nothing");
            look(log);
            require(Config.discordBanLogChannel.isEmpty() && Arrays.equals(written, Files.readAllBytes(file)),
                    "so no channel is stored and nothing is written to the settings file");

            hook.post("{}");
            log.disable();
            written = Files.readAllBytes(file);
            late.answer(200, "{\"id\":\"5\",\"channel_id\":\"456\"}");
            require(hook.channelId().isEmpty(), "an answer that arrives after banlog off teaches nothing");
            look(log);
            require(Config.discordBanLogChannel.isEmpty() && Arrays.equals(written, Files.readAllBytes(file)),
                    "so no channel is stored and nothing is written to the settings file");
            set(hook, "channelId", "999");
            look(log);
            require(Config.discordBanLogChannel.isEmpty() && Arrays.equals(written, Files.readAllBytes(file)),
                    "and without a webhook the ban log adopts no channel at all");
            set(hook, "channelId", "");
            require(printed.stream().noneMatch(line -> line.contains("Discord's commands answer only there from now on.")),
                    "neither late answer prints the line about the channel");

            require(log.configure(url), "the ban log takes its webhook once more");
            hook.post("{}");
            late.answer(200, "{\"id\":\"6\",\"channel_id\":\"789\"}");
            look(log);
            require(Config.discordBanLogChannel.equals("789") && "789".equals(settings().getProperty("discord.banlog.channel")),
                    "an answer that arrives in time is stored as before");
            require(printed.stream().anyMatch(line -> line.endsWith("Ban log channel is 789. Discord's commands answer only there from now on.")),
                    "and prints the line about the channel");
            log.disable();
        } finally {
            Log.logger = console;
        }

        Config.discordBanLogChannel = "999";
        new BanLog().start();
        require(Config.discordBanLogChannel.isEmpty() && "".equals(settings().getProperty("discord.banlog.channel")),
                "a ban log started without a webhook forgets a channel left over");

        // What the checks after this one expect.
        Config.discordBanLogChannel = "";
        Config.discordBanLogWebhookUrl = url;
    }

    // One send and Discord's answer to it, through the path the HTTP thread takes.
    static void answered(DiscordWebhook webhook, LateHttp http, boolean edit, int status, String body) {
        if (edit) {
            webhook.publish("{}");
        } else {
            webhook.post("{}");
        }
        http.answer(status, body);
    }

    static Properties settings() throws Exception {
        Properties values = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("config", "evict-map-generator.properties"))) {
            values.load(reader);
        }
        return values;
    }

    static MatchAdmins.Report report(MatchAdmins.Kind kind, int port, String uuid, String name, String address, String actor, int count) {
        return new MatchAdmins.Report(kind, port, uuid, name, address, actor, count);
    }

    // BanLog.update() fetches the reports about admins on match servers: queued with a webhook, thrown away
    // without one, left where they are while the webhook is broken - so the once-only note is not used up.
    static void checkMatchAdminReports() throws Exception {
        String uuid = "AAAAAAAAAAAAAAAAAAAAAA==";
        String url = "https://discord.com/api/webhooks/test/test";
        Path list = Path.of("config", "evict-match-admins.properties");
        Core.settings = new Settings();
        Vars.net = new Net(null);
        Groups.init();
        Vars.netServer = new NetServer();
        try {
            Vars.netServer.admins.adminPlayer(uuid, "hub-usid");

            // A webhook is set: the entry is queued and the file is gone.
            Config.discordBanLogWebhookUrl = url;
            BanLog on = new BanLog();
            on.start();
            writeReport(1, "approved", uuid);
            look(on);
            require(waitingReports() == 0 && pending(on).size() == 1, "with a webhook a waiting report becomes a queued entry");
            require(Jval.read(pending(on).peek()).getString("content").startsWith("Mod approved Boss as an admin on a match server"),
                    "it is the entry for that report");
            require(!Files.exists(list), "an approval notes nothing");

            // No webhook: the file is gone, nothing is queued, nothing is noted.
            Config.discordBanLogWebhookUrl = "";
            BanLog off = new BanLog();
            off.start();
            writeReport(2, "unapproved", uuid);
            look(off);
            require(waitingReports() == 0 && pending(off).isEmpty(), "without a webhook the report is thrown away unread");
            require(!Files.exists(list), "and no noted key is written");

            // A broken webhook: the report waits, nothing is queued, nothing is noted.
            Config.discordBanLogWebhookUrl = url;
            BanLog log = new BanLog();
            log.start();
            DiscordWebhook webhook = (DiscordWebhook) field(log, "webhook");
            set(webhook, "broken", true);
            writeReport(3, "unapproved", uuid);
            look(log);
            look(log);
            require(waitingReports() == 1 && pending(log).isEmpty(), "a broken webhook leaves the report where it is");
            require(!Files.exists(list), "and the once-only note is not used up");

            // 'banlog <url>' mends it without a restart: now the entry is queued, and noted once.
            webhook.configure(url, "");
            look(log);
            require(waitingReports() == 0 && pending(log).size() == 1, "once the webhook is set anew the report is told");
            require(Jval.read(pending(log).peek()).getString("content").startsWith("Admin check: Boss is a hub admin and plays without admin rights"),
                    "as the entry it would have been");
            Properties noted = new Properties();
            try (Reader reader = Files.newBufferedReader(list)) {
                noted.load(reader);
            }
            require(noted.size() == 1 && noted.containsKey("noted.6568." + uuid), "and the hub notes that it was told");
            writeReport(4, "unapproved", uuid);
            look(log);
            require(waitingReports() == 0 && pending(log).size() == 1, "a second report about that account and port is not told again");
        } finally {
            // The ban checks below need a hub that is not up yet.
            Vars.netServer = null;
        }
    }

    // One look of the ban log at the reports. The send that follows a queued entry is held off, so nothing
    // goes to the network.
    static void look(BanLog log) throws Exception {
        set(log, "lastMatchAdminReportsMillis", 0L);
        set(log, "lastSendMillis", System.currentTimeMillis() + 3_600_000L);
        log.update();
    }

    @SuppressWarnings("unchecked")
    static Deque<String> pending(BanLog log) throws Exception {
        return (Deque<String>) field(log, "pending");
    }

    static long waitingReports() throws Exception {
        Path folder = Path.of("config", "evict-match-admin-reports");
        if (!Files.isDirectory(folder)) return 0;
        try (var files = Files.list(folder)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".report")).count();
        }
    }

    static void writeReport(int serial, String kind, String uuid) throws Exception {
        Properties values = new Properties();
        values.setProperty("kind", kind);
        values.setProperty("port", "6568");
        values.setProperty("uuid", uuid);
        values.setProperty("name", "Boss");
        values.setProperty("address", "");
        values.setProperty("actor", kind.equals("approved") ? "Mod" : "");
        values.setProperty("count", kind.equals("approved") ? "1" : "0");
        Path folder = Path.of("config", "evict-match-admin-reports");
        Files.createDirectories(folder);
        try (Writer writer = Files.newBufferedWriter(folder.resolve(String.format("%019d-%08d-test.report", 1000L, serial)))) {
            values.store(writer, "test");
        }
    }

    static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    static class FakeHttp extends HttpClient {
        final List<String> bodies = new ArrayList<>();
        @Override public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        @Override public Optional<Duration> connectTimeout() { return Optional.empty(); }
        @Override public Redirect followRedirects() { return Redirect.NEVER; }
        @Override public Optional<ProxySelector> proxy() { return Optional.empty(); }
        @Override public SSLContext sslContext() { return null; }
        @Override public SSLParameters sslParameters() { return new SSLParameters(); }
        @Override public Optional<Authenticator> authenticator() { return Optional.empty(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public Optional<Executor> executor() { return Optional.empty(); }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            throw new AssertionError("No asynchronous Discord requests expected");
        }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                HttpResponse.PushPromiseHandler<T> push) { return sendAsync(request, handler); }
        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            StringBuilder body = new StringBuilder();
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
                @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                @Override public void onNext(ByteBuffer bytes) { body.append(StandardCharsets.UTF_8.decode(bytes)); }
                @Override public void onError(Throwable error) { throw new AssertionError(error); }
                @Override public void onComplete() { }
            });
            bodies.add(body.toString());
            return answerTo(request, 200, "{}");
        }
    }

    @SuppressWarnings("unchecked")
    static <T> HttpResponse<T> answerTo(HttpRequest request, int status, String body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return status; }
            @Override public HttpRequest request() { return request; }
            @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            @Override public T body() { return (T) body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return request.uri(); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        };
    }

    // Discord taking its time: an asynchronous request stays open until the check lets its answer arrive.
    static final class LateHttp extends FakeHttp {
        private final Deque<HttpRequest> open = new ArrayDeque<>();
        private final Deque<CompletableFuture<HttpResponse<String>>> answers = new ArrayDeque<>();

        @Override @SuppressWarnings("unchecked")
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            CompletableFuture<HttpResponse<String>> answer = new CompletableFuture<>();
            open.add(request);
            answers.add(answer);
            return (CompletableFuture<HttpResponse<T>>) (CompletableFuture<?>) answer;
        }

        // Discord's answer to the oldest request still open.
        void answer(int status, String body) {
            answers.remove().complete(answerTo(open.remove(), status, body));
        }
    }
}
