package dev.oceancraft.shared;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.metadata.NodeMetadataKey;
import net.luckperms.api.node.types.InheritanceNode;

/** Owned by one Paper connection. Changes only the user's transient LuckPerms data. */
public final class SessionGroups {
   private static final NodeMetadataKey<UUID> OWNER = NodeMetadataKey.of("gamorite-session", UUID.class);
   private final UUID marker = UUID.randomUUID();
   private User user;

   public void apply(LuckPerms permissions, UUID playerId, Set<String> wanted) {
      User current = permissions.getUserManager().getUser(playerId);
      if (user != current) clear();
      if (current == null) return;
      user = current;
      user.transientData().clear(node -> node instanceof InheritanceNode group
            && node.getMetadata(OWNER).filter(marker::equals).isPresent()
            && (!wanted.contains(group.getGroupName()) || permissions.getGroupManager().getGroup(group.getGroupName()) == null));
      Set<String> added = granted();
      for (String name : wanted) {
         if (added.contains(name) || !RoleMessage.validGroup(name) || permissions.getGroupManager().getGroup(name) == null) continue;
         var builder = permissions.getNodeBuilderRegistry().forInheritance().group(name);
         builder.withMetadata(OWNER, marker);
         user.transientData().add(builder.build());
      }
   }

   public Set<String> granted() {
      if (user == null) return Set.of();
      Set<String> active = new HashSet<>();
      for (var node : user.transientData().toCollection()) {
         if (node instanceof InheritanceNode group && node.getMetadata(OWNER).filter(marker::equals).isPresent()) {
            active.add(group.getGroupName());
         }
      }
      return Set.copyOf(active);
   }

   public void clear() {
      if (user != null) {
         user.transientData().clear(node -> node.getMetadata(OWNER).filter(marker::equals).isPresent());
         user = null;
      }
   }
}
