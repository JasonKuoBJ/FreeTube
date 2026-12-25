package com.liskovsoft.smartyoutubetv2.common.clash;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Manages Clash subscription profiles (download, parse subscription-userinfo, store YAML).
 */
public class ClashProfileManager {
    private static final String PROFILES_INDEX = "profiles.json";
    private static final String PROFILES_DIR = "profiles";
    private static final String CLASH_USER_AGENT = "clash-verge/v2.0.3";

    private final Context mContext;
    private final File mClashDir;
    private final File mProfilesDir;
    private final File mIndexFile;

    public static class Profile {
        public String id;
        public String name;
        public String url; // empty for local/pasted YAML
        public long updatedAt;
        public long uploadBytes;
        public long downloadBytes;
        public long totalBytes;
        public long expireEpochSec;

        public String getTrafficSummary() {
            if (totalBytes <= 0) {
                return "";
            }
            long used = uploadBytes + downloadBytes;
            return formatBytes(used) + " / " + formatBytes(totalBytes);
        }

        private static String formatBytes(long bytes) {
            if (bytes < 1024L * 1024L) {
                return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
            } else if (bytes < 1024L * 1024L * 1024L) {
                return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
            } else {
                return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
            }
        }
    }

    public static class DownloadResult {
        public boolean success;
        public String error;
        public Profile profile;
    }

    public ClashProfileManager(Context context) {
        mContext = context.getApplicationContext();
        mClashDir = new File(mContext.getFilesDir(), "clash");
        mProfilesDir = new File(mClashDir, PROFILES_DIR);
        mIndexFile = new File(mClashDir, PROFILES_INDEX);
        if (!mProfilesDir.exists()) {
            mProfilesDir.mkdirs();
        }
    }

    public File getClashDir() {
        return mClashDir;
    }

    public File getProfileFile(String profileId) {
        return new File(mProfilesDir, profileId + ".yaml");
    }

