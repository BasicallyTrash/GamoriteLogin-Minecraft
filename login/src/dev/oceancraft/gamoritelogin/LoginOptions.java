package dev.oceancraft.gamoritelogin;

import java.util.Locale;

/** The same owner policy applies to command and browser choices. */
enum LoginOptions {
   NEVER, ALWAYS, OPTIONAL;

   static LoginOptions read(Object raw) {
      return switch (String.valueOf(raw).trim().toLowerCase(Locale.ROOT)) {
         case "true" -> ALWAYS;
         case "false" -> NEVER;
         case "optional" -> OPTIONAL;
         default -> throw new IllegalArgumentException("override_username must be true, false or optional");
      };
   }

   boolean show(boolean requested) {
      return this == ALWAYS || (this == OPTIONAL && requested);
   }

   static boolean validCommand(String[] args) {
      return switch (args.length) {
         case 0 -> true;
         case 1 -> args[0].equalsIgnoreCase("-o");
         case 2 -> args[0].equalsIgnoreCase("confirm") && args[1].matches("[a-f0-9]{24}");
         default -> false;
      };
   }

   String visibleName(boolean requested, String verifiedName) {
      if (!show(requested) || verifiedName == null || !verifiedName.matches("[A-Za-z0-9_.-]{1,32}")) return null;
      return verifiedName;
   }
}
