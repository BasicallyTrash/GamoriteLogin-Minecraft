package dev.oceancraft.gamoritelogin;

import java.util.IdentityHashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/** Presentation only. Never edit a profile, UUID, account binding or scoreboard team. */
final class DisplayNames {
   private record Original(Component chat, Component tab, Component applied) {}
   private final Map<Player, Original> saved = new IdentityHashMap<>();
   private final Map<Player, Boolean> choices = new IdentityHashMap<>();

   void login(Player player, LoginOptions policy, boolean requested, String verifiedName) {
      choices.put(player, requested);
      refresh(player, policy, verifiedName);
   }

   void refresh(Player player, LoginOptions policy, String verifiedName) {
      if (!choices.containsKey(player)) return;
      String name = policy.visibleName(choices.get(player), verifiedName);
      if (name == null || name.equals(player.getName())) {
         restore(player);
         return;
      }
      Component alias = Component.text(name).hoverEvent(Component.text("Minecraft: " + player.getName()));
      Original old = saved.get(player);
      if (old != null && old.applied().equals(alias)) return;
      restore(player);
      saved.put(player, new Original(player.displayName(), player.playerListName(), alias));
      player.displayName(alias);
      player.playerListName(alias);
   }

   private void restore(Player player) {
      Original old = saved.remove(player);
      if (old == null) return;
      if (old.applied().equals(player.displayName())) player.displayName(old.chat());
      if (old.applied().equals(player.playerListName())) player.playerListName(old.tab());
   }

   void clear(Player player) {
      choices.remove(player);
      restore(player);
   }

   void clearAll() {
      for (Player p : java.util.List.copyOf(choices.keySet())) clear(p);
   }
}