    public synchronized List<Profile> listProfiles() {
        List<Profile> list = new ArrayList<>();
        if (!mIndexFile.exists()) {
            return list;
        }
        try {
            String json = readFileText(mIndexFile);
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Profile p = new Profile();
                p.id = o.optString("id");
                p.name = o.optString("name");
                p.url = o.optString("url", "");
                p.updatedAt = o.optLong("updatedAt", 0);
                p.uploadBytes = o.optLong("uploadBytes", 0);
                p.downloadBytes = o.optLong("downloadBytes", 0);
                p.totalBytes = o.optLong("totalBytes", 0);
                p.expireEpochSec = o.optLong("expireEpochSec", 0);
                if (p.id != null && !p.id.isEmpty()) {
                    list.add(p);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public synchronized Profile getProfile(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (Profile p : listProfiles()) {
            if (id.equals(p.id)) {
                return p;
            }
        }
        return null;
    }

    public synchronized Profile getActiveProfile() {
        String activeId = ClashData.instance(mContext).getActiveProfileId();
        Profile active = getProfile(activeId);
        if (active != null) {
            return active;
        }
        List<Profile> all = listProfiles();
        if (!all.isEmpty()) {
            ClashData.instance(mContext).setActiveProfileId(all.get(0).id);
            return all.get(0);
        }
        return null;
    }

    public synchronized String readProfileYaml(String profileId) {
        File f = getProfileFile(profileId);
        if (!f.exists()) {
            return null;
        }
        return readFileText(f);
    }

    public DownloadResult importFromUrl(String name, String url, boolean useLocalProxyIfRunning) {
        DownloadResult res = new DownloadResult();
        if (url == null || (!url.trim().startsWith("http://") && !url.trim().startsWith("https://"))) {
            res.error = "订阅链接必须以 http:// 或 https:// 开头";
            return res;
        }
        String cleanUrl = url.trim();
        HttpFetchResult fetched = fetchSubscriptionWithFallback(cleanUrl, useLocalProxyIfRunning);
        if (fetched.error != null || fetched.body == null) {
            res.error = fetched.error != null ? fetched.error : "下载订阅失败";
            return res;
        }
        if (!ClashConfigPatcher.looksLikeClashYaml(fetched.body)) {
            res.error = "订阅内容不是有效的 Clash YAML 配置（请确认使用的是 Clash / Mihomo 订阅链接）";
            return res;
        }

        Profile profile = new Profile();
        profile.id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        profile.name = (name == null || name.trim().isEmpty()) ? deriveNameFromUrl(cleanUrl) : name.trim();
        profile.url = cleanUrl;
        profile.updatedAt = System.currentTimeMillis();
        parseUserInfoHeader(fetched.userInfoHeader, profile);

        if (!writeFileText(getProfileFile(profile.id), fetched.body)) {
            res.error = "保存配置文件失败";
            return res;
        }

        synchronized (this) {
            List<Profile> profiles = listProfiles();
            profiles.add(profile);
            saveIndex(profiles);
            ClashData.instance(mContext).setActiveProfileId(profile.id);
        }

        res.success = true;
        res.profile = profile;
        return res;
    }

    public DownloadResult updateProfile(String profileId, boolean useLocalProxyIfRunning) {
        DownloadResult res = new DownloadResult();
        Profile existing = getProfile(profileId);
        if (existing == null) {
            res.error = "未找到该配置";
            return res;
        }
        if (existing.url == null || existing.url.trim().isEmpty()) {
            res.error = "本地导入的配置没有订阅链接，无法在线更新";
            return res;
        }

        HttpFetchResult fetched = fetchSubscriptionWithFallback(existing.url.trim(), useLocalProxyIfRunning);
        if (fetched.error != null || fetched.body == null) {
            res.error = fetched.error != null ? fetched.error : "更新订阅失败";
            return res;
        }
        if (!ClashConfigPatcher.looksLikeClashYaml(fetched.body)) {
            res.error = "更新失败：返回内容不是有效的 Clash YAML 配置";
            return res;
        }

        if (!writeFileText(getProfileFile(existing.id), fetched.body)) {
            res.error = "写入更新后的配置文件失败";
            return res;
        }

        synchronized (this) {
            List<Profile> profiles = listProfiles();
            for (Profile p : profiles) {
                if (p.id.equals(existing.id)) {
                    p.updatedAt = System.currentTimeMillis();
                    parseUserInfoHeader(fetched.userInfoHeader, p);
                    existing = p;
                    break;
                }
            }
            saveIndex(profiles);
        }

        res.success = true;
        res.profile = existing;
        return res;
    }

    public DownloadResult importRawYaml(String name, String rawYaml) {
        DownloadResult res = new DownloadResult();
        if (!ClashConfigPatcher.looksLikeClashYaml(rawYaml)) {
            res.error = "内容不是有效的 Clash YAML 配置";
            return res;
        }
        Profile profile = new Profile();
        profile.id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        profile.name = (name == null || name.trim().isEmpty()) ? "本地配置" : name.trim();
        profile.url = "";
        profile.updatedAt = System.currentTimeMillis();

        if (!writeFileText(getProfileFile(profile.id), rawYaml)) {
            res.error = "保存配置文件失败";
            return res;
        }

        synchronized (this) {
            List<Profile> profiles = listProfiles();
            profiles.add(profile);
            saveIndex(profiles);
            ClashData.instance(mContext).setActiveProfileId(profile.id);
        }

        res.success = true;
        res.profile = profile;
        return res;
    }

    public synchronized boolean deleteProfile(String profileId) {
        List<Profile> profiles = listProfiles();
        boolean removed = false;
        for (int i = profiles.size() - 1; i >= 0; i--) {
            if (profiles.get(i).id.equals(profileId)) {
                profiles.remove(i);
                removed = true;
            }
        }
        if (removed) {
            File f = getProfileFile(profileId);
            if (f.exists()) {
                f.delete();
            }
            saveIndex(profiles);
            String activeId = ClashData.instance(mContext).getActiveProfileId();
            if (profileId.equals(activeId)) {
                ClashData.instance(mContext).setActiveProfileId(profiles.isEmpty() ? "" : profiles.get(0).id);
            }
        }
        return removed;
    }

    private synchronized void saveIndex(List<Profile> profiles) {
        try {
            JSONArray arr = new JSONArray();
            for (Profile p : profiles) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("url", p.url == null ? "" : p.url);
                o.put("updatedAt", p.updatedAt);
                o.put("uploadBytes", p.uploadBytes);
                o.put("downloadBytes", p.downloadBytes);
                o.put("totalBytes", p.totalBytes);
                o.put("expireEpochSec", p.expireEpochSec);
                arr.put(o);
            }
            writeFileText(mIndexFile, arr.toString(2));
        } catch (Exception ignored) {
        }
    }

    private static class HttpFetchResult {
        String body;
        String userInfoHeader;
        String error;
    }

    private HttpFetchResult fetchSubscriptionWithFallback(String urlStr, boolean useLocalProxyIfRunning) {
        // First try direct connection (works for mainland-accessible subscription URLs and avoids proxy loops)
        HttpFetchResult directRes = fetchUrl(urlStr, Proxy.NO_PROXY);
        if (directRes.error == null && directRes.body != null) {
            return directRes;
        }
        // If direct failed and Mihomo is currently running, retry via local Clash proxy
        if (useLocalProxyIfRunning) {
            int port = ClashData.instance(mContext).getMixedPort();
            Proxy localProxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port));
            HttpFetchResult proxyRes = fetchUrl(urlStr, localProxy);
            if (proxyRes.error == null && proxyRes.body != null) {
                return proxyRes;
            }
        }
        return directRes;
    }

    private HttpFetchResult fetchUrl(String urlStr, Proxy proxy) {
        HttpFetchResult result = new HttpFetchResult();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection(proxy);
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", CLASH_USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                result.error = "服务器返回错误状态码: HTTP " + code;
                return result;
            }
            result.userInfoHeader = conn.getHeaderField("subscription-userinfo");
            StringBuilder sb = new StringBuilder();
            try (InputStream is = conn.getInputStream();
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, Charset.forName("UTF-8")))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            result.body = sb.toString();
        } catch (Exception e) {
            result.error = "网络请求失败: " + e.getMessage();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return result;
    }

    private static void parseUserInfoHeader(String header, Profile profile) {
        if (header == null || header.trim().isEmpty()) {
            return;
        }
        String[] parts = header.split(";");
        for (String part : parts) {
            String[] kv = part.trim().split("=");
            if (kv.length != 2) continue;
            String k = kv[0].trim().toLowerCase(Locale.US);
            try {
                long v = Long.parseLong(kv[1].trim());
                if ("upload".equals(k)) profile.uploadBytes = v;
                else if ("download".equals(k)) profile.downloadBytes = v;
                else if ("total".equals(k)) profile.totalBytes = v;
                else if ("expire".equals(k)) profile.expireEpochSec = v;
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static String deriveNameFromUrl(String urlStr) {
        try {
            URL u = new URL(urlStr);
            String host = u.getHost();
            if (host != null && !host.isEmpty()) {
                return host;
            }
        } catch (Exception ignored) {
        }
        return "Clash 订阅";
    }

    public static String readFileText(File file) {
        try (FileInputStream fis = new FileInputStream(file);
             BufferedReader br = new BufferedReader(new InputStreamReader(fis, Charset.forName("UTF-8")))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean writeFileText(File file, String content) {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(content.getBytes(Charset.forName("UTF-8")));
                fos.flush();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
