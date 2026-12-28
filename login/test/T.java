package dev.oceancraft.gamoritelogin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class T {
   private static int failures;

   static void ok(String description, boolean passed) {
      System.out.println((passed ? "pass  " : "FAIL  ") + description);
      if (!passed) failures++;
   }

   private static AccountStore store(File folder, String contents) throws IOException {
      Files.createDirectories(folder.toPath());
      Path file = folder.toPath().resolve("accounts.yml");
      if (contents == null) Files.deleteIfExists(file);
      else Files.writeString(file, contents);
      return new AccountStore(folder);
   }

   private static boolean fails(AccountStore accounts) {
      try {
         accounts.load();
         return false;
      } catch (IOException error) {
         return true;
      }
   }

   private static void checkLogFilter() {
      LogFilter.loggedIn = name -> name.equals("In");
      String marker = " issued server command: ";
      String fixture = "abcdefghij0123456789xyz";
      String[] hidden = {"/login " + fixture, "/lohin " + fixture, "/lpgin " + fixture,
            "/ " + fixture, "/" + fixture, "/x short", "/LOGIN " + fixture};
      for (String command : hidden) {
         String label = command.split(" ")[0].replace(fixture, "<token>");
         ok("not logged in, hidden: " + label, LogFilter.hides("Out" + marker + command));
      }
      ok("logged in, mistyped login hidden", LogFilter.hides("In" + marker + "/lohin " + fixture));
      ok("logged in, /loginn hidden", LogFilter.hides("In" + marker + "/loginn x"));
      ok("logged in, unrelated play command kept", !LogFilter.hides("In" + marker + "/play smp-atlantis"));
      ok("other lines kept", !LogFilter.hides("Done (3s)! For help"));
      ok("null ok", !LogFilter.hides(null));
   }

   private static void checkAccounts(File folder) throws IOException {
      String good = "accounts:\n  steve:\n    name: Steve\n    gamorite-id: '5'\n    token: ''\n";
      Path file = folder.toPath().resolve("accounts.yml");
      AccountStore accounts = store(folder, null);
      ok("first start works", !fails(accounts) && !accounts.broken());
      accounts = store(folder, good);
      ok("good file loads", !fails(accounts) && accounts.size() == 1 && accounts.byName("STEVE").displayName.equals("Steve"));
      accounts.save();
      ok("saving keeps it", !fails(accounts) && accounts.size() == 1);
      String[][] damaged = {
            {"empty file", ""},
            {"broken text", "accounts:\n  steve: [\n   x"},
            {"cut-off entry", "accounts:\n  steve:\n    name: Steve\n"},
            {"list lost", "accounts: 5\n"}
      };
      for (String[] sample : damaged) {
         accounts = store(folder, sample[1]);
         boolean rejected = fails(accounts);
         accounts.save();
         ok(sample[0] + " left untouched", rejected && accounts.broken() && Files.readString(file).equals(sample[1]));
      }
      Files.writeString(file, good);
      ok("repaired file works again after reload", !fails(accounts) && !accounts.broken() && accounts.size() == 1);
      accounts.remove("steve");
      accounts.save();
      ok("empty reservation list still loads", !fails(accounts) && accounts.size() == 0);

      String old = good + "    ip: 'synthetic-network'\n    last-login: 123\n    roles: ['123']\n    role-names: ['vip']\n";
      accounts = store(folder, old);
      ok("legacy binding loads", !fails(accounts) && accounts.byUser("5").displayName.equals("Steve"));
      String migrated = Files.readString(file);
      ok("migration keeps the ID and removes network and saved role data",
            migrated.contains("gamorite-id") && !migrated.contains("synthetic-network") && !migrated.contains("last-login")
            && !migrated.contains("roles:") && !migrated.contains("role-names:") && !migrated.contains("token:"));
      accounts.save();
      ok("normal save never restores stale session data", !fails(accounts) && accounts.byName("Steve").userId.equals("5")
            && !Files.readString(file).contains("ip:"));
      String duplicate = good + "  alex:\n    name: Alex\n    gamorite-id: '5'\n";
      accounts = store(folder, duplicate);
      ok("conflicting identities are left intact", fails(accounts) && accounts.broken() && Files.readString(file).equals(duplicate));
   }

   public static void main(String[] args) throws Exception {
      File folder = new File(args[0]);
      checkLogFilter();
      checkAccounts(folder);
      String commands = Files.readString(Path.of("login/res/plugin.yml"));
      ok("same player commands for all", commands.contains("\n  login:") && commands.contains("\n  unlink:")
            && !commands.contains("gauth") && !commands.contains("default: op"));
      LoginTest.run();
      SessionTest.run(folder);
      OwnerToolsTest.run(folder.toPath());
      if (failures != 0) throw new AssertionError("Test failures: " + failures);
      System.out.println("ALL PASS");
   }
}
