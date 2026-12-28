package dev.oceancraft.gamoritelogin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** HTTP only on loopback behind a same-host HTTPS reverse proxy. No Bukkit calls on HTTP threads. */
final class LoginPage implements AutoCloseable {
   static final class Submission {
      final String token;
      final boolean override;

      Submission(String token, boolean override) {
         this.token = token;
         this.override = override;
      }
   }

   private static final class Ticket {
      final String player;
      final long deadline;
      final boolean requested;
      String confirmation;
      Submission submission;

      Ticket(String player, long deadline, boolean requested) {
         this.player = player;
         this.deadline = deadline;
         this.requested = requested;
      }
   }

   private final SecureRandom random = new SecureRandom();
   private final Map<Object, String> connections = new IdentityHashMap<>();
   private final Map<String, Ticket> tickets = new HashMap<>();
   private final LongSupplier now;
   private final LoginOptions policy;
   private final String origin;
   private final HttpServer server;
   private final ThreadPoolExecutor workers;
   private final String html;
   private final String instance = randomHex(16);
   private final String script;
   private final String css;

   LoginPage(String origin, int port, LoginOptions policy, LongSupplier now) throws IOException {
      this(origin, port, policy, now, Messages.ENGLISH);
   }

   LoginPage(String origin, int port, LoginOptions policy, LongSupplier now, Messages messages) throws IOException {
      URI uri = URI.create(origin);
      if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
            || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getQuery() != null
            || uri.getFragment() != null || !uri.getPath().isEmpty()) {
         throw new IllegalArgumentException("Expected an HTTPS origin");
      }
      this.origin = origin;
      this.policy = policy;
      this.now = now;
      html = messages.html(resource("login.html"));
      script = resource("login.js");
      css = ":root{--accent:" + messages.accent() + ";--button-text:" + messages.buttonText() + "}\n" + resource("login.css");
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
      workers = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
            Thread.ofPlatform().daemon().name("gamorite-page-", 1).factory(), new ThreadPoolExecutor.AbortPolicy());
      server.setExecutor(workers);
      server.createContext("/", this::handle);
      server.start();
   }

   private static String resource(String name) throws IOException {
      try (var in = LoginPage.class.getResourceAsStream("/web/" + name)) {
         if (in == null) throw new IOException("Missing web asset");
         return new String(in.readAllBytes(), StandardCharsets.UTF_8);
      }
   }

   URI publicPage() { return URI.create(origin + "/login"); }

   String instance() { return instance; }

   int port() {
      return server.getAddress().getPort();
   }

   private String randomHex(int bytes) {
      byte[] value = new byte[bytes];
      random.nextBytes(value);
      return HexFormat.of().formatHex(value);
   }

   synchronized String start(Object connection, String player, boolean requested, long timeoutMillis) {
      prune();
      cancel(connection);
      if (tickets.size() >= 512) return null;
      String id = randomHex(32);
      connections.put(connection, id);
      tickets.put(id, new Ticket(player, now.getAsLong() + Math.min(300_000, timeoutMillis), policy.show(requested)));
      return origin + "/login#" + id;
   }

   synchronized void cancel(Object connection) {
      tickets.remove(connections.remove(connection));
   }

   synchronized void prune() {
      long current = now.getAsLong();
      tickets.values().removeIf(t -> t.deadline <= current);
      connections.values().removeIf(id -> !tickets.containsKey(id));
   }

   synchronized Submission take(Object connection, String code) {
      Ticket t = tickets.remove(connections.remove(connection));
      if (t == null || t.deadline <= now.getAsLong() || t.confirmation == null || !t.confirmation.equals(code)) return null;
      return t.submission;
   }

   private synchronized String post(String path, Map<String, String> body) {
      Ticket t = tickets.get(body.get("ticket"));
      if (t == null || t.deadline <= now.getAsLong() || t.submission != null) return null;
      if (path.equals("/details")) {
         return GamoriteApi.JSON.toJson(Map.of("player", t.player, "optional", policy == LoginOptions.OPTIONAL, "show", t.requested));
      }
      String token = body.get("token");
      if (!GamoriteApi.validToken(token)) return null;
      t.submission = new Submission(token, policy.show("true".equals(body.get("override"))));
      t.confirmation = randomHex(12);
      return GamoriteApi.JSON.toJson(Map.of("code", t.confirmation));
   }

   private void handle(HttpExchange exchange) throws IOException {
      try (exchange) {
         var headers = exchange.getResponseHeaders();
         headers.set("Cache-Control", "no-store");
         headers.set("Referrer-Policy", "no-referrer");
         headers.set("X-Content-Type-Options", "nosniff");
         headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
         String path = exchange.getRequestURI().toString();
         if (exchange.getRequestMethod().equals("GET")) {
            switch (path) {
               case "/login" -> {
                  headers.set("X-Gamorite-Page", instance);
                  send(exchange, 200, "text/html", html);
               }
               case "/login.js" -> send(exchange, 200, "text/javascript", script);
               case "/login.css" -> send(exchange, 200, "text/css", css);
               default -> send(exchange, 404, "text/plain", "Not found");
            }
            return;
         }
         var request = exchange.getRequestHeaders();
         if (!exchange.getRequestMethod().equals("POST") || !(path.equals("/details") || path.equals("/submit"))
               || !origin.equals(request.getFirst("Origin"))
               || !"application/x-www-form-urlencoded".equals(request.getFirst("Content-Type"))) {
            send(exchange, 403, "application/json", "{}");
            return;
         }
         byte[] input = exchange.getRequestBody().readNBytes(4097);
         if (input.length > 4096) {
            send(exchange, 413, "application/json", "{}");
            return;
         }
         Map<String, String> body = new HashMap<>();
         try {
            for (String part : new String(input, StandardCharsets.UTF_8).split("&")) {
               int split = part.indexOf('=');
               if (split <= 0 || body.put(part.substring(0, split), URLDecoder.decode(part.substring(split + 1), StandardCharsets.UTF_8)) != null) {
                  throw new IllegalArgumentException();
               }
            }
         } catch (IllegalArgumentException malformed) {
            send(exchange, 400, "application/json", "{}");
            return;
         }
         String result = post(path, body);
         send(exchange, result == null ? 400 : 200, "application/json", result == null ? "{}" : result);
      }
   }

   private static void send(HttpExchange e, int status, String type, String body) throws IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      e.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
      e.sendResponseHeaders(status, bytes.length);
      e.getResponseBody().write(bytes);
   }

   @Override public void close() {
      server.stop(0);
      workers.shutdownNow();
      synchronized (this) {
         connections.clear();
         tickets.clear();
      }
   }
}
