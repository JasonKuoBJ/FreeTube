package com.liskovsoft.smartyoutubetv2.common.clash;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * TV-friendly dialog showing an offline-generated QR code and LAN URL so the user
 * can scan with their phone to import Clash subscriptions and manage nodes.
 */
public class ClashQrDialog {

    public static void show(Context context, Runnable onDismissCallback) {
        if (context == null) {
            return;
        }
        ClashWebServer server = ClashWebServer.instance(context);
        boolean started = server.start();
        String url = server.getWebUrl();

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(context, 24);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#18202C"));

        // Left: Offline QR Code
        ImageView qrView = new ImageView(context);
        int qrSize = dp(context, 220);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(qrSize, qrSize);
        qrParams.rightMargin = dp(context, 24);
        qrView.setLayoutParams(qrParams);
        qrView.setBackgroundColor(Color.WHITE);
        int qrPad = dp(context, 8);
        qrView.setPadding(qrPad, qrPad, qrPad, qrPad);

        Bitmap qrBitmap = QrCodeHelper.generateQrBitmap(url, 512);
        if (qrBitmap != null) {
            qrView.setImageBitmap(qrBitmap);
        }
        root.addView(qrView);

        // Right: Instructions & URL
        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        info.setLayoutParams(infoParams);

        TextView titleView = new TextView(context);
        titleView.setText("手机扫码管理 Clash 代理");
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(20);
        titleView.setTypeface(null, Typeface.BOLD);
        info.addView(titleView);

        TextView urlView = new TextView(context);
        urlView.setText(started ? url : ("局域网服务启动失败 (" + url + ")"));
        urlView.setTextColor(Color.parseColor("#38BDF8"));
        urlView.setTextSize(18);
        urlView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        urlView.setPadding(0, dp(context, 12), 0, dp(context, 12));
        info.addView(urlView);

        TextView descView = new TextView(context);
        descView.setText(
                "1. 确保手机与电视连接在同一个 Wi-Fi / 局域网\n"
                + "2. 用手机浏览器或微信扫描左侧二维码（离线生成，无需翻墙）\n"
                + "3. 在网页中直接粘贴 Clash 订阅链接、更新配置、测速并切换节点\n"
                + "4. 完成后按遥控器返回键关闭本窗口，代理将自动生效"
        );
        descView.setTextColor(Color.parseColor("#CBD5E1"));
        descView.setTextSize(14);
        descView.setLineSpacing(dp(context, 4), 1.0f);
        info.addView(descView);

        root.addView(info);

        AlertDialog dialog = new AlertDialog.Builder(context, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setView(root)
                .setPositiveButton("完成并刷新状态", (d, which) -> d.dismiss())
                .create();

        dialog.setOnDismissListener(d -> {
            if (onDismissCallback != null) {
                onDismissCallback.run();
            }
        });
        dialog.show();
    }

    private static int dp(Context context, int dp) {
        float density = context.getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }
}
