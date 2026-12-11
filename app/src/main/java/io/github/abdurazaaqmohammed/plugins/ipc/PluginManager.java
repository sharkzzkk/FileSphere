package io.github.abdurazaaqmohammed.plugins.ipc;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import io.github.abdurazaaqmohammed.plugins.packs.PackCatalog;
import io.github.abdurazaaqmohammed.plugins.packs.PackDescriptor;
import io.github.abdurazaaqmohammed.plugins.packs.PackManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared management facade. APK lifecycle belongs to Android; trusted packs to PackManager. */
public final class PluginManager {
    private PluginManager() {}
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("plugin_manager", Context.MODE_PRIVATE); }
    public static List<PluginHost.ExternalPlugin> external(Context c) {
        Map<String, PluginHost.ExternalPlugin> found = new LinkedHashMap<>();
        for (String action : new String[]{PluginContracts.ACTION_SIDEBAR_OPEN, PluginContracts.ACTION_SETTING_CONFIG,
                PluginContracts.ACTION_FILE_MENU, PluginContracts.ACTION_EDITOR, PluginContracts.ACTION_APK,
                PluginContracts.ACTION_HOOK, PluginContracts.ACTION_TERMINAL_COMMAND}) {
            for (PluginHost.ExternalPlugin p : PluginHost.queryIncludingDisabled(c, action)) found.putIfAbsent(p.packageName, p);
        }
        for (PluginHost.ExternalPlugin p : PluginHost.queryEventReceivers(c, true)) found.putIfAbsent(p.packageName, p);
        return new ArrayList<>(found.values());
    }
    public static PackDescriptor pack(Context c, String id) {
        for (PackDescriptor p : PackCatalog.load(c)) if (p.id.equals(id)) return p;
        return null;
    }
    public static PluginHost.ExternalPlugin apk(Context c, String id) {
        for (PluginHost.ExternalPlugin p : external(c)) if (p.packageName.equals(id)) return p;
        return null;
    }
    public static String version(Context c, String pkg) {
        try { PackageInfo info = c.getPackageManager().getPackageInfo(pkg, 0);
            return info.versionName + " (" + versionCode(info) + ")";
        } catch (Exception e) { return "unavailable"; }
    }
    private static long versionCode(PackageInfo p) { return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode; }
    public static String status(Context c, PackDescriptor p) {
        if (!PackManager.isInstalled(c, p.id)) return "available v" + p.versionName;
        return "v" + PackManager.installedVersion(c, p.id) + " " + (!PackManager.isEnabled(c, p.id) ? "disabled" : PackManager.isLoaded(p.id) ? "loaded" : "not loaded")
                + (p.version > PackManager.installedVersion(c, p.id) ? " (update available)" : "");
    }
    public static String status(Context c, PluginHost.ExternalPlugin p) {
        return version(c, p.packageName) + " " + (PluginHost.isTrusted(c, p.packageName) ? "enabled" : PluginHost.isDisabled(c, p.packageName) ? "disabled" : "not trusted");
    }
    public static synchronized void log(Context c, String message) {
        String old = prefs(c).getString("log", "");
        String next = old + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + message + "\n";
        if (next.length() > 24000) { int at = next.indexOf('\n', next.length() - 20000); next = next.substring(at < 0 ? next.length() - 20000 : at + 1); }
        prefs(c).edit().putString("log", next).apply();
    }
    public static String logs(Context c) { return prefs(c).getString("log", "(no plugin logs)"); }
    public static boolean terminalAllowed(Context c, String pkg) {
        String pin = PluginHost.pinnedDigest(c, pkg);
        return pin != null && PluginHost.isTrusted(c, pkg) && pin.equals(prefs(c).getString("terminal:" + pkg, ""));
    }
    public static void setTerminalAllowed(Context c, String pkg, boolean allow) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (allow && PluginHost.isTrusted(c, pkg)) e.putString("terminal:" + pkg, PluginHost.pinnedDigest(c, pkg));
        else e.remove("terminal:" + pkg);
        e.apply();
    }
    public static List<PluginHost.ExternalPlugin> terminalEndpoints(Context c, String pkg, String name) {
        List<PluginHost.ExternalPlugin> out = new ArrayList<>();
        for (PluginHost.ExternalPlugin p : PluginHost.queryIncludingDisabled(c, PluginContracts.ACTION_TERMINAL_COMMAND)) {
            if (!p.packageName.equals(pkg) || !HookRegistry.supportsVersion(p) || p.meta == null) continue;
            String raw = String.valueOf(p.meta.get(PluginContracts.META_TERMINAL_COMMANDS));
            if (raw.length() > 2048) continue;
            for (String cmd : raw.split(",")) if (cmd.trim().equals(name)) { out.add(p); break; }
        }
        return out;
    }
    /** Optional comma-separated Android package@minimumVersionCode dependencies. No implicit installs. */
    public static String dependencyError(Context c, PluginHost.ExternalPlugin p) {
        Object value = p.meta == null ? null : p.meta.get(PluginContracts.META_TERMINAL_DEPENDENCIES);
        if (value == null) return null;
        if (!(value instanceof String)) return "Invalid dependency metadata";
        String raw = (String) value;
        if (raw.length() > 2048) return "Dependency metadata too long";
        for (String item : raw.split(",")) {
            if (item.trim().isEmpty()) continue;
            String[] parts = item.trim().split("@", -1);
            if (parts.length != 2 || !parts[0].matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return "Invalid dependency: " + item;
            try {
                long min = Long.parseLong(parts[1]);
                if (min < 0 || versionCode(c.getPackageManager().getPackageInfo(parts[0], 0)) < min) return "Dependency version too old: " + item;
            } catch (Exception e) { return "Missing or invalid dependency: " + item; }
        }
        return null;
    }
}
