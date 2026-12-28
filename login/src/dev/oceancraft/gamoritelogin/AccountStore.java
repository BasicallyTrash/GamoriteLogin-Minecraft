package dev.oceancraft.gamoritelogin;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Persistent name reservations. Login state, tokens and roles only belong to a live connection. */
final class AccountStore {
   static final class Account {
      final String displayName;
      final String userId;

      Account(String displayName, String userId) {
         this.displayName = displayName;
         this.userId = userId;
      }
   }

   private static final Set<String> LEGACY = Set.of("ip", "last-login", "token", "roles", "role-names", "gamorite-name");
   private final Path file;
   // Pre-login spelling checks run off-thread. Publish only complete snapshots.
   private volatile Map<String, Account> byName = Map.of();
   private Map<String, Account> byUser = Map.of();
   private volatile boolean broken = true;

   AccountStore(File folder) {
      file = folder.toPath().resolve("accounts.yml");
   }

   void load() throws IOException {
      broken = true;
      Map<String, Account> names = new HashMap<>();
      Map<String, Account> users = new HashMap<>();
      boolean migrate = false;
      if (Files.exists(file)) {
         var yaml = new YamlConfiguration();
         String data = Files.readString(file);
         if (data.isBlank()) throw damaged();
         try {
            yaml.loadFromString(data);
         } catch (InvalidConfigurationException error) {
            throw damaged();
         }
         var entries = yaml.getConfigurationSection("accounts");
         // Older builds wrote just the managed header after removing the last account.
         if (entries == null && !(yaml.getKeys(false).isEmpty() && data.strip().startsWith("# Minecraft name -> Gamorite account."))) {
            throw damaged();
         }
         if (entries != null) {
            if (yaml.getKeys(false).size() != 1) throw damaged();
            for (String key : entries.getKeys(false)) {
               var entry = entries.getConfigurationSection(key);
               if (entry == null) throw damaged();
               String name = entry.getString("name", key);
               String userId = entry.getString("gamorite-id", "");
               if (!name.matches("[A-Za-z0-9_]{1,16}") || !name.equalsIgnoreCase(key)
                     || !userId.matches("[1-9][0-9]{0,15}")) throw damaged();
               for (String field : entry.getKeys(false)) {
                  if (LEGACY.contains(field)) migrate = true;
                  else if (!field.equals("name") && !field.equals("gamorite-id")) throw damaged();
               }
               Account account = new Account(name, userId);
               if (names.put(name.toLowerCase(Locale.ROOT), account) != null || users.put(userId, account) != null) throw damaged();
            }
         }
      }
      if (migrate) write(names);
      byUser = Map.copyOf(users);
      byName = Map.copyOf(names);
      broken = false;
   }

   private IOException damaged() {
      return new IOException("Invalid or conflicting account data. Restore accounts.yml and run gamorite reload.");
   }

   boolean broken() { return broken; }
   Account byName(String name) { return byName.get(name.toLowerCase(Locale.ROOT)); }
   Account byUser(String id) { return byUser.get(id); }
   int size() { return byName.size(); }

   void claim(String name, String userId) throws IOException {
      String key = name.toLowerCase(Locale.ROOT);
      if (broken || byName.containsKey(key) || byUser.containsKey(userId)
            || !name.matches("[A-Za-z0-9_]{1,16}") || !userId.matches("[1-9][0-9]{0,15}")) throw damaged();
      Map<String, Account> names = new HashMap<>(byName);
      Map<String, Account> users = new HashMap<>(byUser);
      Account account = new Account(name, userId);
      names.put(key, account);
      users.put(userId, account);
      write(names);
      byUser = Map.copyOf(users);
      byName = Map.copyOf(names);
   }

   Account remove(String name) throws IOException {
      if (broken) throw damaged();
      Map<String, Account> names = new HashMap<>(byName);
      Map<String, Account> users = new HashMap<>(byUser);
      Account previous = names.remove(name.toLowerCase(Locale.ROOT));
      if (previous == null) return null;
      users.remove(previous.userId);
      write(names);
      byUser = Map.copyOf(users);
      byName = Map.copyOf(names);
      return previous;
   }

   void save() throws IOException {
      if (!broken) write(byName);
   }

   private void write(Map<String, Account> names) throws IOException {
      var yaml = new YamlConfiguration();
      yaml.options().setHeader(List.of("Minecraft name reservations. Managed by GamoriteLogin."));
      var accounts = yaml.createSection("accounts");
      for (String key : names.keySet().stream().sorted().toList()) {
         Account account = names.get(key);
         var section = accounts.createSection(key);
         section.set("name", account.displayName);
         section.set("gamorite-id", account.userId);
      }
      Path temp = Files.createTempFile(file.getParent(), "accounts.yml.", ".tmp");
      try {
         Files.writeString(temp, yaml.saveToString());
         try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
         }
      } finally {
         Files.deleteIfExists(temp);
      }
   }
}
