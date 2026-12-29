package com.nasme.desktop;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Configures and cleanly restores the OS system proxy on Windows 10/11 and Linux Mint
 * (Cinnamon / GNOME / MATE) so browsers and apps route through NASME automatically.
 */
public final class SystemProxyHelper {

    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final boolean IS_LINUX =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");

    private static volatile boolean proxyAppliedByUs = false;
    private static volatile String savedGsettingsMode = "none";

    private SystemProxyHelper() {}

    public static String platformLabel() {
        if (IS_WINDOWS) return "Windows";
        if (IS_LINUX) return "Linux Mint / GNOME";
        return System.getProperty("os.name", "Desktop");
    }

    public static synchronized boolean enableProxy(int httpPort, int socksPort) {
        if (httpPort <= 0 && socksPort <= 0) return false;
        try {
            if (IS_WINDOWS) {
                return enableWindowsProxy(httpPort);
            }
            if (IS_LINUX) {
                return enableLinuxGsettingsProxy(httpPort, socksPort);
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized void restoreProxy() {
        if (!proxyAppliedByUs) return;
        try {
            if (IS_WINDOWS) {
                disableWindowsProxy();
            } else if (IS_LINUX) {
                restoreLinuxGsettingsProxy();
            }
        } catch (Throwable ignored) {
        } finally {
            proxyAppliedByUs = false;
        }
    }

    public static boolean isApplied() {
        return proxyAppliedByUs;
    }

    private static boolean enableWindowsProxy(int httpPort) {
        String key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
        int r1 = execCode("reg", "add", key, "/v", "ProxyServer", "/t", "REG_SZ",
                "/d", "127.0.0.1:" + httpPort, "/f");
        int r2 = execCode("reg", "add", key, "/v", "ProxyOverride", "/t", "REG_SZ",
                "/d", "localhost;127.0.0.1;<local>", "/f");
        int r3 = execCode("reg", "add", key, "/v", "ProxyEnable", "/t", "REG_DWORD",
                "/d", "1", "/f");
        notifyWindowsProxyChanged();
        boolean ok = (r1 == 0 && r2 == 0 && r3 == 0);
        if (ok) proxyAppliedByUs = true;
        return ok;
    }

    private static void disableWindowsProxy() {
        String key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
        execCode("reg", "add", key, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "0", "/f");
        notifyWindowsProxyChanged();
    }

    private static void notifyWindowsProxyChanged() {
        // Tell WinINet (Chrome, Edge, system apps) to reload proxy settings immediately
        String ps = "$sig = '[DllImport(\"wininet.dll\")] public static extern bool InternetSetOption(IntPtr h, int o, IntPtr b, int l);'; "
                + "$t = Add-Type -MemberDefinition $sig -Name WinInet -Namespace Nasme -PassThru; "
                + "[void]$t::InternetSetOption([IntPtr]::Zero, 39, [IntPtr]::Zero, 0); "
                + "[void]$t::InternetSetOption([IntPtr]::Zero, 37, [IntPtr]::Zero, 0);";
        execCode("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps);
    }

    private static boolean enableLinuxGsettingsProxy(int httpPort, int socksPort) {
        String prev = execOutput("gsettings", "get", "org.gnome.system.proxy", "mode").trim();
        if (prev.startsWith("'") && prev.endsWith("'") && prev.length() >= 2) {
            savedGsettingsMode = prev.substring(1, prev.length() - 1);
        } else {
            savedGsettingsMode = "none";
        }
        if (httpPort > 0) {
            execCode("gsettings", "set", "org.gnome.system.proxy.http", "host", "127.0.0.1");
            execCode("gsettings", "set", "org.gnome.system.proxy.http", "port", String.valueOf(httpPort));
            execCode("gsettings", "set", "org.gnome.system.proxy.https", "host", "127.0.0.1");
            execCode("gsettings", "set", "org.gnome.system.proxy.https", "port", String.valueOf(httpPort));
        }
        if (socksPort > 0) {
            execCode("gsettings", "set", "org.gnome.system.proxy.socks", "host", "127.0.0.1");
            execCode("gsettings", "set", "org.gnome.system.proxy.socks", "port", String.valueOf(socksPort));
        }
        execCode("gsettings", "set", "org.gnome.system.proxy", "ignore-hosts",
                "['localhost', '127.0.0.0/8', '::1']");
        int r = execCode("gsettings", "set", "org.gnome.system.proxy", "mode", "manual");
        if (r == 0) {
            proxyAppliedByUs = true;
            return true;
        }
        return false;
    }

    private static void restoreLinuxGsettingsProxy() {
        String mode = (savedGsettingsMode == null || savedGsettingsMode.isBlank()) ? "none" : savedGsettingsMode;
        execCode("gsettings", "set", "org.gnome.system.proxy", "mode", mode);
    }

    private static int execCode(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.waitFor(5, TimeUnit.SECONDS);
            return p.exitValue();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String execOutput(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            p.waitFor(5, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
