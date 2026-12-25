package com.liskovsoft.smartyoutubetv2.common.clash;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Persistent preferences for the built-in Clash (Mihomo) proxy engine.
 */
public class ClashData {
    private static final String PREFS_NAME = "smarttube_clash_prefs";
    private static final String KEY_ENABLED = "clash_enabled";
    private static final String KEY_AUTO_START = "clash_auto_start";
    private static final String KEY_MODE = "clash_mode";
    private static final String KEY_MIXED_PORT = "clash_mixed_port";
    private static final String KEY_API_PORT = "clash_api_port";
    private static final String KEY_WEB_UI_PORT = "clash_web_ui_port";
    private static final String KEY_ACTIVE_PROFILE_ID = "clash_active_profile_id";
    private static final String KEY_SELECTED_NODES = "clash_selected_nodes";
    private static final String KEY_DELAY_TEST_URL = "clash_delay_test_url";

    public static final String MODE_RULE = "rule";
    public static final String MODE_GLOBAL = "global";
    public static final String MODE_DIRECT = "direct";

    public static final int DEFAULT_MIXED_PORT = 7890;
    public static final int DEFAULT_API_PORT = 9090;
    public static final int DEFAULT_WEB_UI_PORT = 9099;
    public static final String DEFAULT_DELAY_TEST_URL = "https://www.gstatic.com/generate_204";

    private static volatile ClashData sInstance;
    private final SharedPreferences mPrefs;

    private ClashData(Context context) {
        mPrefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static ClashData instance(Context context) {
        if (sInstance == null) {
            synchronized (ClashData.class) {
                if (sInstance == null) {
                    sInstance = new ClashData(context);
                }
            }
        }
        return sInstance;
    }

    public boolean isEnabled() {
        return mPrefs.getBoolean(KEY_ENABLED, false);
    }

    public void setEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public boolean isAutoStart() {
        return mPrefs.getBoolean(KEY_AUTO_START, true);
    }

    public void setAutoStart(boolean autoStart) {
        mPrefs.edit().putBoolean(KEY_AUTO_START, autoStart).apply();
    }

    public String getMode() {
        String mode = mPrefs.getString(KEY_MODE, MODE_RULE);
        if (!MODE_RULE.equals(mode) && !MODE_GLOBAL.equals(mode) && !MODE_DIRECT.equals(mode)) {
            return MODE_RULE;
        }
        return mode;
    }

    public void setMode(String mode) {
        if (MODE_RULE.equals(mode) || MODE_GLOBAL.equals(mode) || MODE_DIRECT.equals(mode)) {
            mPrefs.edit().putString(KEY_MODE, mode).apply();
        }
    }

    public int getMixedPort() {
        return mPrefs.getInt(KEY_MIXED_PORT, DEFAULT_MIXED_PORT);
    }

    public void setMixedPort(int port) {
        if (port > 1024 && port < 65535) {
            mPrefs.edit().putInt(KEY_MIXED_PORT, port).apply();
        }
    }

    public int getApiPort() {
        return mPrefs.getInt(KEY_API_PORT, DEFAULT_API_PORT);
    }

    public int getWebUiPort() {
        return mPrefs.getInt(KEY_WEB_UI_PORT, DEFAULT_WEB_UI_PORT);
    }

    public String getActiveProfileId() {
        return mPrefs.getString(KEY_ACTIVE_PROFILE_ID, "");
    }

    public void setActiveProfileId(String profileId) {
        mPrefs.edit().putString(KEY_ACTIVE_PROFILE_ID, profileId == null ? "" : profileId).apply();
    }

    public String getDelayTestUrl() {
        return mPrefs.getString(KEY_DELAY_TEST_URL, DEFAULT_DELAY_TEST_URL);
    }

    public void saveSelectedNode(String groupName, String nodeName) {
        if (groupName == null || nodeName == null) {
            return;
        }
        try {
            JSONObject obj = new JSONObject(mPrefs.getString(KEY_SELECTED_NODES, "{}"));
            obj.put(groupName, nodeName);
            mPrefs.edit().putString(KEY_SELECTED_NODES, obj.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public Map<String, String> getSelectedNodes() {
        Map<String, String> result = new HashMap<>();
        try {
            JSONObject obj = new JSONObject(mPrefs.getString(KEY_SELECTED_NODES, "{}"));
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                result.put(k, obj.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public void clearSelectedNodes() {
        mPrefs.edit().remove(KEY_SELECTED_NODES).apply();
    }
}
