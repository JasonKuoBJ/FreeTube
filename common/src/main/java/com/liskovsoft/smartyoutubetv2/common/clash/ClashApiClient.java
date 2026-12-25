package com.liskovsoft.smartyoutubetv2.common.clash;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Lightweight REST API client for Mihomo's external-controller (127.0.0.1:9090).
 * Always uses Proxy.NO_PROXY so local control traffic never loops through Clash itself.
 */
public class ClashApiClient {
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 8000;

    private final int mApiPort;

    public ClashApiClient(int apiPort) {
        mApiPort = apiPort;
    }

    public static class ProxyNode {
        public String name;
        public String type;
        public int delay; // -1 = untested/timeout
    }

    public static class ProxyGroup {
        public String name;
        public String type; // Selector, URLTest, Fallback, LoadBalance
        public String now;
        public List<String> all = new ArrayList<>();
    }

    public static class ProxiesSnapshot {
        public List<ProxyGroup> groups = new ArrayList<>();
        public Map<String, ProxyNode> nodes = new HashMap<>();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + mApiPort;
    }

    public String getVersion() {
        try {
            String resp = request("GET", "/version", null, 2000);
            if (resp != null) {
                JSONObject obj = new JSONObject(resp);
                return obj.optString("version", "");
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public boolean isAlive() {
        String ver = getVersion();
        return ver != null && !ver.isEmpty();
    }

    public boolean setMode(String mode) {
        try {
            JSONObject body = new JSONObject();
            body.put("mode", mode);
            return request("PATCH", "/configs", body.toString(), READ_TIMEOUT_MS) != null;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean reloadConfig(String configPath) {
        try {
            JSONObject body = new JSONObject();
            body.put("path", configPath);
            return request("PUT", "/configs?force=true", body.toString(), READ_TIMEOUT_MS) != null;
        } catch (Exception e) {
            return false;
        }
    }

    public ProxiesSnapshot getProxies() {
        ProxiesSnapshot snapshot = new ProxiesSnapshot();
        try {
            String resp = request("GET", "/proxies", null, READ_TIMEOUT_MS);
            if (resp == null) {
                return snapshot;
            }
            JSONObject root = new JSONObject(resp);
            JSONObject proxiesObj = root.optJSONObject("proxies");
            if (proxiesObj == null) {
                return snapshot;
            }

            List<String> globalOrder = new ArrayList<>();
            JSONObject globalObj = proxiesObj.optJSONObject("GLOBAL");
            if (globalObj != null) {
                JSONArray allArr = globalObj.optJSONArray("all");
                if (allArr != null) {
                    for (int i = 0; i < allArr.length(); i++) {
                        globalOrder.add(allArr.optString(i));
                    }
                }
            }

            Iterator<String> keys = proxiesObj.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                JSONObject item = proxiesObj.optJSONObject(name);
                if (item == null) {
                    continue;
                }
                String type = item.optString("type", "");
                int lastDelay = -1;
                JSONArray history = item.optJSONArray("history");
                if (history != null && history.length() > 0) {
                    JSONObject last = history.optJSONObject(history.length() - 1);
                    if (last != null) {
                        int d = last.optInt("delay", 0);
                        if (d > 0) {
                            lastDelay = d;
                        }
                    }
                }

                ProxyNode node = new ProxyNode();
                node.name = name;
                node.type = type;
                node.delay = lastDelay;
                snapshot.nodes.put(name, node);

                if (isGroupType(type) && !"GLOBAL".equals(name)) {
                    ProxyGroup group = new ProxyGroup();
                    group.name = name;
                    group.type = type;
                    group.now = item.optString("now", "");
                    JSONArray allArr = item.optJSONArray("all");
                    if (allArr != null) {
                        for (int i = 0; i < allArr.length(); i++) {
                            group.all.add(allArr.optString(i));
                        }
                    }
                    snapshot.groups.add(group);
                }
            }

            // Sort groups in the order they appear in GLOBAL, with Selector groups first
            Collections.sort(snapshot.groups, (a, b) -> {
                int ia = globalOrder.indexOf(a.name);
                int ib = globalOrder.indexOf(b.name);
                if (ia >= 0 && ib >= 0) {
                    return Integer.compare(ia, ib);
                }
                if (ia >= 0) return -1;
                if (ib >= 0) return 1;
                return a.name.compareToIgnoreCase(b.name);
            });

            // Append GLOBAL at the end if user wants to pick node in Global mode
            if (globalObj != null) {
                ProxyGroup globalGroup = new ProxyGroup();
                globalGroup.name = "GLOBAL";
                globalGroup.type = "Selector";
                globalGroup.now = globalObj.optString("now", "");
                JSONArray allArr = globalObj.optJSONArray("all");
                if (allArr != null) {
                    for (int i = 0; i < allArr.length(); i++) {
                        globalGroup.all.add(allArr.optString(i));
                    }
                }
                snapshot.groups.add(globalGroup);
            }
        } catch (Exception ignored) {
        }
        return snapshot;
    }

    public boolean selectProxy(String groupName, String nodeName) {
        try {
            String encodedGroup = encodePathSegment(groupName);
            JSONObject body = new JSONObject();
            body.put("name", nodeName);
            return request("PUT", "/proxies/" + encodedGroup, body.toString(), READ_TIMEOUT_MS) != null;
        } catch (Exception e) {
            return false;
        }
    }

    public int testProxyDelay(String proxyName, String testUrl, int timeoutMs) {
        try {
            String encodedName = encodePathSegment(proxyName);
            String encodedUrl = URLEncoder.encode(testUrl, "UTF-8");
            String path = "/proxies/" + encodedName + "/delay?timeout=" + timeoutMs + "&url=" + encodedUrl;
            String resp = request("GET", path, null, timeoutMs + 2000);
            if (resp != null) {
                JSONObject obj = new JSONObject(resp);
                int delay = obj.optInt("delay", -1);
                return delay > 0 ? delay : -1;
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    public Map<String, Integer> testGroupDelay(String groupName, String testUrl, int timeoutMs) {
        Map<String, Integer> delays = new HashMap<>();
        try {
            String encodedGroup = encodePathSegment(groupName);
            String encodedUrl = URLEncoder.encode(testUrl, "UTF-8");
            String path = "/group/" + encodedGroup + "/delay?timeout=" + timeoutMs + "&url=" + encodedUrl;
            String resp = request("GET", path, null, timeoutMs + 4000);
            if (resp != null) {
                JSONObject obj = new JSONObject(resp);
                Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    int d = obj.optInt(k, -1);
                    if (d > 0) {
                        delays.put(k, d);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return delays;
    }

    private static boolean isGroupType(String type) {
        return "Selector".equalsIgnoreCase(type)
                || "URLTest".equalsIgnoreCase(type)
                || "Fallback".equalsIgnoreCase(type)
                || "LoadBalance".equalsIgnoreCase(type);
    }

    private static String encodePathSegment(String segment) throws Exception {
        return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
    }

    private String request(String method, String path, String jsonBody, int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl() + path);
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            if ("PATCH".equals(method)) {
                // Android HttpURLConnection supports PATCH on newer APIs; fallback via header if needed
                try {
                    conn.setRequestMethod("PATCH");
                } catch (Exception e) {
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                }
            } else {
                conn.setRequestMethod(method);
            }
            conn.setRequestProperty("Accept", "application/json");

            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                byte[] bytes = jsonBody.getBytes(Charset.forName("UTF-8"));
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }

            int code = conn.getResponseCode();
            if (code == 204) {
                return "";
            }
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) {
                return (code >= 200 && code < 300) ? "" : null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, Charset.forName("UTF-8")))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return (code >= 200 && code < 300) ? sb.toString() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
