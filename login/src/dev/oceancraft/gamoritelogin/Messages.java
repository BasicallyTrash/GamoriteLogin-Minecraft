package dev.oceancraft.gamoritelogin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Only bundled keys are read. Player and API values never become formatting or executable markup. */
final class Messages {
   private static final Pattern FIELDS = Pattern.compile("\\{(player|username|brand|seconds)\\}");
   private static final Pattern WEB_KEY = Pattern.compile("\\{\\{([a-z-]+)}}");
   private static final LegacyComponentSerializer COLOURS = LegacyComponentSerializer.legacyAmpersand();
   private static final Map<String, String> DEFAULTS = defaults();
   static final Messages ENGLISH = new Messages(DEFAULTS);
   private final Map<String, String> values;

   private Messages(Map<String, String> values) {
      this.values = Map.copyOf(values);
   }

   private static Map<String, String> defaults() {
      try (var stream = Messages.class.getResourceAsStream("/messages.yml")) {
         if (stream == null) throw new IOException();
         var config = new YamlConfiguration();
         config.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
         Map<String, String> text = new HashMap<>();
         for (String key : config.getKeys(true)) if (config.isString(key)) text.put(key, config.getString(key));
         return Map.copyOf(text);
      } catch (IOException | InvalidConfigurationException invalid) {
         throw new IllegalStateException("Missing or invalid bundled messages.yml");
      }
   }

   static Messages load(Path path) throws IOException, InvalidConfigurationException {
      var config = new YamlConfiguration();
      config.loadFromString(Files.readString(path));
      Map<String, String> strings = new HashMap<>(DEFAULTS);
      for (String key : DEFAULTS.keySet()) {
         if (!config.contains(key)) continue;
         String text = config.getString(key);
         if (!config.isString(key) || text == null || text.isBlank() || text.length() > (key.equals("brand") ? 48 : 320)
               || text.chars().anyMatch(Character::isISOControl) || FIELDS.matcher(text).results().count() > 6) {
            throw new IllegalArgumentException("Invalid message " + key);
         }
         strings.put(key, text);
      }
      if (!strings.get("accent").matches("#[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Invalid accent");
      return new Messages(strings);
   }

   String accent() { return values.get("accent"); }

   String buttonText() {
      int rgb = Integer.parseInt(accent().substring(1), 16);
      double luminance = .2126 * linear(rgb >> 16) + .7152 * linear(rgb >> 8 & 255) + .0722 * linear(rgb & 255);
      return luminance > .179 ? "#090c12" : "#ffffff";
   }

   private static double linear(int n) {
      double s = n / 255.0;
      return s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4);
   }

   Component chat(String key, String player, String username, int seconds) {
      String template = values.get("chat." + key).replace("{accent}", "&" + accent());
      return COLOURS.deserialize(template).replaceText(builder -> builder.match(FIELDS).replacement((match, ignored) ->
            Component.text(switch (match.group(1)) {
               case "player" -> player;
               case "username" -> username.replace('§', '?');
               case "seconds" -> Integer.toString(seconds);
               default -> values.get("brand");
            })));
   }

   String html(String template) {
      return WEB_KEY.matcher(template).replaceAll(match -> {
         String key = match.group(1);
         String value = values.get(key.equals("brand") ? key : "web." + key);
         return Matcher.quoteReplacement(value.replace("&", "&amp;").replace("<", "&lt;")
               .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;"));
      });
   }
}
