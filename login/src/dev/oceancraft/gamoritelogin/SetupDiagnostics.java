package dev.oceancraft.gamoritelogin;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Console-only checks. Never borrow a player's token or print response bodies or exception details. */
final class SetupDiagnostics {
   private final HttpClient http = HttpClient.newBuilder()
         .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();

   static String groups(RoleRules rules, Predicate<String> exists) {
      if (rules == null) return "WARN LuckPerms — check role-groups and linked-group in config.yml.";
      Set<String> names = new TreeSet<>(rules.mappings().values());
      names.add(rules.linked());
      names.remove("");
      int count = names.size();
      names.removeIf(exists);
      String automatic = rules.matchNames() ? " Automatic name matches depend on the roles returned at login." : "";
      if (!names.isEmpty()) return "FAIL LuckPerms — missing here: " + String.join(", ", names) + "." + automatic;
      if (count == 0) return "INFO LuckPerms — no explicit groups configured." + automatic;
      return "OK LuckPerms — all " + count + " configured groups exist here." + automatic;
   }

   static String credentials(String id, String secret) {
      if (id.isBlank() || secret.isBlank() || id.startsWith("PASTE_") || secret.startsWith("PASTE_")) {
         return "FAIL Credentials — set client-id and client-secret in credentials.yml.";
      }
      if (!id.matches("gmc_[A-Za-z0-9_-]{1,252}") || !secret.matches("gms_[A-Za-z0-9_-]{1,252}")) {
         return "WARN Credentials — check the Client ID and Client Secret formats.";
      }
      return "OK Credential format — both fields are set.";
   }

   static String apiResult(int code, boolean authenticated, boolean verified) {
      if (code == 0) return "FAIL Gamorite — connection failed. Check DNS, TLS and outbound HTTPS.";
      String transport = "Gamorite reached (HTTP " + code + "). ";
      if (code == 429) return "WARN " + transport + "Rate limited. Retry later.";
      if (code >= 500 || code == 404 || code >= 300 && code < 400) return "FAIL " + transport + "Check service availability.";
      if (!authenticated) return "INFO " + transport + "No valid app configuration loaded.";
      if (code == 401 || code == 403) {
         return "WARN " + transport + "Token-free request refused. Check app credentials and subscription with a test login.";
      }
      if (code >= 400 && code != 400 && code != 422) return "WARN " + transport + "Unexpected response. Try a normal login.";
      return verified ? "OK " + transport + "A login or refresh confirmed the loaded credentials since reload."
            : "INFO " + transport + "Credential acceptance unconfirmed. Complete a test login and run the check again.";
   }

   CompletableFuture<String> https(LoginPage page) {
      if (page == null) return CompletableFuture.completedFuture(
            "FAIL HTTPS — no active page. Check login-origin, login-port, credentials and startup errors.");
      var request = HttpRequest.newBuilder(page.publicPage()).timeout(Duration.ofSeconds(5))
            .header("Cache-Control", "no-cache").GET().build();
      return http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).orTimeout(6, TimeUnit.SECONDS)
            .handle((response, failure) -> {
               if (failure != null) return "FAIL HTTPS — check DNS, certificate trust and reverse proxy from this host.";
               if (response.statusCode() != 200 || !page.instance().equals(response.headers().firstValue("X-Gamorite-Page").orElse(""))) {
                  return "FAIL HTTPS — expected this server's /login page. Check the proxy target and response headers.";
               }
               return "OK HTTPS — certificate trusted and /login reaches this server.";
            });
   }
}
