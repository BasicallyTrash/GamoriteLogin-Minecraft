package dev.oceancraft.roles;

import dev.oceancraft.shared.RoleMessage;
import dev.oceancraft.shared.SessionGroups;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/** Game servers only. Velocity supplies groups for the current player, never credentials. */
public final class GamoriteRoles extends JavaPlugin implements Listener, PluginMessageListener {
   private static final class Connection {
      final SessionGroups groups = new SessionGroups();
      UUID request;
      long lastReply;
   }

   private final Map<Player, Connection> connections = new IdentityHashMap<>();
   private LuckPerms permissions;

   @Override public void onEnable() {
      if (!modernForwarding() || getServer().getPluginManager().getPlugin("GamoriteLogin") != null) {
         getLogger().severe("Install only on game servers behind Velocity modern forwarding, separate from the Hub.");
         getServer().getPluginManager().disablePlugin(this);
         return;
      }
      permissions = LuckPermsProvider.get();
      var messenger = getServer().getMessenger();
      messenger.registerOutgoingPluginChannel(this, RoleMessage.CHANNEL);
      messenger.registerIncomingPluginChannel(this, RoleMessage.CHANNEL, this);
      getServer().getPluginManager().registerEvents(this, this);
      getServer().getOnlinePlayers().forEach(this::start);
      getServer().getScheduler().runTaskTimer(this, () -> connections.forEach(this::request), 200L, 200L);
   }

   private boolean modernForwarding() {
      try {
         var config = new YamlConfiguration();
         config.loadFromString(Files.readString(Path.of("config", "paper-global.yml")));
         return config.getBoolean("proxies.velocity.enabled") && !config.getString("proxies.velocity.secret", "").isBlank();
      } catch (Exception unavailable) {
         return false;
      }
   }

   private void start(Player player) {
      Connection connection = new Connection();
      var previous = connections.put(player, connection);
      if (previous != null) previous.groups.clear();
      getServer().getScheduler().runTask(this, () -> request(player, connection));
   }

   private void request(Player player, Connection connection) {
      if (connections.get(player) != connection || !player.isConnected()) return;
      if (System.nanoTime() - connection.lastReply >= TimeUnit.SECONDS.toNanos(30)) connection.groups.clear();
      if (!player.getListeningPluginChannels().contains(RoleMessage.CHANNEL)) return;
      connection.request = UUID.randomUUID();
      player.sendPluginMessage(this, RoleMessage.CHANNEL, RoleMessage.request(connection.request));
   }

   @Override public void onPluginMessageReceived(String channel, Player player, byte[] data) {
      if (!channel.equals(RoleMessage.CHANNEL) || !player.isConnected()) return;
      Connection connection = connections.get(player);
      if (connection == null || connection.request == null) return;
      var groups = RoleMessage.received(connection.request, data);
      if (groups == null) return;
      connection.request = null;
      connection.lastReply = System.nanoTime();
      connection.groups.apply(permissions, player.getUniqueId(), groups);
   }

   @EventHandler public void join(PlayerJoinEvent event) { start(event.getPlayer()); }

   @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!(sender instanceof Player player) || args.length != 1 || !args[0].equalsIgnoreCase("status")) return false;
      Connection connection = connections.get(player);
      if (connection == null || connection.lastReply == 0
            || System.nanoTime() - connection.lastReply >= TimeUnit.SECONDS.toNanos(30)
            || !player.getListeningPluginChannels().contains(RoleMessage.CHANNEL)) {
         player.sendMessage("Your Gamorite status is unavailable. Try again shortly.");
         return true;
      }
      player.sendPluginMessage(this, RoleMessage.CHANNEL, RoleMessage.status(connection.groups.granted()));
      return true;
   }

   @Override public java.util.List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
      return args.length == 1 ? java.util.List.of("status") : java.util.List.of();
   }

   @EventHandler public void channelReady(PlayerRegisterChannelEvent event) {
      if (!RoleMessage.CHANNEL.equals(event.getChannel())) return;
      Player player = event.getPlayer();
      Connection connection = connections.get(player);
      if (connection != null) getServer().getScheduler().runTask(this, () -> request(player, connection));
   }

   @EventHandler public void quit(PlayerQuitEvent event) {
      var connection = connections.remove(event.getPlayer());
      if (connection != null) connection.groups.clear();
   }

   @Override public void onDisable() {
      connections.values().forEach(connection -> connection.groups.clear());
      connections.clear();
   }
}
