package com.liskovsoft.smartyoutubetv2.common.clash;

import android.content.Context;
import android.os.Build;

import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.proxy.PasswdInetSocketAddress;
import com.liskovsoft.smartyoutubetv2.common.proxy.Proxy;
import com.liskovsoft.smartyoutubetv2.common.proxy.ProxyManager;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Manages the embedded Mihomo (Clash.Meta) core executable running as an in-app sidecar
 * and wires SmartTube's ProxyManager / OkHttpClient to route traffic through 127.0.0.1:7890.
 */
public class MihomoCoreManager {
    private static final String TAG = MihomoCoreManager.class.getSimpleName();
    private static final String CORE_LIB_NAME = "libmihomo.so";
    private static final String ACTIVE_CONFIG_NAME = "config.yaml";
    private static final int MAX_LOG_LINES = 200;

    private static volatile MihomoCoreManager sInstance;

    private final Context mContext;
    private final ClashData mClashData;
    private final ClashProfileManager mProfileManager;
    private final Deque<String> mLogBuffer = new ArrayDeque<>(MAX_LOG_LINES);
    private final Object mProcessLock = new Object();

    private Process mProcess;
    private volatile boolean mRunning;
    private volatile boolean mProxyActiveAtBoot;
    private volatile String mLastError = "";
    private volatile String mCoreVersion = "";

    private MihomoCoreManager(Context context) {
        mContext = context.getApplicationContext();
        mClashData = ClashData.instance(mContext);
        mProfileManager = new ClashProfileManager(mContext);
    }

    public static MihomoCoreManager instance(Context context) {
        if (sInstance == null) {
            synchronized (MihomoCoreManager.class) {
                if (sInstance == null) {
                    sInstance = new MihomoCoreManager(context);
                }
            }
        }
        return sInstance;
    }

    public ClashProfileManager getProfileManager() {
        return mProfileManager;
    }

    public ClashApiClient getApiClient() {
        return new ClashApiClient(mClashData.getApiPort());
    }

    public File getCoreBinaryFile() {
        String nativeDir = mContext.getApplicationInfo().nativeLibraryDir;
        if (nativeDir == null) {
            return null;
        }
        return new File(nativeDir, CORE_LIB_NAME);
    }

    public boolean isCoreBinaryAvailable() {
        File bin = getCoreBinaryFile();
        return bin != null && bin.exists() && bin.canExecute();
    }

    public boolean isRunning() {
        synchronized (mProcessLock) {
            if (mProcess == null) {
                mRunning = false;
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mRunning = mProcess.isAlive();
            } else {
                try {
                    mProcess.exitValue();
                    mRunning = false;
                } catch (IllegalThreadStateException e) {
                    mRunning = true;
                }
            }
            return mRunning;
        }
    }

    public String getLastError() {
        return mLastError;
    }

    public String getCoreVersion() {
        return mCoreVersion;
    }

    public List<String> getLogs() {
        synchronized (mLogBuffer) {
            return new ArrayList<>(mLogBuffer);
        }
    }

    public void appendLog(String line) {
        if (line == null) return;
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (mLogBuffer) {
            if (mLogBuffer.size() >= MAX_LOG_LINES) {
                mLogBuffer.removeFirst();
            }
            mLogBuffer.addLast("[" + ts + "] " + line);
        }
    }

    /**
     * Auto-starts Mihomo during SmartTube SplashPresenter initialization if enabled.
     */
    public void autoStartIfEnabled() {
        if (!mClashData.isEnabled() || !mClashData.isAutoStart()) {
            return;
        }
        ClashProfileManager.Profile active = mProfileManager.getActiveProfile();
        if (active == null) {
            appendLog("开机自启跳过：尚未导入任何 Clash 订阅配置");
            return;
        }
        boolean ok = start(true);
        if (ok) {
            mProxyActiveAtBoot = true;
        } else {
            Log.e(TAG, "Failed to auto-start Mihomo: " + mLastError);
        }
    }

