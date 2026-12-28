package dev.oceancraft.gamoritelogin;

import dev.oceancraft.shared.RoleMessage;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;

final class SessionTest {
   static void run(File folder) throws Exception {
      var config = YamlConfiguration.loadConfiguration(new File("login/res/config.yml"));
      var defaults = RoleRules.read(config);
      T.ok("no automatic staff grants by default", defaults.groups(List.of("123"), List.of("admin", "guardian")).isEmpty());
      config.set("role-groups.123", "vip");
      config.set("role-groups.supporter", "vip");
      var rules = RoleRules.read(config);
      T.ok("server maps a verified ID", rules.groups(List.of("123"), List.of()).equals(Set.of("vip")));
      T.ok("server maps names explicitly and deduplicates", rules.groups(List.of("123"), List.of("Supporter")).equals(Set.of("vip")));
      T.ok("empty role response cannot carry forward previous grants", rules.groups(List.of(), List.of()).isEmpty());
      T.ok("unknown roles grant nothing", rules.groups(List.of("789"), List.of("staff")).isEmpty());
      config.set("linked-group", "member");
      config.set("auto-match-role-names", true);
      var optedIn = RoleRules.read(config);
      T.ok("explicit linked group works for zero roles", optedIn.groups(List.of(), List.of()).equals(Set.of("member")));
      T.ok("optional name matching remains available", optedIn.groups(List.of(), List.of("Legend")).equals(Set.of("member", "legend")));
      config.set("role-groups.legend", "");
      T.ok("explicit ignore beats name matching", RoleRules.read(config).groups(List.of(), List.of("Legend")).equals(Set.of("member")));

      var selected = Set.of("vip", "member");
      T.ok("Hub group list round-trips", RoleMessage.groups(RoleMessage.grant(selected)).equals(selected));
      T.ok("verified empty set differs from logged out",
            RoleMessage.groups(RoleMessage.grant(Set.of())).isEmpty() && RoleMessage.groups(RoleMessage.LOCK) == null);
      UUID current = UUID.randomUUID();
      byte[] reply = RoleMessage.reply(RoleMessage.request(current), selected);
      T.ok("backend reply is bound to the requesting connection", selected.equals(RoleMessage.received(current, reply))
            && RoleMessage.received(UUID.randomUUID(), reply) == null);
      T.ok("incomplete state grants nothing", RoleMessage.groups(new byte[0]) == null && RoleMessage.received(current, new byte[2]) == null);
      T.ok("requests cannot be mistaken for grants", RoleMessage.groups(RoleMessage.request(current)) == null);
      T.ok("receiver cannot set a mapping", RoleMessage.reply(RoleMessage.grant(selected), selected) == null);
      var db = new AccountStore(folder);
      Files.deleteIfExists(folder.toPath().resolve("accounts.yml"));
      db.load();
      db.claim("Steve", "45");
      var reloaded = new AccountStore(folder);
      reloaded.load();
      T.ok("name reservation survives restart", reloaded.byName("STEVE") == reloaded.byUser("45")
            && reloaded.byName("Steve").displayName.equals("Steve"));
      T.ok("no key needed for the ID-only file", !Files.exists(folder.toPath().resolve("token.key")));
      String raw = Files.readString(folder.toPath().resolve("accounts.yml"));
      T.ok("new reservations contain no session details", !raw.contains("token:") && !raw.contains("ip:")
            && !raw.contains("roles:") && !raw.contains("last-login"));
      for (String[] claim : new String[][]{{"Steve", "46"}, {"Alex", "45"}}) {
         try {
            reloaded.claim(claim[0], claim[1]);
            T.ok("no automatic transfer", false);
         } catch (java.io.IOException refusal) {
            T.ok("no automatic transfer", Files.readString(folder.toPath().resolve("accounts.yml")).equals(raw));
         }
      }
      reloaded.remove("Steve");
      db.load();
      T.ok("owner release survives restart", db.size() == 0 && db.byUser("45") == null);
   }
}
