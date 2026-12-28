package dev.oceancraft.gamoritelogin;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import dev.oceancraft.shared.RoleMessage;
import dev.oceancraft.shared.SessionGroups;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.Bukkit;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/** Everyone joining the Hub or standalone server proves account ownership over HTTPS. */
public final class GamoriteLogin extends JavaPlugin implements Listener {
   private static final class Session {
      final Player player;
      final SessionGroups groups = new SessionGroups();
      BukkitTask reminder;
      int failures;
      long lastAttempt;
      boolean busy;
      String token;
      volatile GamoriteApi.Result verified;

      Session(Player player) { this.player = player; }
   }

   private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
   private final Set<String> signedIn = ConcurrentHashMap.newKeySet();
   private final GamoriteApi api = new GamoriteApi();
   private final SetupDiagnostics diagnostics = new SetupDiagnostics();
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
   private volatile Messages messages = Messages.ENGLISH;
   private String credentialCheck;
   private boolean credentialsVerified;
   private boolean diagnosing;
   private final DisplayNames names = new DisplayNames();
   private AccountStore store;
   private LuckPerms luckPerms;
   private RoleRules rules;
   private LoginOptions namePolicy = LoginOptions.NEVER;
   private LoginPage page;
   private BukkitTask prunePage;
   private BukkitTask recheckTask;
   private Runnable removeLogFilter;
   private long settingsRevision;
   private long communityId;
   private int timeoutSeconds;
   private int maxFailures;
   private boolean network;
   private String community;

   @Override
   public void onEnable() {
      saveDefaultConfig();
      store = new AccountStore(getDataFolder());
      luckPerms = LuckPermsProvider.get();
      getServer().getMessenger().registerOutgoingPluginChannel(this, RoleMessage.CHANNEL);
      network = getConfig().getBoolean("network-hub", false);
      if (new File(getDataFolder(), "network-ranks.yml").isFile()) {
         getLogger().warning("Legacy network-ranks.yml found. Review old LuckPerms grants before opening the server. No saved groups will be deleted.");
      }
      reloadAll(Bukkit.getConsoleSender());
      LogFilter.loggedIn = signedIn::contains;
      removeLogFilter = LogFilter.install(getClass().getClassLoader());
      if (removeLogFilter == null) getLogger().warning("Could not filter login commands. Set commands.log: false in spigot.yml.");
      Bukkit.getPluginManager().registerEvents(this, this);
      for (Player p : Bukkit.getOnlinePlayers()) startLogin(p);
   }

   @Override
   public void onDisable() {
      settingsRevision++;
      closePage();
      if (recheckTask != null) recheckTask.cancel();
      for (Session session : List.copyOf(sessions.values())) {
         end(session);
         tellGate(session);
         if (session.player.isConnected()) session.player.kickPlayer(legacy(session, "stopped"));
      }
      if (removeLogFilter != null) removeLogFilter.run();
      LogFilter.loggedIn = ignored -> false;
   }

   private void tellGate(Session session) {
      if (!network || !session.player.isConnected()) return;
      var result = session.verified;
      byte[] data = result == null ? RoleMessage.LOCK : RoleMessage.login(new RoleMessage.Login(
            rules.groups(result.roleIds, result.roleNames), legacy(session, "status-account"),
            legacy(session, "status-perks"), legacy(session, "status-none"), legacy(session, "signed-out")));
      session.player.sendPluginMessage(this, RoleMessage.CHANNEL, data);
   }

   @EventHandler
   public void onChannel(org.bukkit.event.player.PlayerRegisterChannelEvent event) {
      if (network && event.getChannel().equals(RoleMessage.CHANNEL)) {
         Bukkit.getScheduler().runTask(this, () -> {
            Session session = sessionOf(event.getPlayer());
            if (session != null) tellGate(session);
         });
      }
   }

   private void closePage() {
      if (prunePage != null) prunePage.cancel();
      prunePage = null;
      if (page != null) page.close();
      page = null;
   }

