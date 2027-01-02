package com.liskovsoft.smartyoutubetv2.common.app.presenters.settings;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;

import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.clash.ClashApiClient;
import com.liskovsoft.smartyoutubetv2.common.clash.ClashData;
import com.liskovsoft.smartyoutubetv2.common.clash.ClashProfileManager;
import com.liskovsoft.smartyoutubetv2.common.clash.ClashQrDialog;
import com.liskovsoft.smartyoutubetv2.common.clash.ClashWebServer;
import com.liskovsoft.smartyoutubetv2.common.clash.MihomoCoreManager;
import com.liskovsoft.smartyoutubetv2.common.utils.SimpleEditDialog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Android TV D-pad friendly Settings presenter for the built-in Clash (Mihomo) proxy.
 * Provides Clash Verge-like controls: quick toggle, QR/LAN WebUI, mode switch,
 * proxy group & node selector with latency test, profile management, and log viewer.
 */
public class ClashSettingsPresenter extends BasePresenter<Void> {
    private final ClashData mClashData;
    private final MihomoCoreManager mCoreManager;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private ClashSettingsPresenter(Context context) {
        super(context);
        mClashData = ClashData.instance(context);
        mCoreManager = MihomoCoreManager.instance(context);
    }

    public static ClashSettingsPresenter instance(Context context) {
        return new ClashSettingsPresenter(context);
    }

    public void show() {
        AppDialogPresenter dialog = AppDialogPresenter.instance(getContext());

        appendMainToggle(dialog);
        appendQrWebUiButton(dialog);
        appendProxyNodesButton(dialog);
        appendModeCategory(dialog);
        appendProfilesCategory(dialog);
        appendAutoStartToggle(dialog);
        appendLogsButton(dialog);

        dialog.showDialog(getContext().getString(R.string.settings_clash_vpn));
    }

    private void appendMainToggle(AppDialogPresenter dialog) {
        boolean running = mCoreManager.isRunning();
        ClashProfileManager.Profile active = mCoreManager.getProfileManager().getActiveProfile();

        String statusDesc;
        if (running) {
            String ver = mCoreManager.getCoreVersion();
            statusDesc = "运行中 | 端口 127.0.0.1:" + mClashData.getMixedPort()
                    + (active != null ? " | 配置: " + active.name : "")
                    + (ver != null && !ver.isEmpty() ? " | " + ver : "");
        } else if (!mCoreManager.isCoreBinaryAvailable()) {
            statusDesc = "未检测到内置 Mihomo 内核 (libmihomo.so)";
        } else if (active == null) {
            statusDesc = "未导入订阅，请先点击下方「扫码手机管理」导入 Clash 订阅";
        } else {
            String err = mCoreManager.getLastError();
            statusDesc = (err != null && !err.isEmpty())
                    ? ("已停止 | 上次错误: " + err)
                    : ("已停止 | 当前配置: " + active.name);
        }

        dialog.appendSingleSwitch(UiOptionItem.from(
                getContext().getString(R.string.clash_enable_proxy),
                statusDesc,
                option -> {
                    if (option.isSelected()) {
                        MessageHelpers.showMessage(getContext(), "正在启动内置 Clash 内核...");
                        runAsync(() -> {
                            boolean ok = mCoreManager.start(true);
                            runOnUi(() -> {
                                if (ok) {
                                    if (mCoreManager.needsAppRestartForProxy()) {
                                        dialog.closeDialog();
                                        mCoreManager.restartAppWithClash(getContext());
                                        return;
                                    }
                                    MessageHelpers.showLongMessage(getContext(),
                                            "内置 Clash 已启动！FreeTube 流量已接管");
                                } else {
                                    MessageHelpers.showLongMessage(getContext(),
                                            "启动失败: " + mCoreManager.getLastError());
                                }
                                dialog.closeDialog();
                                show();
                            });
                        });
                    } else {
                        runAsync(() -> {
                            mCoreManager.stop();
                            runOnUi(() -> {
                                MessageHelpers.showMessage(getContext(), "内置 Clash 已停止");
                                dialog.closeDialog();
                                show();
                            });
                        });
                    }
                },
                running
        ));
    }

