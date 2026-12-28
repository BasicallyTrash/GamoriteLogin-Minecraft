package dev.oceancraft.gate;

import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import dev.oceancraft.shared.RoleMessage;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import java.util.Map;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

/**
 * The network runs in offline mode, so the Gamorite login on the Hub is what proves who a player is. Velocity's own
 * /server command never reaches the Hub, so the check has to be here: nobody leaves the Hub until the Hub says so.
 * Everything is refused by default. A login belongs to one connection and is forgotten when it closes.
 */
public final class OceanCraftGate {
   static final String HUB = "hub";
   static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from(RoleMessage.CHANNEL);

   private final ProxyServer proxy;
   private final Logger log;
   /** By identity: a second connection using the same name must never share or clear the first one's login. */
   private final Map<Player, RoleMessage.Login> loggedIn = Collections.synchronizedMap(new IdentityHashMap<>());
   private static final LegacyComponentSerializer CHAT = LegacyComponentSerializer.legacySection();

   @Inject
   public OceanCraftGate(ProxyServer proxy, Logger log) {
      this.proxy = proxy;
      this.log = log;
   }

   @Subscribe
   public void onStart(ProxyInitializeEvent e) {
      this.proxy.getChannelRegistrar().register(CHANNEL);
      if (this.proxy.getServer(HUB).isEmpty()) {
         this.log.error("There is no server called '{}' in velocity.toml, so nobody can log in or play.", HUB);
      }
      this.proxy.getCommandManager().register(this.proxy.getCommandManager().metaBuilder("hub").aliases("lobby").plugin(this).build(), (SimpleCommand) c -> {
         if (c.source() instanceof Player p) {
            this.toHub(p);
         }
      });
      this.proxy.getCommandManager().register(this.proxy.getCommandManager().metaBuilder("unlink").plugin(this).build(), (SimpleCommand) command -> {
         if (!(command.source() instanceof Player player)) return;
         if (command.arguments().length != 0) {
            player.sendMessage(Component.text("Use /unlink to end your own session."));
            return;
         }
         RoleMessage.Login login = loggedIn.remove(player);
         player.disconnect(login == null ? Component.text("Signed out.") : CHAT.deserialize(login.signedOut()));
      });
      this.log.info("Login gate on: players stay on '{}' until they have logged in.", HUB);
   }

   private void toHub(Player p) {
      if (p.getCurrentServer().map(s -> s.getServerInfo().getName().equals(HUB)).orElse(false)) {
         p.sendMessage(Component.text("You're already on the Hub.", NamedTextColor.GRAY));
         return;
      }
      // A Hub that is switched off ends in an error instead of a result, so both have to be answered.
      this.proxy.getServer(HUB).ifPresent(hub -> p.createConnectionRequest(hub).connect().whenComplete((r, err) -> {
         if (r != null && r.getStatus() == ConnectionRequestBuilder.Status.CONNECTION_IN_PROGRESS) {
            p.sendMessage(Component.text("You're already changing servers. One moment.", NamedTextColor.GRAY));
         } else if (r == null || !r.isSuccessful()) {
            p.sendMessage(Component.text("The Hub isn't available right now. Try again in a minute.", NamedTextColor.RED));
         }
      }));
   }

   @Subscribe(order = PostOrder.FIRST)
   public void onMessage(PluginMessageEvent e) {
      if (!e.getIdentifier().equals(CHANNEL)) {
         return;
      }
      e.setResult(PluginMessageEvent.ForwardResult.handled()); // never passed on, in either direction
      if (!(e.getSource() instanceof ServerConnection from)) return;
      Player player = from.getPlayer();
      if (player.getCurrentServer().orElse(null) != from) return;
      if (from.getServerInfo().getName().equals(HUB)) {
         RoleMessage.Login login = RoleMessage.login(e.getData());
         if (login == null) {
            loggedIn.remove(player);
         } else if (loggedIn.put(player, login) == null) {
            log.info("{} logged in on the Hub", player.getUsername());
         }
         return;
      }
      // A backend only receives the groups for the player carrying this request.
      RoleMessage.Login login = loggedIn.get(player);
      if (login == null) return;
      Set<String> local = RoleMessage.status(e.getData());
      if (local != null) {
         if (!login.groups().containsAll(local)) return;
         player.sendMessage(CHAT.deserialize(login.account()));
         player.sendMessage(CHAT.deserialize(login.perksLabel()).append(Component.space())
               .append(local.isEmpty() ? CHAT.deserialize(login.empty()) : Component.text(String.join(", ", new java.util.TreeSet<>(local)))));
         return;
      }
      byte[] response = RoleMessage.reply(e.getData(), login.groups());
      if (response != null) from.sendPluginMessage(CHANNEL, response);
   }

   @Subscribe
   public void connected(ServerConnectedEvent event) {
      if (event.getServer().getServerInfo().getName().equals(HUB)) loggedIn.remove(event.getPlayer());
   }

   /** Check the final destination after ordinary routing plugins. */
   @Subscribe(order = PostOrder.LAST)
   public void onConnect(ServerPreConnectEvent e) {
      var to = e.getResult().getServer();
      if (to.isEmpty() || to.get().getServerInfo().getName().equals(HUB) || this.loggedIn.containsKey(e.getPlayer())) {
         return;
      }
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      e.getPlayer().sendMessage(Component.text("Log in on the Hub first: ", NamedTextColor.RED).append(Component.text("/login", NamedTextColor.WHITE)));
   }

   /**
    * Velocity's own commands (/skin, /server ...) never reach the Hub, so the Hub's login can't refuse them. Before login,
    * the Hub handles the small list of player commands allowed while waiting.
    */
   @Subscribe(order = PostOrder.LAST)
   public void onCommand(CommandExecuteEvent e) {
      if (e.getCommandSource() instanceof Player p && !this.loggedIn.containsKey(p) && e.getResult().isAllowed()) {
         e.setResult(CommandExecuteEvent.CommandResult.forwardToServer());
      }
   }

   /** Velocity already moves players to the Hub when their server stops; this only says so kindly. Real kicks keep their reason. */
   @Subscribe
   public void onKicked(KickedFromServerEvent e) {
      if (!(e.getResult() instanceof KickedFromServerEvent.RedirectPlayer to)) {
         return;
      }
      String why = e.getServerKickReason().map(PlainTextComponentSerializer.plainText()::serialize).orElse("");
      if (why.isBlank() || why.contains("Server closed") || why.contains("multiplayer.disconnect.server_shutdown") || why.toLowerCase().contains("restart")) {
         e.setResult(KickedFromServerEvent.RedirectPlayer.create(to.getServer(),
               Component.text("That server is restarting, so you're back on the Hub. It should be up again in a minute.", NamedTextColor.YELLOW)));
      }
   }

   @Subscribe
   public void onLeave(DisconnectEvent e) {
      this.loggedIn.remove(e.getPlayer());
   }
}
