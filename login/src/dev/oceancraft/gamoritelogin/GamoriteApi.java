package dev.oceancraft.gamoritelogin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Token-only verification against the configured community app. */
final class GamoriteApi {
   static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
   static final String VERIFY_URL = "https://api.gamorite.gg/api/v1/oauth/community/verify";

   enum Status { VERIFIED, INVALID, SUBSCRIPTION_REQUIRED, UNAVAILABLE, RATE_LIMITED }

   static final class Result {
      final Status status;
      final long communityId;
      final String userId;
      final String username;
      final List<String> roleIds;
      /** Role names, plus the community rank (member_role) such as "founder". */
      final List<String> roleNames;

      Result(Status status, long communityId, String userId, String username, List<String> roleIds, List<String> roleNames) {
         this.status = status;
         this.communityId = communityId;
         this.userId = userId;
         this.username = username;
         this.roleIds = List.copyOf(roleIds);
         this.roleNames = List.copyOf(roleNames);
      }

      static Result of(Status s) {
         return new Result(s, 0, null, null, List.of(), List.of());
      }
   }

   /** Tries per check. Only failed connections are tried again, never an answer from Gamorite. */
   static final int TRIES = 4;
   private final URI url;

   GamoriteApi() {
      this(VERIFY_URL);
   }

   GamoriteApi(String url) {
      this.url = URI.create(url);
   }

   private final HttpClient http = HttpClient.newBuilder()
         .connectTimeout(Duration.ofSeconds(3))
         .followRedirects(HttpClient.Redirect.NEVER)
         .build();
   private volatile String auth;
   private volatile long rateLimitedUntil;

   void setCredentials(String clientId, String clientSecret) {
      this.auth = clientId == null || clientSecret == null ? null
            : "Basic " + Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
   }

   boolean ready() {
      return auth != null;
   }

   /** Exercise the normal endpoint with no player data. Only a real verified response proves acceptance. */
   CompletableFuture<Integer> checkConnection() {
      if (System.currentTimeMillis() < rateLimitedUntil) return CompletableFuture.completedFuture(429);
      var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"));
      String credentials = auth;
      if (credentials != null) request.header("Authorization", credentials);
      return http.sendAsync(request.build(), HttpResponse.BodyHandlers.discarding())
            .orTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .handle((reply, error) -> {
               if (error != null) return 0;
               if (reply.statusCode() == 429) backoff(reply);
               return reply.statusCode();
            });
   }

   private void backoff(HttpResponse<?> response) {
      String delay = response.headers().firstValue("retry-after").orElse("");
      long millis = delay.matches("\\d{1,6}") ? Long.parseLong(delay) * 1000L : 30_000;
      rateLimitedUntil = Math.max(rateLimitedUntil, System.currentTimeMillis() + millis);
   }

   static boolean validToken(String t) {
      // Gamorite decides what a valid token is; only reject things that can't be one.
      return t != null && t.length() >= 8 && t.length() <= 512 && t.chars().noneMatch(c -> c <= ' ' || c == 127);
   }

   static boolean validUsername(String u) {
      return u != null && !u.isEmpty() && u.length() <= 128 && u.equals(u.trim()) && u.chars().noneMatch(Character::isISOControl);
   }

   CompletableFuture<Result> verify(String token) {
      if (auth == null) return CompletableFuture.completedFuture(Result.of(Status.UNAVAILABLE));
      if (System.currentTimeMillis() < rateLimitedUntil) return CompletableFuture.completedFuture(Result.of(Status.RATE_LIMITED));
      String body = JSON.toJson(Map.of("token", token));
      HttpRequest req = HttpRequest.newBuilder(url)
            .timeout(Duration.ofSeconds(6))
            .header("Authorization", auth)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();
      return send(req, TRIES);
   }

   private CompletableFuture<Result> send(HttpRequest req, int left) {
      return http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .handle((r, err) -> {
               if (err == null) return CompletableFuture.completedFuture(parse(r));
               if (left <= 1) return CompletableFuture.completedFuture(Result.of(Status.UNAVAILABLE));
               return CompletableFuture.supplyAsync(() -> null, CompletableFuture.delayedExecutor(300, java.util.concurrent.TimeUnit.MILLISECONDS))
                     .thenCompose(x -> send(req, left - 1));
            })
            .thenCompose(f -> f);
   }

   private Result parse(HttpResponse<String> r) {
      int code = r.statusCode();
      String text = r.body() == null ? "" : r.body();
      if (text.length() > 128 * 1024) return Result.of(Status.UNAVAILABLE);
      if (code == 429) {
         backoff(r);
         return Result.of(Status.RATE_LIMITED);
      }
      if (code == 403 && text.contains("subscription_required")) return Result.of(Status.SUBSCRIPTION_REQUIRED);
      if (code == 401 || code == 404 || code == 422) return Result.of(Status.INVALID);
      if (code < 200 || code >= 300) return Result.of(Status.UNAVAILABLE);
      Object root;
      try {
         root = JSON.fromJson(text, Object.class);
      } catch (RuntimeException e) {
         return Result.of(Status.UNAVAILABLE);
      }
      if (!(root instanceof Map<?, ?> m)) return Result.of(Status.UNAVAILABLE);
      Object authorized = m.get("authorized");
      if (Boolean.FALSE.equals(authorized)) return Result.of(Status.INVALID);
      if (!Boolean.TRUE.equals(authorized)) return Result.of(Status.UNAVAILABLE);
      if (!(m.get("community") instanceof Map<?, ?> community) || !(m.get("user") instanceof Map<?, ?> user)
            || !(m.get("roles") instanceof List<?> roles)) {
         return Result.of(Status.UNAVAILABLE);
      }
      long cid = id(community.get("id"));
      long uid = id(user.get("id"));
      Object uname = user.get("username");
      if (cid <= 0 || uid <= 0 || !(uname instanceof String un) || !validUsername(un)) return Result.of(Status.UNAVAILABLE);
      LinkedHashSet<String> roleIds = new LinkedHashSet<>();
      LinkedHashSet<String> roleNames = new LinkedHashSet<>();
      for (Object o : roles) {
         if (!(o instanceof Map<?, ?> role)) return Result.of(Status.UNAVAILABLE);
         long rid = id(role.get("id"));
         if (rid <= 0) return Result.of(Status.UNAVAILABLE);
         roleIds.add(Long.toString(rid));
         if (role.get("name") instanceof String rn && validUsername(rn)) roleNames.add(rn);
      }
      if (m.get("member_role") instanceof String mr && validUsername(mr)) roleNames.add(mr);
      return new Result(Status.VERIFIED, cid, Long.toString(uid), un, List.copyOf(roleIds), List.copyOf(roleNames));
   }

   private static long id(Object o) {
      if (o instanceof Double d && d == Math.floor(d) && d > 0 && d < 9.007199254740991E15) return d.longValue();
      return -1;
   }

}