    private void appendQrWebUiButton(AppDialogPresenter dialog) {
        ClashWebServer webServer = ClashWebServer.instance(getContext());
        String desc = "手机扫码导入订阅、粘贴 YAML、测速和切换节点 (" + webServer.getWebUrl() + ")";

        dialog.appendSingleButton(UiOptionItem.from(
                getContext().getString(R.string.clash_qr_web_manage),
                desc,
                option -> {
                    dialog.closeDialog();
                    ClashQrDialog.show(getContext(), this::show);
                }
        ));
    }

    private void appendProxyNodesButton(AppDialogPresenter dialog) {
        String desc = mCoreManager.isRunning()
                ? "用电视遥控器选择分组节点、查看延迟并一键测速"
                : "请先开启内置 Clash 代理后再选择节点";

        dialog.appendSingleButton(UiOptionItem.from(
                getContext().getString(R.string.clash_select_nodes),
                desc,
                option -> {
                    if (!mCoreManager.isRunning()) {
                        MessageHelpers.showMessage(getContext(), "请先开启内置 Clash 代理");
                        return;
                    }
                    showProxyGroupsDialog();
                }
        ));
    }

    private void appendModeCategory(AppDialogPresenter dialog) {
        String currentMode = mClashData.getMode();
        List<OptionItem> options = new ArrayList<>();

        options.add(UiOptionItem.from(
                getContext().getString(R.string.clash_mode_rule),
                "按订阅分流规则智能代理（推荐，国内直连、YouTube 走代理）",
                option -> switchMode(ClashData.MODE_RULE),
                ClashData.MODE_RULE.equals(currentMode)
        ));

        options.add(UiOptionItem.from(
                getContext().getString(R.string.clash_mode_global),
                "所有流量全部走 GLOBAL 选定节点",
                option -> switchMode(ClashData.MODE_GLOBAL),
                ClashData.MODE_GLOBAL.equals(currentMode)
        ));

        options.add(UiOptionItem.from(
                getContext().getString(R.string.clash_mode_direct),
                "所有流量直连，不经过代理节点",
                option -> switchMode(ClashData.MODE_DIRECT),
                ClashData.MODE_DIRECT.equals(currentMode)
        ));

        dialog.appendRadioCategory(getContext().getString(R.string.clash_proxy_mode), options);
    }

    private void switchMode(String mode) {
        runAsync(() -> {
            mCoreManager.setMode(mode);
            runOnUi(() -> MessageHelpers.showMessage(getContext(), "已切换代理模式: " + mode));
        });
    }

