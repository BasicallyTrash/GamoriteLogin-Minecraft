package dev.oceancraft.gamoritelogin;

import com.sun.net.httpserver.HttpServer;
import dev.oceancraft.shared.RoleMessage;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

final class OwnerToolsTest {
   static void run(Path directory) throws Exception {
      var rules = new RoleRules("member", Map.of("1", "vip", "2", "vip", "3", ""), false);
      T.ok("doctor finds linked and explicit missing groups", SetupDiagnostics.groups(rules, g -> false).endsWith("member, vip."));
      T.ok("doctor ignores unmapped and duplicate targets", SetupDiagnostics.groups(rules, g -> true).startsWith("OK LuckPerms — all 2"));
      T.ok("doctor cannot pass absent mappings", SetupDiagnostics.groups(null, g -> true).startsWith("WARN"));
      T.ok("no explicit targets is informative", SetupDiagnostics.groups(new RoleRules("", Map.of(), true), g -> false).startsWith("INFO"));
      T.ok("placeholder credentials fail", SetupDiagnostics.credentials("PASTE_ID", "PASTE_SECRET").startsWith("FAIL"));
      T.ok("incorrect credential format flagged", SetupDiagnostics.credentials("id", "secret").startsWith("WARN"));
      T.ok("credential values omitted", !SetupDiagnostics.credentials("gmc_fixture", "gms_fixture").contains("fixture"));
      T.ok("format does not prove acceptance", SetupDiagnostics.apiResult(422, true, false).contains("unconfirmed"));
      T.ok("verified configuration evidence", SetupDiagnostics.apiResult(400, true, true).contains("confirmed the loaded"));
      T.ok("refusal never passes", SetupDiagnostics.apiResult(401, true, true).startsWith("WARN"));
      T.ok("rate limit is reported", SetupDiagnostics.apiResult(429, true, true).contains("Rate limited"));
      T.ok("unreachable API fails", SetupDiagnostics.apiResult(0, true, false).startsWith("FAIL"));
      T.ok("missing HTTPS listener reported", new SetupDiagnostics().https(null).join().startsWith("FAIL"));

      Path config = directory.resolve("messages.yml");
      Files.writeString(config, "brand: 'Example & Co <test>'\naccent: '#182040'\nchat:\n  signed-in: '&aWelcome {username} to {brand} ({seconds}s)'\nweb:\n  title: 'Ready & waiting'\n");
      var messages = Messages.load(config);
      var plain = PlainTextComponentSerializer.plainText();
      var text = messages.chat("signed-in", "Steve", "Blue&c{brand}", 90);
      T.ok("owner text and placeholders stay literal", plain.serialize(text).equals("Welcome Blue&c{brand} to Example & Co <test> (90s)"));
      T.ok("dark accent selects readable button text", messages.buttonText().equals("#ffffff"));
      T.ok("missing key uses bundled language", plain.serialize(messages.chat("login-link", "", "", 0)).contains("Gamorite"));
      T.ok("browser text escaped", messages.html("{{brand}} {{title}}").equals("Example &amp; Co &lt;test&gt; Ready &amp; waiting"));
      for (String invalid : new String[]{"accent: 'red'", "brand: ''", "chat:\n  checking: [bad]"}) {
         Files.writeString(config, invalid);
         try {
            Messages.load(config);
            T.ok("invalid customisation rejected", false);
         } catch (IllegalArgumentException rejected) { T.ok("invalid customisation rejected", true); }
      }
      try (var page = new LoginPage("https://login.example.invalid", 0, LoginOptions.NEVER, System::currentTimeMillis, messages)) {
         var http = HttpClient.newHttpClient();
         var local = URI.create("http://127.0.0.1:" + page.port());
         var html = http.send(HttpRequest.newBuilder(local.resolve("/login")).GET().build(), HttpResponse.BodyHandlers.ofString());
         T.ok("login HTML uses customised text", html.body().contains("Ready &amp; waiting") && !html.body().contains("{{"));
         T.ok("instance check identifies the actual page", html.headers().firstValue("X-Gamorite-Page").orElse("").equals(page.instance()));
         T.ok("no inline script or raw HTML from brand", !html.body().contains("<test>") && html.headers().firstValue("Content-Security-Policy").orElse("").contains("script-src 'self'"));
         var css = http.send(HttpRequest.newBuilder(local.resolve("/login.css")).GET().build(), HttpResponse.BodyHandlers.ofString());
         T.ok("login stylesheet uses the validated accent", css.body().contains("--accent:#182040"));
      }

      Set<String> mapped = Set.of("vip", "member");
      var login = new RoleMessage.Login(mapped, "Verified account", "Active perks", "None", "Signed out");
      var payload = RoleMessage.login(login);
      T.ok("private status text bound to login", login.equals(RoleMessage.login(payload)));
      T.ok("empty session and malformed profile ignored", RoleMessage.login(RoleMessage.LOCK) == null
            && RoleMessage.login(new byte[]{4, 0, 99, 0}) == null);
      byte[] local = RoleMessage.status(Set.of("vip"));
      T.ok("only locally granted groups in status", RoleMessage.status(local).equals(Set.of("vip")));
      T.ok("status cannot establish login", RoleMessage.login(local) == null && RoleMessage.groups(local) == null);
      T.ok("status supports zero perks", RoleMessage.status(RoleMessage.status(Set.of())).isEmpty());
      byte[] reply = RoleMessage.reply(RoleMessage.request(UUID.randomUUID()), login.groups());
      T.ok("backend grant packets exclude account data", !new String(reply, java.nio.charset.StandardCharsets.UTF_8).contains("Verified account"));

      HttpServer service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
      var bodyOK = new AtomicBoolean();
      var auth = new AtomicBoolean();
      var calls = new AtomicInteger();
      service.createContext("/verify", e -> {
         try (e) {
            bodyOK.set(new String(e.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).equals("{}"));
            auth.set(e.getRequestHeaders().getFirst("Authorization") != null);
            calls.incrementAndGet();
            e.getResponseHeaders().add("Location", "/other");
            e.sendResponseHeaders(302, -1);
         }
      });
      service.createContext("/other", e -> { calls.incrementAndGet(); e.close(); });
      service.start();
      try {
         var api = new GamoriteApi("http://127.0.0.1:" + service.getAddress().getPort() + "/verify");
         T.ok("probe works without credentials", api.checkConnection().get(8, TimeUnit.SECONDS) == 302 && !auth.get());
         api.setCredentials("gmc_fixture", "gms_fixture");
         T.ok("probe sends no player information", api.checkConnection().get(8, TimeUnit.SECONDS) == 302 && bodyOK.get() && auth.get());
         T.ok("diagnostics do not follow redirects", calls.get() == 2);
      } finally {
         service.stop(0);
      }
   }
}