   private boolean reloadAll(CommandSender who) {
      settingsRevision++;
      diagnosing = false;
      credentialsVerified = false;
      credentialCheck = "FAIL Credentials — check credentials.yml, config.yml and startup messages.";
      api.setCredentials(null, null);
      rules = null;
      closePage();
      if (recheckTask != null) recheckTask.cancel();
      for (Session session : sessions.values()) session.busy = false;
      var messageFile = new File(getDataFolder(), "messages.yml");
      if (!messageFile.exists()) saveResource("messages.yml", false);
      try {
         messages = Messages.load(messageFile.toPath());
      } catch (IOException | IllegalArgumentException | org.bukkit.configuration.InvalidConfigurationException invalid) {
         who.sendMessage("[GamoriteLogin] Invalid messages.yml. Keeping previous text or bundled defaults.");
      }
      reloadConfig();
      FileConfiguration c = getConfig();
      String origin = c.getString("login-origin", "").trim();
      timeoutSeconds = Math.max(30, c.getInt("login-timeout-seconds", 120));
      maxFailures = Math.max(1, c.getInt("max-failed-logins", 5));
      communityId = c.getLong("community-id", 0);
      community = c.getString("community", "").trim();
      if (!community.matches("[A-Za-z0-9_-]{1,100}")) community = "";
      if (network != c.getBoolean("network-hub", false)) {
         who.sendMessage("[GamoriteLogin] Restart Paper to change network-hub. New logins are locked.");
         return false;
      }
      try {
         rules = RoleRules.read(c);
         store.load();
      } catch (IOException | IllegalArgumentException problem) {
         who.sendMessage("[GamoriteLogin] Check accounts.yml for conflicting or damaged entries and config.yml for invalid groups. New logins are locked.");
         return false;
      }
      var cred = new YamlConfiguration();
      try {
         cred.load(new File(getDataFolder(), "credentials.yml"));
      } catch (IOException | org.bukkit.configuration.InvalidConfigurationException problem) {
         who.sendMessage("[GamoriteLogin] Check credentials.yml. New logins are locked.");
         return false;
      }
      String id = cred.getString("client-id", "").trim();
      String secret = cred.getString("client-secret", "").trim();
      credentialCheck = SetupDiagnostics.credentials(id, secret);
      if (id.isEmpty() || secret.isEmpty() || id.startsWith("PASTE_") || secret.startsWith("PASTE_")) {
         who.sendMessage("[GamoriteLogin] Set client-id and client-secret in credentials.yml. New logins are locked.");
         return false;
      }
      api.setCredentials(id, secret);
      try {
         namePolicy = LoginOptions.read(cred.get("override_username", false));
         int port = c.getInt("login-port", 18765);
         if (port < 1 || port > 65535) throw new IllegalArgumentException();
         page = new LoginPage(origin, port, namePolicy, System::currentTimeMillis, messages);
         prunePage = Bukkit.getScheduler().runTaskTimer(this, page::prune, 20L, 20L);
      } catch (IOException | IllegalArgumentException problem) {
         who.sendMessage("[GamoriteLogin] Check HTTPS login-origin, login-port and override_username. Login page: LOCKED");
         return false;
      }
      int seconds = c.getInt("recheck-roles-seconds", 300);
      if (seconds > 0) {
         long ticks = Math.max(seconds, 5) * 20L;
         recheckTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Session session : sessions.values()) refreshRoles(session);
         }, ticks, ticks);
      }
      who.sendMessage("[GamoriteLogin] " + store.size() + " reserved names. Gamorite connection: set. Login page: ready");
      return true;
   }

   private Session sessionOf(Player player) {
      Session session = sessions.get(player.getUniqueId());
      return session != null && session.player == player ? session : null;
   }

   private boolean current(Session session, long revision) {
      Player player = session.player;
      return isEnabled() && revision == settingsRevision && sessionOf(player) == session
            && player.isConnected() && Bukkit.getPlayer(player.getUniqueId()) == player;
   }

   private void end(Session session) {
      Player player = session.player;
      if (!sessions.remove(player.getUniqueId(), session)) return;
      signedIn.remove(player.getName());
      session.verified = null;
      session.token = null;
      if (session.reminder != null) session.reminder.cancel();
      if (page != null) page.cancel(player);
      names.clear(player);
      session.groups.clear();
   }

   private void disconnect(Session session, String reason) {
      end(session);
      tellGate(session);
      session.player.kickPlayer(reason);
   }

   @EventHandler(priority = EventPriority.LOW)
   public void onSpelling(AsyncPlayerPreLoginEvent e) {
      if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
      var bound = store.byName(e.getName());
      if (bound != null && !bound.displayName.equals(e.getName())) {
         e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, LEGACY.serialize(messages.chat("wrong-spelling", e.getName(), "", timeoutSeconds)));
      }
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onJoin(PlayerJoinEvent event) { startLogin(event.getPlayer()); }

   private void startLogin(Player p) {
      var previous = sessions.get(p.getUniqueId());
      if (previous != null) end(previous);
      Session session = new Session(p);
      sessions.put(p.getUniqueId(), session);
      tellGate(session);
      p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
      long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
      session.reminder = Bukkit.getScheduler().runTaskTimer(this, () -> {
         if (sessionOf(p) != session || !p.isConnected() || session.verified != null) {
            session.reminder.cancel();
         } else if (System.currentTimeMillis() >= deadline) {
            disconnect(session, legacy(session, "timeout"));
         } else {
            p.sendTitle(legacy(session, "title"), legacy(session, page == null ? "unavailable-title" : "subtitle"), 0, 70, 10);
         }
      }, 1L, 60L);
      Bukkit.getScheduler().runTaskLater(this, () -> {
         if (sessionOf(p) != session || !p.isConnected() || session.verified != null) return;
         if (page == null || store.broken()) {
            send(session, "unavailable");
            return;
         }
         send(session, namePolicy == LoginOptions.OPTIONAL ? "optional-instructions" : "instructions");
         send(session, "safety");
      }, 10L);
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onQuit(PlayerQuitEvent event) {
      var session = sessionOf(event.getPlayer());
      if (session != null) end(session);
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (sender == Bukkit.getConsoleSender() && command.getName().equals("gamorite")) return manage(sender, args);
      if (!(sender instanceof Player player)) return true;
      var session = sessionOf(player);
      if (session == null) return true;
      switch (command.getName()) {
         case "login" -> { return login(session, args); }
         case "unlink" -> {
            if (args.length != 0) return false;
            disconnect(session, legacy(session, "signed-out"));
         }
         case "gamorite" -> {
            if (args.length == 1 && args[0].equalsIgnoreCase("status")) {
               status(session);
            } else if (args.length != 0) {
               send(session, "status-usage");
            } else {
               send(session, "help");
               String link = "https://gamorite.gg" + (community.isEmpty() ? "" : "/community/" + community);
               player.sendMessage(message(session, "help-link").clickEvent(ClickEvent.openUrl(link)));
            }
         }
      }
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
      if (sender == Bukkit.getConsoleSender() && command.getName().equals("gamorite") && args.length == 1) {
         return List.of("doctor", "info", "refresh", "release", "reload", "roles");
      }
      if (command.getName().equals("gamorite") && args.length == 1) return List.of("status");
      if (command.getName().equals("login") && args.length == 1) {
         return namePolicy == LoginOptions.OPTIONAL ? List.of("confirm", "-o") : List.of("confirm");
      }
      return List.of();
   }

   private boolean login(Session session, String[] args) {
      Player p = session.player;
      if (session.verified != null) {
         send(session, "already-signed-in");
         return true;
      }
      if (!LoginOptions.validCommand(args)) {
         send(session, "invalid-command");
         return true;
      }
      if (page == null || store.broken() || !api.ready()) {
         send(session, "unavailable");
         return true;
      }
      if (session.busy) {
         send(session, "busy");
         return true;
      }
      if (args.length < 2) {
         String url = page.start(p, p.getName(), args.length == 1, timeoutSeconds * 1000L);
         if (url == null) {
            send(session, "retry");
            return true;
         }
         p.sendMessage(message(session, "login-link")
               .clickEvent(ClickEvent.openUrl(url)));
         return true;
      }
      long now = System.currentTimeMillis();
      if (now - session.lastAttempt < 4000) {
         send(session, "retry");
         return true;
      }
      LoginPage.Submission submitted = page.take(p, args[1]);
      if (submitted == null) {
         send(session, "invalid-code");
         return true;
      }
      session.lastAttempt = now;
      session.busy = true;
      send(session, "checking");
      long revision = settingsRevision;
      api.verify(submitted.token).thenAccept(result -> onMainThread(() -> {
         if (!current(session, revision)) return;
         session.busy = false;
         handleResult(session, result, submitted);
      }));
      return true;
   }

   private void onMainThread(Runnable action) {
      if (!isEnabled()) return;
      try {
         Bukkit.getScheduler().runTask(this, action);
      } catch (org.bukkit.plugin.IllegalPluginAccessException disabled) {
         // Shutdown cancelled this request.
      }
   }

   private void handleResult(Session session, GamoriteApi.Result result, LoginPage.Submission submitted) {
      Player p = session.player;
      if (result.status != GamoriteApi.Status.VERIFIED) {
         switch (result.status) {
            case INVALID -> fail(session, "invalid-token");
            case SUBSCRIPTION_REQUIRED -> send(session, "subscription");
            case RATE_LIMITED -> send(session, "api-busy");
            default -> send(session, "api-unavailable");
         }
         return;
      }
      if (communityId > 0 && result.communityId != communityId) {
         fail(session, "wrong-community");
         return;
      }
      var reservation = store.byName(p.getName());
      var owner = store.byUser(result.userId);
      if (store.broken() || (reservation != null && (!reservation.displayName.equals(p.getName()) || reservation != owner))
            || (owner != null && owner != reservation)) {
         fail(session, "wrong-account");
         return;
      }
      if (reservation == null) {
         try {
            store.claim(p.getName(), result.userId);
         } catch (IOException error) {
            send(session, "save-failed");
            return;
         }
      }
      credentialsVerified = true;
      session.token = submitted.token;
      session.reminder.cancel();
      p.removePotionEffect(PotionEffectType.BLINDNESS);
      p.resetTitle();
      names.login(p, namePolicy, submitted.override, result.username);
      apply(session, result);
      if (session.verified != null) {
         signedIn.add(p.getName());
         send(session, "signed-in");
      }
   }

   private void fail(Session session, String reason) {
      send(session, reason);
      if (++session.failures >= maxFailures) disconnect(session, legacy(session, "attempts"));
   }

   private void apply(Session session, GamoriteApi.Result result) {
      var groups = rules.groups(result.roleIds, result.roleNames);
      if (groups.size() > RoleMessage.MAX_GROUPS) {
         disconnect(session, legacy(session, "too-many-groups"));
         return;
      }
      session.groups.apply(luckPerms, session.player.getUniqueId(), groups);
      session.verified = result;
      tellGate(session);
   }

   private void refreshRoles(Session session) {
      var previous = session.verified;
      if (previous == null || session.busy || session.token == null || page == null) return;
      long revision = settingsRevision;
      session.busy = true;
      api.verify(session.token).thenAccept(result -> onMainThread(() -> {
         if (!current(session, revision) || session.verified != previous) return;
         session.busy = false;
         if (result.status == GamoriteApi.Status.VERIFIED && result.userId.equals(previous.userId)
               && result.communityId == previous.communityId && (communityId == 0 || communityId == result.communityId)) {
            credentialsVerified = true;
            names.refresh(session.player, namePolicy, result.username);
            apply(session, result);
         } else if (result.status != GamoriteApi.Status.UNAVAILABLE && result.status != GamoriteApi.Status.RATE_LIMITED) {
            disconnect(session, legacy(session, "expired"));
         }
      }));
   }

   // Only the local server console has maintenance commands. Operators play by the same rules as everyone else.
   private boolean manage(CommandSender console, String[] args) {
      String operation = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
      if (operation.equals("doctor") && args.length == 1) {
         doctor(console);
      } else if (operation.equals("reload") && args.length == 1) {
         long previousCommunity = communityId;
         boolean loaded = reloadAll(console);
         for (var session : List.copyOf(sessions.values())) {
            if (session.verified == null) continue;
            var owner = store.byName(session.player.getName());
            if (!loaded || previousCommunity != communityId || owner == null || !owner.userId.equals(session.verified.userId)) {
               disconnect(session, legacy(session, "settings-changed"));
               continue;
            }
            names.refresh(session.player, namePolicy, session.verified.username);
            apply(session, session.verified);
            refreshRoles(session);
         }
      } else if (operation.equals("roles") && args.length == 1) {
         console.sendMessage(rules == null ? "Check config.yml." : "Role mappings " + rules.mappings()
               + " | linked group " + rules.linked() + " | match names " + rules.matchNames());
      } else if (operation.equals("info") && args.length == 2) {
         var account = store.byName(args[1]);
         var player = Bukkit.getPlayerExact(args[1]);
         var session = player == null ? null : sessionOf(player);
         console.sendMessage(account == null ? "No reserved name." : "Reserved name " + account.displayName + " | Gamorite ID " + account.userId);
         if (session != null && session.verified != null) {
            console.sendMessage("Verified role IDs " + session.verified.roleIds + " | names " + session.verified.roleNames
                  + " | groups added here " + session.groups.granted());
         }
      } else if (operation.equals("refresh") && args.length == 2) {
         for (Session session : sessions.values()) {
            if (args[1].equalsIgnoreCase("all") || args[1].equalsIgnoreCase(session.player.getName())) refreshRoles(session);
         }
      } else if (operation.equals("release") && args.length == 3 && args[2].equals("confirm")) {
         var account = store.byName(args[1]);
         if (account == null || store.broken()) {
            console.sendMessage("No available reservation for that name.");
         } else if (Bukkit.getPlayerExact(account.displayName) != null) {
            console.sendMessage("Disconnect the player first.");
         } else {
            try {
               store.remove(account.displayName);
               console.sendMessage("Released the name " + account.displayName + ". The next verified login may claim it.");
            } catch (IOException error) {
               console.sendMessage("Could not release the name. Check accounts.yml.");
            }
         }
      } else {
         console.sendMessage("gamorite doctor | reload | roles | info <name> | refresh <name|all> | release <name> confirm");
      }
      return true;
   }

   // ---- freeze everything until logged in --------------------------------------------------------

   private boolean frozen(Entity e) {
      if (!(e instanceof Player p)) return false;
      var session = sessionOf(p);
      return session == null || session.verified == null;
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onMove(PlayerMoveEvent e) {
      if (!frozen(e.getPlayer())) return;
      Location f = e.getFrom(), t = e.getTo();
      if (t == null || (f.getX() == t.getX() && f.getY() == t.getY() && f.getZ() == t.getZ())) return;
      Location back = f.clone();
      back.setYaw(t.getYaw());
      back.setPitch(t.getPitch());
      e.setTo(back);
   }

   @SuppressWarnings("deprecation")
   @EventHandler(priority = EventPriority.LOWEST)
   public void onChat(AsyncPlayerChatEvent e) {
      if (frozen(e.getPlayer())) {
         e.setCancelled(true);
         e.getPlayer().sendMessage(messages.chat("login-first", e.getPlayer().getName(), "", timeoutSeconds));
      }
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onCommand(PlayerCommandPreprocessEvent e) {
      if (!frozen(e.getPlayer())) return;
      String command = e.getMessage().split(" ", 2)[0].toLowerCase(Locale.ROOT);
      if (command.startsWith("/gamoritelogin:")) command = "/" + command.substring("/gamoritelogin:".length());
      if (command.equals("/login") || command.equals("/gamorite") || command.equals("/gamoritelinks") || command.equals("/unlink")) return;
      e.setCancelled(true);
      e.getPlayer().sendMessage(messages.chat("login-first", e.getPlayer().getName(), "", timeoutSeconds));
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onInteract(PlayerInteractEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onInteractEntity(PlayerInteractEntityEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onDrop(PlayerDropItemEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onPickup(EntityPickupItemEvent e) {
      if (frozen(e.getEntity())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onSwap(PlayerSwapHandItemsEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onClick(InventoryClickEvent e) {
      if (frozen(e.getWhoClicked())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onOpen(InventoryOpenEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onBreak(BlockBreakEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onPlace(BlockPlaceEvent e) {
      if (frozen(e.getPlayer())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onDamage(EntityDamageEvent e) {
      if (frozen(e.getEntity())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onHit(EntityDamageByEntityEvent e) {
      if (frozen(e.getDamager())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onTarget(EntityTargetEvent e) {
      if (frozen(e.getTarget())) e.setCancelled(true);
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onHunger(FoodLevelChangeEvent e) {
      if (frozen(e.getEntity())) e.setCancelled(true);
   }

   private Component message(Session session, String key) {
      var verified = session.verified;
      return messages.chat(key, session.player.getName(), verified == null ? "" : verified.username, timeoutSeconds);
   }

   private String legacy(Session session, String key) {
      return LEGACY.serialize(message(session, key));
   }

   private void send(Session session, String key) {
      session.player.sendMessage(message(session, key));
   }

   private void status(Session session) {
      if (session.verified == null) {
         send(session, "status-offline");
         return;
      }
      send(session, "status-account");
      Set<String> groups = session.groups.granted();
      session.player.sendMessage(message(session, "status-perks").append(Component.space())
            .append(groups.isEmpty() ? message(session, "status-none") : Component.text(String.join(", ", new java.util.TreeSet<>(groups)))));
   }

   private void doctor(CommandSender console) {
      if (diagnosing) {
         console.sendMessage("[GamoriteLogin] Diagnostics are already running.");
         return;
      }
      long revision = settingsRevision;
      diagnosing = true;
      console.sendMessage("[GamoriteLogin] Checking the current configuration…");
      console.sendMessage(credentialCheck);
      console.sendMessage(SetupDiagnostics.groups(rules, group -> luckPerms.getGroupManager().getGroup(group) != null));
      var connection = api.checkConnection();
      var https = diagnostics.https(page);
      java.util.concurrent.CompletableFuture.allOf(connection, https).whenComplete((ignored, error) -> onMainThread(() -> {
         if (revision != settingsRevision) return;
         diagnosing = false;
         if (error != null) {
            console.sendMessage("FAIL Network checks did not finish. Check outbound HTTPS.");
            return;
         }
         console.sendMessage(SetupDiagnostics.apiResult(connection.join(), api.ready(), credentialsVerified));
         console.sendMessage(https.join());
      }));
   }
}