    private void appendProfilesCategory(AppDialogPresenter dialog) {
        List<OptionItem> options = new ArrayList<>();
        List<ClashProfileManager.Profile> profiles = mCoreManager.getProfileManager().listProfiles();
        String activeId = mClashData.getActiveProfileId();

        for (ClashProfileManager.Profile p : profiles) {
            boolean isActive = p.id.equals(activeId);
            String title = (isActive ? "✓ " : "") + p.name;
            String traffic = p.getTrafficSummary();
            String desc = (traffic.isEmpty() ? "" : "流量: " + traffic + " | ")
                    + (p.url != null && !p.url.isEmpty() ? p.url : "本地 YAML 配置");

            options.add(UiOptionItem.from(title, desc, option -> {
                mClashData.setActiveProfileId(p.id);
                mClashData.clearSelectedNodes();
                if (mCoreManager.isRunning()) {
                    MessageHelpers.showMessage(getContext(), "正在切换配置: " + p.name + "...");
                    runAsync(() -> {
                        boolean ok = mCoreManager.restart();
                        runOnUi(() -> {
                            MessageHelpers.showMessage(getContext(),
                                    ok ? ("已切换到配置: " + p.name) : ("切换失败: " + mCoreManager.getLastError()));
                            dialog.closeDialog();
                            show();
                        });
                    });
                } else {
                    MessageHelpers.showMessage(getContext(), "已选择配置: " + p.name);
                    dialog.closeDialog();
                    show();
                }
            }));
        }

        // Update active subscription
        ClashProfileManager.Profile active = mCoreManager.getProfileManager().getActiveProfile();
        if (active != null && active.url != null && !active.url.isEmpty()) {
            options.add(UiOptionItem.from(
                    "🔄 更新当前订阅 (" + active.name + ")",
                    "从订阅链接重新拉取最新节点与规则",
                    option -> {
                        MessageHelpers.showMessage(getContext(), "正在更新订阅...");
                        runAsync(() -> {
                            ClashProfileManager.DownloadResult res =
                                    mCoreManager.getProfileManager().updateProfile(active.id, mCoreManager.isRunning());
                            if (res.success && mCoreManager.isRunning()) {
                                mCoreManager.restart();
                            }
                            runOnUi(() -> {
                                MessageHelpers.showLongMessage(getContext(),
                                        res.success ? "订阅更新成功！" : ("更新失败: " + res.error));
                                dialog.closeDialog();
                                show();
                            });
                        });
                    }
            ));
        }

        // Manual URL input via TV remote
        options.add(UiOptionItem.from(
                "➕ 遥控器手动输入订阅链接",
                "也可使用「扫码手机管理」用手机直接粘贴更方便",
                option -> {
                    dialog.closeDialog();
                    SimpleEditDialog.show(
                            getContext(),
                            "输入 Clash 订阅链接 (https://...)",
                            "",
                            url -> {
                                if (url == null || url.trim().isEmpty()) {
                                    return true;
                                }
                                MessageHelpers.showMessage(getContext(), "正在下载订阅...");
                                runAsync(() -> {
                                    ClashProfileManager.DownloadResult res =
                                            mCoreManager.getProfileManager().importFromUrl("", url.trim(), mCoreManager.isRunning());
                                    if (res.success) {
                                        mCoreManager.restart();
                                    }
                                    runOnUi(() -> {
                                        if (res.success && mCoreManager.needsAppRestartForProxy()) {
                                            mCoreManager.restartAppWithClash(getContext());
                                            return;
                                        }
                                        MessageHelpers.showLongMessage(getContext(),
                                                res.success ? "订阅导入并启动成功！" : ("导入失败: " + res.error));
                                        show();
                                    });
                                });
                                return true;
                            }
                    );
                }
        ));

        // Delete active profile
        if (active != null) {
            options.add(UiOptionItem.from(
                    "🗑️ 删除当前配置 (" + active.name + ")",
                    "移除已保存的配置文件",
                    option -> {
                        mCoreManager.getProfileManager().deleteProfile(active.id);
                        MessageHelpers.showMessage(getContext(), "已删除配置: " + active.name);
                        dialog.closeDialog();
                        show();
                    }
            ));
        }

        dialog.appendStringsCategory(getContext().getString(R.string.clash_profiles_manage), options);
    }

    private void appendAutoStartToggle(AppDialogPresenter dialog) {
        dialog.appendSingleSwitch(UiOptionItem.from(
                getContext().getString(R.string.clash_auto_start),
                "打开 FreeTube 时自动启动内置 Clash 并连接",
                option -> mClashData.setAutoStart(option.isSelected()),
                mClashData.isAutoStart()
        ));
    }

    private void appendLogsButton(AppDialogPresenter dialog) {
        dialog.appendSingleButton(UiOptionItem.from(
                getContext().getString(R.string.clash_view_logs),
                "查看 Mihomo 内核运行日志，方便排查订阅或节点故障",
                option -> showLogsDialog()
        ));
    }

    private void showProxyGroupsDialog() {
        MessageHelpers.showMessage(getContext(), "正在获取代理分组...");
        runAsync(() -> {
            ClashApiClient.ProxiesSnapshot snap = mCoreManager.getApiClient().getProxies();
            runOnUi(() -> {
                if (snap.groups.isEmpty()) {
                    MessageHelpers.showLongMessage(getContext(), "未获取到代理分组，请确认订阅包含有效的 proxy-groups");
                    return;
                }
                AppDialogPresenter groupsDialog = AppDialogPresenter.instance(getContext());
                List<OptionItem> items = new ArrayList<>();
                for (ClashApiClient.ProxyGroup g : snap.groups) {
                    String title = g.name + "  [" + g.now + "]";
                    String desc = "类型: " + g.type + " | 共 " + g.all.size() + " 个节点";
                    items.add(UiOptionItem.from(title, desc, opt -> showGroupNodesDialog(g.name)));
                }
                groupsDialog.appendStringsCategory("选择代理分组", items);
                groupsDialog.showDialog("代理节点与测速");
            });
        });
    }

