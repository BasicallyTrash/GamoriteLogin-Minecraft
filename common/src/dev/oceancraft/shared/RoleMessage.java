package dev.oceancraft.shared;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.nio.ByteBuffer;

/** Velocity retains private display text. Only group names travel to game servers. */
public final class RoleMessage {
   public static final String CHANNEL = "gamorite:session";
   public static final byte[] LOCK = {0};
   private static final byte GRANT = 1;
   private static final byte REQUEST = 2;
   private static final byte REPLY = 3;
   private static final byte LOGIN = 4;
   private static final byte STATUS = 5;
   private static final int HEADER = 17;
   public static final int MAX_GROUPS = 128;

   private RoleMessage() {}

   public record Login(Set<String> groups, String account, String perksLabel, String empty, String signedOut) {}

   public static byte[] login(Login login) {
      byte[] granted = grant(login.groups());
      byte[] text = String.join("\n", login.account(), login.perksLabel(), login.empty(), login.signedOut())
            .getBytes(StandardCharsets.UTF_8);
      if (text.length > 16_384) throw new IllegalArgumentException("Status text too long");
      return ByteBuffer.allocate(3 + granted.length + text.length)
            .put(LOGIN).putShort((short) granted.length).put(granted).put(text).array();
   }

   public static Login login(byte[] data) {
      if (data.length < 4 || data[0] != LOGIN) return null;
      int end = 3 + Short.toUnsignedInt(ByteBuffer.wrap(data).getShort(1));
      if (end > data.length || data.length - end > 16_384) return null;
      Set<String> groups = groups(Arrays.copyOfRange(data, 3, end));
      if (groups == null) return null;
      String[] text = new String(data, end, data.length - end, StandardCharsets.UTF_8).split("\n", -1);
      return text.length == 4 ? new Login(groups, text[0], text[1], text[2], text[3]) : null;
   }

   public static byte[] status(Set<String> local) {
      byte[] data = grant(local);
      data[0] = STATUS;
      return data;
   }

   public static Set<String> status(byte[] data) {
      if (data.length == 0 || data[0] != STATUS) return null;
      byte[] copy = data.clone();
      copy[0] = GRANT;
      return groups(copy);
   }

   public static boolean validGroup(String name) {
      return name != null && name.matches("[a-z0-9_-][a-z0-9_.-]{0,63}");
   }

   public static byte[] grant(Set<String> groups) {
      if (groups.size() > MAX_GROUPS || !groups.stream().allMatch(RoleMessage::validGroup)) {
         throw new IllegalArgumentException("Invalid role mapping");
      }
      byte[] text = String.join("\n", groups).getBytes(StandardCharsets.US_ASCII);
      return ByteBuffer.allocate(1 + text.length).put(GRANT).put(text).array();
   }

   public static Set<String> groups(byte[] data) {
      if (data.length == 0 || data[0] != GRANT || data.length > 65 * MAX_GROUPS) return null;
      if (data.length == 1) return Set.of();
      String text = new String(data, 1, data.length - 1, StandardCharsets.US_ASCII);
      Set<String> groups = new LinkedHashSet<>();
      for (String group : text.split("\n", -1)) {
         if (!validGroup(group) || !groups.add(group) || groups.size() > MAX_GROUPS) return null;
      }
      return Set.copyOf(groups);
   }

   public static byte[] request(UUID id) {
      return ByteBuffer.allocate(HEADER).put(REQUEST).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
   }

   public static byte[] reply(byte[] request, Set<String> groups) {
      if (request.length != HEADER || request[0] != REQUEST) return null;
      byte[] values = grant(groups);
      byte[] response = Arrays.copyOf(request, HEADER + values.length);
      response[0] = REPLY;
      System.arraycopy(values, 0, response, HEADER, values.length);
      return response;
   }

   public static Set<String> received(UUID id, byte[] data) {
      if (data.length <= HEADER || data[0] != REPLY) return null;
      ByteBuffer b = ByteBuffer.wrap(data, 1, 16);
      if (b.getLong() != id.getMostSignificantBits() || b.getLong() != id.getLeastSignificantBits()) return null;
      return groups(Arrays.copyOfRange(data, HEADER, data.length));
   }
}
