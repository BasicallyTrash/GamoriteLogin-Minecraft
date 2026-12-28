package dev.oceancraft.gamoritelogin;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

final class LoginTest {
   private static final String ORIGIN = "https://login.example.invalid";
   private static final String TOKEN = "local-test-fixture";
   private static final HttpClient HTTP = HttpClient.newHttpClient();

   private static HttpResponse<String> post(LoginPage page, String path, String origin, String form) throws Exception {
      var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + page.port() + path))
            .header("Origin", origin).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build();
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
   }

   private static String ticket(LoginPage page, Object player, boolean flag) {
      return URI.create(page.start(player, "Fixture", flag, 120_000)).getFragment();
   }

   private static String submit(LoginPage page, String id, boolean toggle) throws Exception {
      var reply = post(page, "/submit", ORIGIN, "ticket=" + id + "&token=" + TOKEN + "&override=" + toggle);
      T.ok("confirmation response is private and excludes the token",
            reply.statusCode() == 200 && !reply.body().contains(TOKEN)
            && reply.headers().firstValue("Cache-Control").orElse("").equals("no-store"));
      return (String) ((Map<?, ?>) GamoriteApi.JSON.fromJson(reply.body(), Object.class)).get("code");
   }

   static void run() throws Exception {
      T.ok("owner settings accept YAML booleans", LoginOptions.read(true) == LoginOptions.ALWAYS
            && LoginOptions.read(false) == LoginOptions.NEVER && LoginOptions.read("optional") == LoginOptions.OPTIONAL);
      var optional = LoginOptions.OPTIONAL;
      T.ok("open the page", LoginOptions.validCommand(new String[]{}));
      T.ok("open the page with name override", LoginOptions.validCommand(new String[]{"-o"}));
      T.ok("accept a one-time confirmation", LoginOptions.validCommand(new String[]{"confirm", "a".repeat(24)}));
      T.ok("reject direct token", !LoginOptions.validCommand(new String[]{TOKEN}));
      T.ok("reject direct token and override", !LoginOptions.validCommand(new String[]{TOKEN, "-o"}));
      T.ok("reject legacy username and token", !LoginOptions.validCommand(new String[]{"username", TOKEN}));
      T.ok("reject token in place of code", !LoginOptions.validCommand(new String[]{"confirm", TOKEN}));
      T.ok("reject bare codes", !LoginOptions.validCommand(new String[]{"a".repeat(24)}));
      T.ok("reject malformed confirmations", !LoginOptions.validCommand(new String[]{"confirm", "a".repeat(23)})
            && !LoginOptions.validCommand(new String[]{"confirm", "b".repeat(24), "-o"})
            && !LoginOptions.validCommand(new String[]{TOKEN, "-x"}));
      T.ok("normal login keeps the Minecraft name", optional.visibleName(false, "Player") == null);
      T.ok("verified name is plain text", "Player".equals(optional.visibleName(true, "Player"))
            && optional.visibleName(true, "bad\nname") == null && optional.visibleName(true, "§4Admin") == null);
      try {
         LoginOptions.read("other");
         T.ok("unknown policy", false);
      } catch (IllegalArgumentException expected) { T.ok("unknown policy refused", true); }

      var now = new AtomicLong(1000);
      var first = new Object();
      var second = new Object();
      for (String origin : new String[]{"", "http://login.example.invalid", "https://login.example.invalid/login"}) {
         try (LoginPage ignored = new LoginPage(origin, 0, optional, now::get)) {
            T.ok("invalid login origin rejected", false);
         } catch (IllegalArgumentException expected) { T.ok("invalid login origin rejected", true); }
      }
      for (LoginOptions policy : LoginOptions.values()) {
         try (LoginPage page = new LoginPage(ORIGIN, 0, policy, now::get)) {
            for (boolean choice : new boolean[]{false, true}) {
               String id = ticket(page, first, !choice);
               var details = post(page, "/details", ORIGIN, "ticket=" + id);
               var body = (Map<?, ?>) GamoriteApi.JSON.fromJson(details.body(), Object.class);
               T.ok("page choice " + policy + " " + choice,
                     body.get("optional").equals(policy == optional)
                     && body.get("show").equals(policy == LoginOptions.ALWAYS || policy == optional && !choice));
               String code = submit(page, id, choice);
               T.ok("separate player connection", page.take(second, code) == null);
               var accepted = page.take(first, code);
               T.ok("owner policy " + policy + " " + choice, accepted != null && TOKEN.equals(accepted.token)
                     && accepted.override == (policy == LoginOptions.ALWAYS || policy == optional && choice));
               T.ok("confirmation can only be used once", page.take(first, code) == null);
            }
         }
      }
      try (LoginPage page = new LoginPage(ORIGIN, 0, optional, now::get)) {
         String old = ticket(page, first, false);
         String current = ticket(page, first, true);
         T.ok("replacement closes old page", post(page, "/details", ORIGIN, "ticket=" + old).statusCode() == 400);
         T.ok("form requires configured origin", post(page, "/details", "https://other.invalid", "ticket=" + current).statusCode() == 403);
         String code = submit(page, current, true);
         now.addAndGet(120_000);
         T.ok("expiry on exact deadline", page.take(first, code) == null);
         code = submit(page, ticket(page, first, false), true);
         page.cancel(first);
         T.ok("quit clears the pending login", page.take(first, code) == null);
      }

      var received = new AtomicReference<String>();
      var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
      upstream.createContext("/verify", e -> {
         try (e) {
            received.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] json = "{\"authorized\":true,\"community\":{\"id\":7},\"user\":{\"id\":42,\"username\":\"Verified\"},\"roles\":[]}"
                  .getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, json.length);
            e.getResponseBody().write(json);
         }
      });
      upstream.start();
      try {
         var client = new GamoriteApi("http://127.0.0.1:" + upstream.getAddress().getPort() + "/verify");
         client.setCredentials("fixture", "fixture");
         var result = client.verify(TOKEN).get(10, java.util.concurrent.TimeUnit.SECONDS);
         T.ok("verify request has only a token", Map.of("token", TOKEN).equals(GamoriteApi.JSON.fromJson(received.get(), Object.class)));
         T.ok("verified name and stable ID come from reply", result.status == GamoriteApi.Status.VERIFIED
               && result.username.equals("Verified") && result.userId.equals("42") && result.roleIds.isEmpty());
      } finally {
         upstream.stop(0);
      }
   }
}
