package com.liskovsoft.smartyoutubetv2.common.clash;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight built-in LAN WebUI server (port 9099) so Android TV users can scan a QR code
 * with their phone to easily paste Clash subscription URLs, upload YAML, switch nodes, and test latency.
 */
public class ClashWebServer {
    private static volatile ClashWebServer sInstance;

    private final Context mContext;
    private final Object mLock = new Object();
    private ServerSocket mServerSocket;
    private Thread mAcceptThread;
    private ExecutorService mWorkerPool;
    private volatile boolean mRunning;
    private int mPort;

    private ClashWebServer(Context context) {
        mContext = context.getApplicationContext();
    }

    public static ClashWebServer instance(Context context) {
        if (sInstance == null) {
            synchronized (ClashWebServer.class) {
                if (sInstance == null) {
                    sInstance = new ClashWebServer(context);
                }
            }
        }
        return sInstance;
    }

    public boolean isRunning() {
        return mRunning;
    }

    public String getWebUrl() {
        int port = mPort > 0 ? mPort : ClashData.instance(mContext).getWebUiPort();
        return "http://" + QrCodeHelper.getLanIpAddress() + ":" + port;
    }

    public boolean start() {
        synchronized (mLock) {
            if (mRunning) {
                return true;
            }
            mPort = ClashData.instance(mContext).getWebUiPort();
            try {
                mServerSocket = new ServerSocket();
                mServerSocket.setReuseAddress(true);
                mServerSocket.bind(new InetSocketAddress("0.0.0.0", mPort));
                mRunning = true;
                mWorkerPool = Executors.newCachedThreadPool();
                mAcceptThread = new Thread(this::acceptLoop, "ClashWebServerAccept");
                mAcceptThread.setDaemon(true);
                mAcceptThread.start();
                return true;
            } catch (Exception e) {
                stop();
                return false;
            }
        }
    }

    public void stop() {
        synchronized (mLock) {
            mRunning = false;
            if (mServerSocket != null) {
                try {
                    mServerSocket.close();
                } catch (Exception ignored) {
                }
                mServerSocket = null;
            }
            if (mWorkerPool != null) {
                mWorkerPool.shutdownNow();
                mWorkerPool = null;
            }
        }
    }

