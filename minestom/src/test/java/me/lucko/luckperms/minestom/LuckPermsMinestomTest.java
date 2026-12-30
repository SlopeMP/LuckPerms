package me.lucko.luckperms.minestom;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import me.lucko.luckperms.common.config.generic.adapter.EnvironmentVariableConfigAdapter;
import me.lucko.luckperms.common.config.generic.adapter.MultiConfigurationAdapter;
import me.lucko.luckperms.common.webeditor.WebEditorRequest;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.context.DefaultContextKeys;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.DeclareCommandsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.testing.Env;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnvTest
public final class LuckPermsMinestomTest {

    @Test
    public void contextsCommandRefreshConsoleCommandsAndWebEditorWork(Env env, @TempDir Path dataDir) throws Exception {
        LuckPerms luckPerms = LuckPermsMinestom.builder(dataDir)
                .commandRegistry(CommandRegistry.minestom())
                .configurationAdapter(plugin -> new MultiConfigurationAdapter(plugin,
                        new EnvironmentVariableConfigAdapter(plugin),
                        new YamlConfigurationAdapter(plugin, plugin.resolveConfig("config.yml"))
                ))
                .permissionSuggestions("grim.alerts", "grim.alerts.enable-on-join")
                .enable();
        try {
            assertTrue(Files.exists(dataDir.resolve("config.yml")));
            assertTrue(MinecraftServer.getCommandManager().commandExists("lp"));
            assertTrue(MinecraftServer.getCommandManager().commandExists("luckperms"));

            // Register an extra permission dynamically after startup (e.g. from Grim).
            LuckPermsMinestom.registerPermission("grim.exempt.test");

            // Console commands execute asynchronously via LuckPerms CommandManager.
            var cmdManager = MinecraftServer.getCommandManager();
            var console = cmdManager.getConsoleSender();
            cmdManager.execute(console, "lp creategroup staff");
            waitUntil(() -> luckPerms.getGroupManager().getGroup("staff") != null, Duration.ofSeconds(5));

            cmdManager.execute(console, "lp group staff permission set grim.alerts true");
            cmdManager.execute(console, "lp group staff permission set test.creative true gamemode=creative");
            waitUntil(() -> {
                var staff = luckPerms.getGroupManager().getGroup("staff");
                return staff != null
                        && staff.getNodes().stream().anyMatch(n -> n.getKey().equals("grim.alerts"))
                        && staff.getNodes().stream().anyMatch(n -> n.getKey().equals("test.creative"));
            }, Duration.ofSeconds(5));

            // Pre-load user before connect (matching AsyncPlayerPreLoginEvent on a live connection).
            UUID uuid = UUID.randomUUID();
            User user = luckPerms.getUserManager().loadUser(uuid, "TestStaff").get(5, TimeUnit.SECONDS);

            var instance = env.createFlatInstance();
            var connection = env.createConnection(new GameProfile(uuid, "TestStaff"));
            Player player = connection.connect(instance, new Pos(0, 40, 0));
            assertTrue(player.isOnline());

            var adapter = luckPerms.getPlayerAdapter(Player.class);
            assertEquals("survival", adapter.getContext(player).getAnyValue(DefaultContextKeys.GAMEMODE_KEY).orElseThrow());

            // Initially player has no LP permissions, so /lp is hidden in command declaration.
            Command lpCommand = cmdManager.getCommand("lp");
            assertNotNull(lpCommand);
            assertNotNull(lpCommand.getCondition());
            assertFalse(lpCommand.getCondition().canUse(player, null));
            assertTrue(lpCommand.getCondition().canUse(console, null));

            // Grant staff group and a LuckPerms command permission; verify command list refresh fires.
            var permissionRefreshPackets = connection.trackIncoming(DeclareCommandsPacket.class);
            user.data().add(Node.builder("group.staff").build());
            user.data().add(Node.builder("luckperms.user.info").build());
            luckPerms.getUserManager().saveUser(user).get(5, TimeUnit.SECONDS);

            // Wait past the 500ms BufferedRequest debounce and tick Minestom's scheduler.
            tickFor(env, Duration.ofMillis(900));
            assertFalse(permissionRefreshPackets.collect().isEmpty(), "Expected DeclareCommandsPacket after permission change");

            assertTrue(lpCommand.getCondition().canUse(player, null));
            assertTrue(adapter.getPermissionData(player).checkPermission("grim.alerts").asBoolean());
            assertFalse(adapter.getPermissionData(player).checkPermission("test.creative").asBoolean());

            // Switching gamemode to creative updates the gamemode context and refreshes commands.
            var contextRefreshPackets = connection.trackIncoming(DeclareCommandsPacket.class);
            player.setGameMode(GameMode.CREATIVE);
            tickFor(env, Duration.ofMillis(900));

            assertEquals("creative", adapter.getContext(player).getAnyValue(DefaultContextKeys.GAMEMODE_KEY).orElseThrow());
            assertTrue(adapter.getPermissionData(player).checkPermission("test.creative").asBoolean());
            assertFalse(contextRefreshPackets.collect().isEmpty(), "Expected DeclareCommandsPacket after gamemode context change");

            // Verify web editor payload builds with potential contexts (including gamemode) and registered permissions.
            var plugin = LuckPermsMinestom.plugin();
            assertNotNull(plugin);
            var staffGroup = plugin.getGroupManager().getIfLoaded("staff");
            assertNotNull(staffGroup);
            var payload = WebEditorRequest.generate(
                    List.of(staffGroup),
                    List.of(),
                    plugin.getConsoleSender(),
                    "lp",
                    plugin
            ).getPayload();
            assertNotNull(payload.get("metadata"));
            assertTrue(payload.getAsJsonArray("permissionHolders").size() >= 1);
            var potentialContexts = payload.getAsJsonObject("potentialContexts");
            assertTrue(potentialContexts.has(DefaultContextKeys.GAMEMODE_KEY));
            assertTrue(potentialContexts.has(DefaultContextKeys.DIMENSION_TYPE_KEY));
            var knownPermissions = payload.getAsJsonArray("knownPermissions").toString();
            assertTrue(knownPermissions.contains("grim.alerts"));
            assertTrue(knownPermissions.contains("grim.exempt.test"));
            assertTrue(Set.of("survival", "creative", "adventure", "spectator")
                    .stream().allMatch(m -> potentialContexts.get(DefaultContextKeys.GAMEMODE_KEY).toString().contains(m)));
        } finally {
            LuckPermsMinestom.disable();
        }
    }

    private static void tickFor(Env env, Duration duration) throws InterruptedException {
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            env.tick();
            Thread.sleep(25);
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true within " + timeout);
    }

}
