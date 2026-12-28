package dev.oceancraft.gamoritelogin;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;

/**
 * Keeps login tokens out of the console and log files: every command from someone who hasn't logged in yet (so any typing
 * mistake of /login is covered too), and anything that looks like a login or a token from someone who has.
 * Best-effort redaction for one-time codes and accidentally pasted tokens. Paper logs through Log4j,
 * which the plugin doesn't compile against, so the filter is attached by reflection.
 */
final class LogFilter {
   private static final String MARK = " issued server command: ";
   /** Whether the player with this name has logged in. */
   static volatile java.util.function.Predicate<String> loggedIn = n -> false;

   private LogFilter() {
   }

   static boolean hides(String msg) {
      if (msg == null) return false;
      int i = msg.indexOf(MARK);
      if (i < 0) return false;
      try {
         if (!loggedIn.test(msg.substring(0, i).trim())) return true;
      } catch (RuntimeException e) {
         return true; // not sure: rather lose a log line than show a token
      }
      String[] w = msg.substring(i + MARK.length()).trim().toLowerCase(Locale.ROOT).split("\\s+");
      if (w[0].contains("log") || w[0].contains("gin")) return true;
      for (String s : w) if (s.length() >= 20) return true;
      return false;
   }

   /** Returns true if the filter was attached. */
   static Runnable install(ClassLoader cl) {
      try {
         Class<?> filterCls = Class.forName("org.apache.logging.log4j.core.Filter", false, cl);
         Class<?> resultCls = Class.forName("org.apache.logging.log4j.core.Filter$Result", false, cl);
         Class<?> logEventCls = Class.forName("org.apache.logging.log4j.core.LogEvent", false, cl);
         Class<?> lifeCycleState = Class.forName("org.apache.logging.log4j.core.LifeCycle$State", false, cl);
         @SuppressWarnings({"unchecked", "rawtypes"})
         Object deny = Enum.valueOf((Class) resultCls, "DENY");
         @SuppressWarnings({"unchecked", "rawtypes"})
         Object neutral = Enum.valueOf((Class) resultCls, "NEUTRAL");
         @SuppressWarnings({"unchecked", "rawtypes"})
         Object started = Enum.valueOf((Class) lifeCycleState, "STARTED");
         Method getMessage = logEventCls.getMethod("getMessage");
         Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{filterCls}, (p, method, args) -> {
            String name = method.getName();
            switch (name) {
               case "getOnMatch", "getOnMismatch":
                  return neutral;
               case "getState":
                  return started;
               case "isStarted":
                  return true;
               case "isStopped":
                  return false;
               case "initialize", "start", "stop":
                  return null;
               case "hashCode":
                  return System.identityHashCode(p);
               case "equals":
                  return p == args[0];
               case "toString":
                  return "GamoriteLoginFilter";
               case "filter":
                  if (args == null) return neutral;
                  for (Object a : args) {
                     String text = null;
                     if (a == null) continue;
                     if (logEventCls.isInstance(a)) {
                        Object m = getMessage.invoke(a);
                        if (m != null) text = (String) m.getClass().getMethod("getFormattedMessage").invoke(m);
                     } else if (a instanceof String s) {
                        text = s;
                     } else if (a.getClass().getName().endsWith("Message") || hasFormatted(a)) {
                        try {
                           text = (String) a.getClass().getMethod("getFormattedMessage").invoke(a);
                        } catch (Exception ignored) {
                        }
                     }
                     if (hides(text)) return deny;
                  }
                  return neutral;
               default:
                  if (method.getReturnType() == boolean.class) return false;
                  return null;
            }
         });
         Object root = Class.forName("org.apache.logging.log4j.LogManager", true, cl).getMethod("getRootLogger").invoke(null);
         Object context = root.getClass().getMethod("getContext").invoke(root);
         Method remove = context.getClass().getMethod("removeFilter", filterCls);
         context.getClass().getMethod("addFilter", filterCls).invoke(context, proxy);
         return () -> {
            try { remove.invoke(context, proxy); } catch (ReflectiveOperationException ignored) {}
         };
      } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
         return null;
      }
   }

   private static boolean hasFormatted(Object o) {
      try {
         o.getClass().getMethod("getFormattedMessage");
         return true;
      } catch (NoSuchMethodException e) {
         return false;
      }
   }
}