    private void showGroupNodesDialog(String groupName) {
        runAsync(() -> {
            ClashApiClient.ProxiesSnapshot snap = mCoreManager.getApiClient().getProxies();
            ClashApiClient.ProxyGroup target = null;
            for (ClashApiClient.ProxyGroup g : snap.groups) {
                if (groupName.equals(g.name)) {
                    target = g;
                    break;
                }
            }
            final ClashApiClient.ProxyGroup group = target;
            runOnUi(() -> {
                if (group == null) {
                    MessageHelpers.showMessage(getContext(), "未找到分组: " + groupName);
                    return;
                }
                AppDialogPresenter nodesDialog = AppDialogPresenter.instance(getContext());

                // Top action button: test all nodes delay in this group
                nodesDialog.appendSingleButton(UiOptionItem.from(
                        "⚡ 一键测速本分组全部节点",
                        "并发测试节点延迟 (ms)，完成后自动刷新列表",
                        opt -> {
                            MessageHelpers.showMessage(getContext(), "正在测速 " + group.name + " ...");
                            runAsync(() -> {
                                Map<String, Integer> delays = mCoreManager.getApiClient().testGroupDelay(
                                        group.name, mClashData.getDelayTestUrl(), 5000);
                                runOnUi(() -> {
                                    MessageHelpers.showMessage(getContext(),
                                            "测速完成，有效节点: " + delays.size() + " 个");
                                    nodesDialog.closeDialog();
                                    showGroupNodesDialog(group.name);
                                });
                            });
                        }
                ));

                List<OptionItem> nodeOptions = new ArrayList<>();
                for (String nodeName : group.all) {
                    ClashApiClient.ProxyNode pn = snap.nodes.get(nodeName);
                    String delayText = (pn != null && pn.delay > 0) ? ("  [" + pn.delay + "ms]") : "";
                    String typeText = (pn != null && pn.type != null && !pn.type.isEmpty()) ? pn.type : "";
                    boolean isSelected = nodeName.equals(group.now);

                    nodeOptions.add(UiOptionItem.from(
                            nodeName + delayText,
                            typeText,
                            opt -> {
                                runAsync(() -> {
                                    boolean ok = mCoreManager.getApiClient().selectProxy(group.name, nodeName);
                                    if (ok) {
                                        mClashData.saveSelectedNode(group.name, nodeName);
                                    }
                                    runOnUi(() -> MessageHelpers.showMessage(getContext(),
                                            ok ? ("已切换节点: " + nodeName) : "切换失败（该分组可能为自动测速组）"));
                                });
                            },
                            isSelected
                    ));
                }

                nodesDialog.appendRadioCategory(group.name + " (当前: " + group.now + ")", nodeOptions);
                nodesDialog.showDialog(group.name);
            });
        });
    }

    private void showLogsDialog() {
        List<String> logs = mCoreManager.getLogs();
        StringBuilder sb = new StringBuilder();
        if (logs.isEmpty()) {
            sb.append("暂无内核运行日志。\n请先导入订阅并开启内置 Clash 代理。");
        } else {
            int start = Math.max(0, logs.size() - 80);
            for (int i = start; i < logs.size(); i++) {
                sb.append(logs.get(i)).append('\n');
            }
        }

        ScrollView scrollView = new ScrollView(getContext());
        TextView tv = new TextView(getContext());
        tv.setText(sb.toString());
        tv.setTextColor(Color.parseColor("#E2E8F0"));
        tv.setTextSize(12);
        tv.setTypeface(Typeface.MONOSPACE);
        int pad = Math.round(16 * getContext().getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        scrollView.addView(tv);

        new AlertDialog.Builder(getContext(), AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Mihomo 内核运行日志")
                .setView(scrollView)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void runAsync(Runnable task) {
        new Thread(task, "ClashSettingsWorker").start();
    }

    private void runOnUi(Runnable task) {
        mMainHandler.post(task);
    }
}
