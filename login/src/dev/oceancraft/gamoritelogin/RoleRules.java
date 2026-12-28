package dev.oceancraft.gamoritelogin;

import dev.oceancraft.shared.RoleMessage;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/** The server owner chooses the effects of verified roles. Manually assigned groups stay independent. */
record RoleRules(String linked, Map<String, String> mappings, boolean matchNames) {
   static RoleRules read(ConfigurationSection config) {
      var section = config.getConfigurationSection("role-groups");
      Map<String, String> mappings = new HashMap<>();
      if (section != null) {
         for (String key : section.getKeys(false)) {
            mappings.put(key.toLowerCase(Locale.ROOT), group(section.getString(key, "")));
         }
      }
      return new RoleRules(group(config.getString("linked-group", "")), Map.copyOf(mappings),
            config.getBoolean("auto-match-role-names", false));
   }

   private static String group(String value) {
      String group = value.trim().toLowerCase(Locale.ROOT);
      if (!group.isEmpty() && !RoleMessage.validGroup(group)) throw new IllegalArgumentException("Invalid LuckPerms group");
      return group;
   }

   Set<String> groups(List<String> roleIds, List<String> names) {
      Set<String> result = new HashSet<>();
      if (!linked.isEmpty()) result.add(linked);
      for (String id : roleIds) {
         String group = mappings.get(id);
         if (group != null && !group.isEmpty()) result.add(group);
      }
      for (String name : names) {
         String key = name.toLowerCase(Locale.ROOT);
         String group = mappings.getOrDefault(key, matchNames ? key : "");
         if (RoleMessage.validGroup(group)) result.add(group);
      }
      return Set.copyOf(result);
   }
}