    private void acceptLoop() {
        while (mRunning) {
            try {
                Socket client = mServerSocket.accept();
                ExecutorService pool = mWorkerPool;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleClient(client));
                } else {
                    client.close();
                }
            } catch (Exception e) {
                if (!mRunning) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String fullPath = parts[1];
            String path = fullPath.contains("?") ? fullPath.substring(0, fullPath.indexOf('?')) : fullPath;

            Map<String, String> headers = new HashMap<>();
            String hLine;
            while ((hLine = readLine(in)) != null && !hLine.isEmpty()) {
                int idx = hLine.indexOf(':');
                if (idx > 0) {
                    headers.put(hLine.substring(0, idx).trim().toLowerCase(Locale.US),
                            hLine.substring(idx + 1).trim());
                }
            }

            int contentLength = 0;
            if (headers.containsKey("content-length")) {
                try {
                    contentLength = Integer.parseInt(headers.get("content-length"));
                } catch (NumberFormatException ignored) {
                }
            }

            String bodyStr = "";
            if (contentLength > 0 && contentLength < 8 * 1024 * 1024) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                bodyStr = new String(buf, 0, read, Charset.forName("UTF-8"));
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, 200, "text/html; charset=utf-8", WEB_UI_HTML);
            } else if ("GET".equals(method) && "/api/status".equals(path)) {
                sendJson(out, 200, buildStatusJson());
            } else if ("POST".equals(method) && "/api/start".equals(path)) {
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                boolean ok = mgr.start(true);
                JSONObject res = new JSONObject();
                res.put("ok", ok);
                res.put("error", ok ? "" : mgr.getLastError());
                sendJson(out, 200, res);
                if (ok && mgr.needsAppRestartForProxy()) {
                    mgr.restartAppWithClash(mContext);
                }
            } else if ("POST".equals(method) && "/api/stop".equals(path)) {
                MihomoCoreManager.instance(mContext).stop();
                JSONObject res = new JSONObject();
                res.put("ok", true);
                sendJson(out, 200, res);
            } else if ("POST".equals(method) && "/api/mode".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String mode = req.optString("mode", ClashData.MODE_RULE);
                boolean ok = MihomoCoreManager.instance(mContext).setMode(mode);
                JSONObject res = new JSONObject();
                res.put("ok", ok);
                sendJson(out, 200, res);
            } else if ("POST".equals(method) && "/api/profiles/import".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String name = req.optString("name", "");
                String url = req.optString("url", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                ClashProfileManager.DownloadResult dr = mgr.getProfileManager().importFromUrl(name, url, mgr.isRunning());
                JSONObject res = new JSONObject();
                res.put("ok", dr.success);
                res.put("error", dr.error == null ? "" : dr.error);
                if (dr.success) {
                    boolean started = mgr.restart();
                    res.put("started", started);
                    if (!started) {
                        res.put("error", mgr.getLastError());
                    }
                }
                sendJson(out, 200, res);
                if (dr.success && mgr.needsAppRestartForProxy()) {
                    mgr.restartAppWithClash(mContext);
                }
            } else if ("POST".equals(method) && "/api/profiles/yaml".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String name = req.optString("name", "");
                String yaml = req.optString("yaml", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                ClashProfileManager.DownloadResult dr = mgr.getProfileManager().importRawYaml(name, yaml);
                JSONObject res = new JSONObject();
                res.put("ok", dr.success);
                res.put("error", dr.error == null ? "" : dr.error);
                if (dr.success) {
                    boolean started = mgr.restart();
                    res.put("started", started);
                    if (!started) {
                        res.put("error", mgr.getLastError());
                    }
                }
                sendJson(out, 200, res);
                if (dr.success && mgr.needsAppRestartForProxy()) {
                    mgr.restartAppWithClash(mContext);
                }
            } else if ("POST".equals(method) && "/api/profiles/select".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String id = req.optString("id", "");
                ClashData.instance(mContext).setActiveProfileId(id);
                ClashData.instance(mContext).clearSelectedNodes();
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                boolean ok = !mgr.isRunning() || mgr.restart();
                JSONObject res = new JSONObject();
                res.put("ok", ok);
                res.put("error", ok ? "" : mgr.getLastError());
                sendJson(out, 200, res);
            } else if ("POST".equals(method) && "/api/profiles/update".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String id = req.optString("id", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                ClashProfileManager.DownloadResult dr = mgr.getProfileManager().updateProfile(id, mgr.isRunning());
                JSONObject res = new JSONObject();
                res.put("ok", dr.success);
                res.put("error", dr.error == null ? "" : dr.error);
                if (dr.success && mgr.isRunning() && id.equals(ClashData.instance(mContext).getActiveProfileId())) {
                    mgr.restart();
                }
                sendJson(out, 200, res);
            } else if ("POST".equals(method) && "/api/profiles/delete".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String id = req.optString("id", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                boolean ok = mgr.getProfileManager().deleteProfile(id);
                JSONObject res = new JSONObject();
                res.put("ok", ok);
                sendJson(out, 200, res);
            } else if ("GET".equals(method) && "/api/proxies".equals(path)) {
                sendJson(out, 200, buildProxiesJson());
            } else if ("POST".equals(method) && "/api/proxies/select".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String group = req.optString("group", "");
                String node = req.optString("node", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                boolean ok = mgr.getApiClient().selectProxy(group, node);
                if (ok) {
                    ClashData.instance(mContext).saveSelectedNode(group, node);
                }
                JSONObject res = new JSONObject();
                res.put("ok", ok);
                sendJson(out, 200, res);
            } else if ("POST".equals(method) && "/api/proxies/delay".equals(path)) {
                JSONObject req = new JSONObject(bodyStr);
                String group = req.optString("group", "");
                MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
                Map<String, Integer> delays = mgr.getApiClient().testGroupDelay(
                        group, ClashData.instance(mContext).getDelayTestUrl(), 5000);
                JSONObject res = new JSONObject();
                res.put("ok", true);
                JSONObject mapObj = new JSONObject();
                for (Map.Entry<String, Integer> e : delays.entrySet()) {
                    mapObj.put(e.getKey(), e.getValue());
                }
                res.put("delays", mapObj);
                sendJson(out, 200, res);
            } else if ("GET".equals(method) && "/api/logs".equals(path)) {
                JSONObject res = new JSONObject();
                JSONArray arr = new JSONArray();
                for (String l : MihomoCoreManager.instance(mContext).getLogs()) {
                    arr.put(l);
                }
                res.put("logs", arr);
                sendJson(out, 200, res);
            } else {
                sendResponse(out, 404, "text/plain; charset=utf-8", "Not Found");
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private JSONObject buildStatusJson() throws Exception {
        MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
        ClashData data = ClashData.instance(mContext);
        JSONObject res = new JSONObject();
        res.put("running", mgr.isRunning());
        res.put("coreAvailable", mgr.isCoreBinaryAvailable());
        res.put("version", mgr.getCoreVersion());
        res.put("mode", data.getMode());
        res.put("mixedPort", data.getMixedPort());
        res.put("lastError", mgr.getLastError());
        res.put("activeProfileId", data.getActiveProfileId());

        JSONArray profilesArr = new JSONArray();
        List<ClashProfileManager.Profile> profiles = mgr.getProfileManager().listProfiles();
        for (ClashProfileManager.Profile p : profiles) {
            JSONObject o = new JSONObject();
            o.put("id", p.id);
            o.put("name", p.name);
            o.put("url", p.url);
            o.put("updatedAt", p.updatedAt);
            o.put("traffic", p.getTrafficSummary());
            profilesArr.put(o);
        }
        res.put("profiles", profilesArr);
        return res;
    }

    private JSONObject buildProxiesJson() throws Exception {
        MihomoCoreManager mgr = MihomoCoreManager.instance(mContext);
        JSONObject res = new JSONObject();
        JSONArray groupsArr = new JSONArray();
        if (mgr.isRunning()) {
            ClashApiClient.ProxiesSnapshot snap = mgr.getApiClient().getProxies();
            for (ClashApiClient.ProxyGroup g : snap.groups) {
                JSONObject go = new JSONObject();
                go.put("name", g.name);
                go.put("type", g.type);
                go.put("now", g.now);
                JSONArray nodesArr = new JSONArray();
                for (String nName : g.all) {
                    JSONObject no = new JSONObject();
                    no.put("name", nName);
                    ClashApiClient.ProxyNode pn = snap.nodes.get(nName);
                    no.put("type", pn != null ? pn.type : "");
                    no.put("delay", pn != null ? pn.delay : -1);
                    nodesArr.put(no);
                }
                go.put("nodes", nodesArr);
                groupsArr.put(go);
            }
        }
        res.put("groups", groupsArr);
        return res;
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\r') continue;
            if (b == '\n') break;
            baos.write(b);
            if (baos.size() > 8192) break;
        }
        if (b == -1 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), Charset.forName("UTF-8"));
    }

    private static void sendJson(OutputStream out, int status, JSONObject json) throws Exception {
        sendResponse(out, status, "application/json; charset=utf-8", json.toString());
    }

    private static void sendResponse(OutputStream out, int status, String contentType, String body) throws Exception {
        byte[] bodyBytes = body.getBytes(Charset.forName("UTF-8"));
        String statusText = status == 200 ? "OK" : "Not Found";
        String headers = "HTTP/1.1 " + status + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(Charset.forName("US-ASCII")));
        out.write(bodyBytes);
        out.flush();
    }

    private static final String WEB_UI_HTML =
            "<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<title>FreeTube 内置 Clash 管理面板</title>"
            + "<style>"
            + "body{margin:0;background:#0f172a;color:#e2e8f0;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;}"
            + ".wrap{max-width:680px;margin:0 auto;padding:16px;}"
            + "h1{font-size:20px;margin:0 0 12px;display:flex;align-items:center;justify-content:space-between;}"
            + ".badge{font-size:12px;padding:4px 10px;border-radius:99px;font-weight:600;}"
            + ".on{background:#14532d;color:#86efac;}.off{background:#7f1d1d;color:#fca5a5;}"
            + ".card{background:#1e293b;border-radius:12px;padding:14px;margin-bottom:14px;box-shadow:0 2px 8px rgba(0,0,0,.25);}"
            + ".card h2{font-size:15px;margin:0 0 10px;color:#93c5fd;}"
            + ".row{display:flex;gap:8px;flex-wrap:wrap;align-items:center;}"
            + "button{border:0;border-radius:8px;padding:9px 14px;font-size:14px;cursor:pointer;font-weight:600;background:#334155;color:#f8fafc;}"
            + "button.primary{background:#2563eb;}button.green{background:#16a34a;}button.red{background:#dc2626;}button.active{background:#0284c7;outline:2px solid #7dd3fc;}"
            + "input,textarea{width:100%;box-sizing:border-box;background:#0f172a;color:#f8fafc;border:1px solid #334155;border-radius:8px;padding:10px;font-size:14px;margin-bottom:8px;}"
            + ".item{background:#0f172a;border:1px solid #334155;border-radius:8px;padding:10px;margin-bottom:8px;}"
            + ".item.sel{border-color:#38bdf8;background:#0c2238;}"
            + ".nodes{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:8px;margin-top:8px;}"
            + ".node{background:#0f172a;border:1px solid #334155;border-radius:8px;padding:8px 10px;cursor:pointer;font-size:13px;}"
            + ".node.sel{border-color:#38bdf8;background:#0c2d48;}"
            + ".ms{float:right;font-size:12px;font-weight:600;}.ms-g{color:#4ade80;}.ms-y{color:#facc15;}.ms-r{color:#f87171;}"
            + ".tabs{display:flex;gap:8px;margin-bottom:12px;}"
            + ".tab{flex:1;text-align:center;padding:9px;background:#1e293b;border-radius:8px;cursor:pointer;font-weight:600;}"
            + ".tab.active{background:#2563eb;}"
            + "pre{background:#020617;padding:10px;border-radius:8px;max-height:320px;overflow:auto;font-size:12px;white-space:pre-wrap;word-break:break-all;}"
            + ".msg{padding:10px;border-radius:8px;margin-bottom:12px;display:none;background:#1d4ed8;color:#fff;font-size:14px;}"
            + "</style></head><body><div class='wrap'>"
            + "<h1>FreeTube Clash <span id='stBadge' class='badge off'>加载中...</span></h1>"
            + "<div id='msg' class='msg'></div>"
            + "<div class='card'><div class='row'>"
            + "<button class='green' onclick='act(\"/api/start\")'>启动代理</button>"
            + "<button class='red' onclick='act(\"/api/stop\")'>停止代理</button>"
            + "<button id='m_rule' onclick='setMode(\"rule\")'>规则 Rule</button>"
            + "<button id='m_global' onclick='setMode(\"global\")'>全局 Global</button>"
            + "<button id='m_direct' onclick='setMode(\"direct\")'>直连 Direct</button>"
            + "</div><div id='info' style='margin-top:8px;font-size:13px;color:#94a3b8'></div></div>"
            + "<div class='tabs'>"
            + "<div class='tab active' id='t_sub' onclick='showTab(\"sub\")'>订阅管理</div>"
            + "<div class='tab' id='t_nodes' onclick='showTab(\"nodes\")'>节点切换</div>"
            + "<div class='tab' id='t_logs' onclick='showTab(\"logs\")'>运行日志</div>"
            + "</div>"
            + "<div id='p_sub'>"
            + "<div class='card'><h2>导入 Clash 订阅链接</h2>"
            + "<input id='subName' placeholder='配置名称（可选，如：我的机场）'>"
            + "<input id='subUrl' placeholder='粘贴 Clash / Mihomo 订阅 URL (https://...)'>"
            + "<button class='primary' onclick='importUrl()'>下载并启用订阅</button></div>"
            + "<div class='card'><h2>已保存配置</h2><div id='profilesList'>暂无配置</div></div>"
            + "<div class='card'><h2>直接粘贴 YAML 配置（高级）</h2>"
            + "<input id='yamlName' placeholder='配置名称（可选）'>"
            + "<textarea id='yamlText' rows='5' placeholder='粘贴完整的 Clash YAML 配置内容...'></textarea>"
            + "<button onclick='importYaml()'>保存并启用 YAML</button></div>"
            + "</div>"
            + "<div id='p_nodes' style='display:none'><div id='groupsList'>启动代理后可查看节点</div></div>"
            + "<div id='p_logs' style='display:none'><div class='card'><h2>Mihomo 内核日志 <button style='float:right;padding:4px 10px;font-size:12px' onclick='loadLogs()'>刷新</button></h2><pre id='logsPre'></pre></div></div>"
            + "</div><script>"
            + "function toast(t){var m=document.getElementById('msg');m.textContent=t;m.style.display='block';setTimeout(()=>m.style.display='none',4000);}"
            + "async function api(u,b){var r=await fetch(u,b?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(b)}:{});return r.json();}"
            + "function showTab(t){['sub','nodes','logs'].forEach(x=>{document.getElementById('p_'+x).style.display=(x===t?'block':'none');document.getElementById('t_'+x).className='tab'+(x===t?' active':'');});if(t==='nodes')loadProxies();if(t==='logs')loadLogs();}"
            + "async function loadStatus(){var s=await api('/api/status');var b=document.getElementById('stBadge');b.textContent=s.running?'运行中 ('+s.mixedPort+')':'已停止';b.className='badge '+(s.running?'on':'off');"
            + "['rule','global','direct'].forEach(m=>document.getElementById('m_'+m).className=(s.mode===m?'active':''));"
            + "document.getElementById('info').textContent=(s.version?'内核: '+s.version+' | ':'')+(s.lastError?'错误: '+s.lastError:'FreeTube 流量已配置走本地代理 127.0.0.1:'+s.mixedPort);"
            + "var h='';(s.profiles||[]).forEach(p=>{var sel=p.id===s.activeProfileId;h+='<div class=\"item '+(sel?'sel':'')+'\"><b>'+esc(p.name)+'</b>'+(sel?' <span style=\"color:#38bdf8\">[当前]</span>':'')+(p.traffic?'<div style=\"font-size:12px;color:#94a3b8\">流量: '+esc(p.traffic)+'</div>':'')+'<div class=\"row\" style=\"margin-top:8px\"><button class=\"primary\" onclick=\"selProf(\\''+p.id+'\\')\">使用</button>'+(p.url?'<button onclick=\"updProf(\\''+p.id+'\\')\">更新</button>':'')+'<button class=\"red\" onclick=\"delProf(\\''+p.id+'\\')\">删除</button></div></div>';});"
            + "document.getElementById('profilesList').innerHTML=h||'暂无配置，请在上方粘贴 Clash 订阅链接';}"
            + "async function act(u){toast('执行中...');var r=await api(u,{});if(r.error)toast(r.error);else toast('操作完成');loadStatus();}"
            + "async function setMode(m){await api('/api/mode',{mode:m});toast('已切换模式: '+m);loadStatus();}"
            + "async function importUrl(){var name=document.getElementById('subName').value,url=document.getElementById('subUrl').value;if(!url){toast('请输入订阅链接');return;}toast('正在下载订阅，请稍候...');var r=await api('/api/profiles/import',{name:name,url:url});if(!r.ok){toast('失败: '+r.error);}else{toast('订阅导入成功！');document.getElementById('subUrl').value='';loadStatus();}}"
            + "async function importYaml(){var name=document.getElementById('yamlName').value,yaml=document.getElementById('yamlText').value;if(!yaml){toast('请粘贴 YAML');return;}var r=await api('/api/profiles/yaml',{name:name,yaml:yaml});if(!r.ok)toast('失败: '+r.error);else{toast('YAML 已保存并启用');loadStatus();}}"
            + "async function selProf(id){toast('切换配置中...');var r=await api('/api/profiles/select',{id:id});toast(r.ok?'已切换配置':'失败: '+r.error);loadStatus();}"
            + "async function updProf(id){toast('正在更新订阅...');var r=await api('/api/profiles/update',{id:id});toast(r.ok?'订阅更新成功':'失败: '+r.error);loadStatus();}"
            + "async function delProf(id){if(!confirm('确定删除该配置？'))return;await api('/api/profiles/delete',{id:id});loadStatus();}"
            + "async function loadProxies(){var r=await api('/api/proxies');var h='';(r.groups||[]).forEach(g=>{h+='<div class=\"card\"><h2>'+esc(g.name)+' <span style=\"font-size:12px;color:#94a3b8\">('+esc(g.type)+' | 当前: '+esc(g.now)+')</span> <button style=\"float:right;padding:4px 10px;font-size:12px\" onclick=\"testDelay(\\''+escAttr(g.name)+'\\')\">测速</button></h2><div class=\"nodes\">';(g.nodes||[]).forEach(n=>{var ms=n.delay>0?('<span class=\"ms '+(n.delay<200?'ms-g':n.delay<600?'ms-y':'ms-r')+'\">'+n.delay+'ms</span>'):'';h+='<div class=\"node '+(n.name===g.now?'sel':'')+'\" onclick=\"selNode(\\''+escAttr(g.name)+'\\',\\''+escAttr(n.name)+'\\')\">'+ms+esc(n.name)+'</div>';});h+='</div></div>';});document.getElementById('groupsList').innerHTML=h||'<div class=\"card\">请先启动代理</div>';}"
            + "async function selNode(g,n){var r=await api('/api/proxies/select',{group:g,node:n});toast(r.ok?'已切换到: '+n:'切换失败');loadProxies();}"
            + "async function testDelay(g){toast('正在对 '+g+' 测速...');await api('/api/proxies/delay',{group:g});toast('测速完成');loadProxies();}"
            + "async function loadLogs(){var r=await api('/api/logs');document.getElementById('logsPre').textContent=(r.logs||[]).join('\\n');}"
            + "function esc(s){return String(s||'').replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));}"
            + "function escAttr(s){return String(s||'').replace(/\\\\/g,'\\\\\\\\').replace(/'/g,\"\\\\'\");}"
            + "loadStatus();</script></body></html>";
}