    /**
     * Returns true if Clash was started AFTER app boot (meaning Retrofit/OAuth OkHttpClient
     * singletons may have cached direct no-proxy connections and need an app rebirth).
     */
    public boolean needsAppRestartForProxy() {
        return !mProxyActiveAtBoot && isRunning();
    }

    /**
     * Cleanly terminates child Mihomo/WebServer processes (keeping Clash enabled in prefs)
     * and triggers ProcessPhoenix rebirth so Retrofit/OAuth clients initialize with proxy.
     */
    public void restartAppWithClash(Context context) {
        final Context appCtx = context != null ? context.getApplicationContext() : mContext;
        mClashData.setEnabled(true);
        mClashData.setAutoStart(true);
        appendLog("首次启用 Clash 代理，即将自动重启 FreeTube 以接管登录与全部接口流量...");
        Utils.post(() -> MessageHelpers.showLongMessage(appCtx,
                "内置 Clash 已就绪，正在自动重启以接管全部流量..."));
        Utils.postDelayed(() -> {
            stopProcessOnly();
            ClashWebServer.instance(appCtx).stop();
            Utils.restartTheApp(appCtx);
        }, 1200);
    }

    private void stopProcessOnly() {
        synchronized (mProcessLock) {
            if (mProcess != null) {
                try {
                    mProcess.destroy();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        mProcess.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
                mProcess = null;
            }
            mRunning = false;
        }
    }

    /**
     * Starts Mihomo sidecar and configures SmartTube's in-app proxy to 127.0.0.1:mixedPort.
     */
    public boolean start(boolean waitForReady) {
        synchronized (mProcessLock) {
            if (isRunning()) {
                applySmartTubeProxy(true);
                return true;
            }

            mLastError = "";
            File coreBin = getCoreBinaryFile();
            if (coreBin == null || !coreBin.exists()) {
                mLastError = "未找到内置 Mihomo 内核文件 (" + CORE_LIB_NAME + ")，请确认 APK 包含当前设备架构";
                appendLog("ERROR: " + mLastError);
                return false;
            }
            if (!coreBin.canExecute()) {
                coreBin.setExecutable(true, false);
            }

            ClashProfileManager.Profile activeProfile = mProfileManager.getActiveProfile();
            if (activeProfile == null) {
                mLastError = "请先导入 Clash 订阅或 YAML 配置";
                appendLog("ERROR: " + mLastError);
                return false;
            }

            String rawYaml = mProfileManager.readProfileYaml(activeProfile.id);
            if (rawYaml == null || rawYaml.trim().isEmpty()) {
                mLastError = "当前配置文件内容为空，请重新更新订阅";
                appendLog("ERROR: " + mLastError);
                return false;
            }

            int mixedPort = mClashData.getMixedPort();
            int apiPort = mClashData.getApiPort();
            String mode = mClashData.getMode();
            String patchedYaml = ClashConfigPatcher.patch(rawYaml, mixedPort, apiPort, mode);

            File clashDir = mProfileManager.getClashDir();
            if (!clashDir.exists()) {
                clashDir.mkdirs();
            }
            ensureGeoFilesExtracted(clashDir);
            File activeConfigFile = new File(clashDir, ACTIVE_CONFIG_NAME);
            if (!ClashProfileManager.writeFileText(activeConfigFile, patchedYaml)) {
                mLastError = "写入运行配置 config.yaml 失败";
                appendLog("ERROR: " + mLastError);
                return false;
            }

            try {
                appendLog("启动 Mihomo 内核 (配置: " + activeProfile.name + ", 端口: " + mixedPort + ", 模式: " + mode + ")...");
                ProcessBuilder pb = new ProcessBuilder(
                        coreBin.getAbsolutePath(),
                        "-d", clashDir.getAbsolutePath(),
                        "-f", activeConfigFile.getAbsolutePath()
                );
                pb.directory(clashDir);
                pb.redirectErrorStream(true);
                mProcess = pb.start();
                mRunning = true;

                final Process proc = mProcess;
                Thread logThread = new Thread(() -> readProcessOutput(proc), "MihomoLogReader");
                logThread.setDaemon(true);
                logThread.start();
            } catch (Exception e) {
                mLastError = "启动 Mihomo 进程失败: " + e.getMessage();
                appendLog("ERROR: " + mLastError);
                mProcess = null;
                mRunning = false;
                return false;
            }
        }

        boolean ready = !waitForReady || waitUntilApiReady(3500);
        if (!ready && !isRunning()) {
            mLastError = "Mihomo 内核启动后异常退出，请查看运行日志排查订阅格式";
            appendLog("ERROR: " + mLastError);
            return false;
        }

        mClashData.setEnabled(true);
        applySmartTubeProxy(true);

        // Restore previously selected nodes in background (and ensure GLOBAL isn't stuck on DIRECT)
        new Thread(() -> {
            restoreSelectedNodes();
            if (ClashData.MODE_GLOBAL.equals(mClashData.getMode())) {
                ensureGlobalGroupHasProxy();
            }
        }, "MihomoRestoreNodes").start();
        return true;
    }

    public void stop() {
        synchronized (mProcessLock) {
            if (mProcess != null) {
                try {
                    mProcess.destroy();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        mProcess.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
                mProcess = null;
            }
            mRunning = false;
        }
        mClashData.setEnabled(false);
        applySmartTubeProxy(false);
        appendLog("Mihomo 内核已停止，SmartTube 已恢复直连");
    }

    public boolean restart() {
        synchronized (mProcessLock) {
            if (mProcess != null) {
                try {
                    mProcess.destroy();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        mProcess.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
                mProcess = null;
            }
            mRunning = false;
        }
        return start(true);
    }

    /**
     * Switches proxy mode (rule / global / direct) live via API if running.
     */
    public boolean setMode(String mode) {
        mClashData.setMode(mode);
        if (isRunning()) {
            boolean ok = getApiClient().setMode(mode);
            appendLog("切换代理模式 -> " + mode + (ok ? " (成功)" : " (失败)"));
            if (ok && ClashData.MODE_GLOBAL.equals(mode)) {
                ensureGlobalGroupHasProxy();
            }
            return ok;
        }
        return true;
    }

    /**
     * Wires SmartTube's ProxyManager & OkHttpClient to route through 127.0.0.1:mixedPort.
     */
    private void applySmartTubeProxy(boolean enable) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
                return;
            }
            ProxyManager proxyManager = new ProxyManager(mContext);
            PlayerTweaksData tweaksData = PlayerTweaksData.instance(mContext);
            GeneralData generalData = GeneralData.instance(mContext);

            if (enable) {
                int port = mClashData.getMixedPort();
                Proxy localProxy = new Proxy(
                        Proxy.Type.HTTP,
                        PasswdInetSocketAddress.createUnresolved("127.0.0.1", port, null, null)
                );
                // OkHttp data source honors Java proxy properties for both API & ExoPlayer video streams
                tweaksData.setPlayerDataSource(PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP);
                generalData.setProxyEnabled(true);
                proxyManager.saveProxyInfoToPrefs(localProxy, true);
                proxyManager.configureSystemProxy();
                OkHttpManager.unhold();
                appendLog("已接管 SmartTube 流量 -> http://127.0.0.1:" + port + " (OkHttp 引擎)");
            } else {
                // Only clear proxy if it was pointing to our local Clash port
                if ("127.0.0.1".equals(proxyManager.getProxyHost())
                        && proxyManager.getProxyPort() == mClashData.getMixedPort()) {
                    generalData.setProxyEnabled(false);
                    proxyManager.saveProxyInfoToPrefs(Proxy.NO_PROXY, false);
                    proxyManager.configureSystemProxy();
                    OkHttpManager.unhold();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to apply SmartTube proxy", e);
            appendLog("代理接管异常: " + e.getMessage());
        }
    }

    private boolean waitUntilApiReady(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ClashApiClient api = getApiClient();
        while (System.currentTimeMillis() < deadline) {
            if (!isRunning()) {
                return false;
            }
            String ver = api.getVersion();
            if (ver != null && !ver.isEmpty()) {
                mCoreVersion = ver;
                appendLog("Mihomo 内核就绪: " + ver);
                return true;
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return isRunning();
    }

    /**
     * In Mihomo, the built-in GLOBAL group defaults to DIRECT. When the user selects
     * Global mode, automatically switch GLOBAL to the main proxy group / first real node
     * if it is currently pointing to DIRECT or REJECT.
     */
    private void ensureGlobalGroupHasProxy() {
        try {
            ClashApiClient api = getApiClient();
            ClashApiClient.ProxiesSnapshot snap = api.getProxies();
            ClashApiClient.ProxyGroup globalGroup = null;
            for (ClashApiClient.ProxyGroup g : snap.groups) {
                if ("GLOBAL".equals(g.name)) {
                    globalGroup = g;
                    break;
                }
            }
            if (globalGroup == null) {
                return;
            }
            String current = globalGroup.now == null ? "" : globalGroup.now;
            if (!current.isEmpty()
                    && !"DIRECT".equalsIgnoreCase(current)
                    && !"REJECT".equalsIgnoreCase(current)
                    && !"COMPATIBLE".equalsIgnoreCase(current)) {
                return;
            }
            // Prefer the first non-GLOBAL Selector/URLTest group from the subscription
            String candidate = null;
            for (ClashApiClient.ProxyGroup g : snap.groups) {
                if (!"GLOBAL".equals(g.name) && globalGroup.all.contains(g.name)) {
                    candidate = g.name;
                    break;
                }
            }
            // Fallback to first real proxy node in GLOBAL
            if (candidate == null) {
                for (String n : globalGroup.all) {
                    if (!"DIRECT".equalsIgnoreCase(n)
                            && !"REJECT".equalsIgnoreCase(n)
                            && !"COMPATIBLE".equalsIgnoreCase(n)
                            && !"PASS".equalsIgnoreCase(n)) {
                        candidate = n;
                        break;
                    }
                }
            }
            if (candidate != null) {
                if (api.selectProxy("GLOBAL", candidate)) {
                    mClashData.saveSelectedNode("GLOBAL", candidate);
                    appendLog("全局模式自动选定代理: " + candidate);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void restoreSelectedNodes() {
        try {
            ClashApiClient api = getApiClient();
            Map<String, String> saved = mClashData.getSelectedNodes();
            for (Map.Entry<String, String> entry : saved.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isEmpty()
                        && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    api.selectProxy(entry.getKey(), entry.getValue());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static final String GEO_BUNDLE_VERSION = "lite_v1";

    private void ensureGeoFilesExtracted(File clashDir) {
        File verFile = new File(clashDir, ".geo_ver");
        boolean forceRefresh = !verFile.exists()
                || !GEO_BUNDLE_VERSION.equals(ClashProfileManager.readFileText(verFile).trim());
        String[] geoFiles = {"GeoSite.dat", "GeoIP.dat", "Country.mmdb"};
        for (String name : geoFiles) {
            File target = new File(clashDir, name);
            if (!forceRefresh && target.exists() && target.length() > 1024) {
                continue;
            }
            try (InputStream is = mContext.getAssets().open("clash/" + name);
                 FileOutputStream fos = new FileOutputStream(target)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                }
                fos.flush();
                appendLog("已释放内置规则库: " + name + " (" + target.length() + " bytes)");
            } catch (Exception e) {
                appendLog("警告: 释放内置规则库 " + name + " 失败: " + e.getMessage());
            }
        }
        if (forceRefresh) {
            ClashProfileManager.writeFileText(verFile, GEO_BUNDLE_VERSION);
        }
    }

    private void readProcessOutput(Process proc) {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), Charset.forName("UTF-8")))) {
            String line;
            while ((line = br.readLine()) != null) {
                appendLog(line);
            }
        } catch (Exception ignored) {
        } finally {
            synchronized (mProcessLock) {
                if (mProcess == proc) {
                    mRunning = false;
                }
            }
        }
    }
}
