package com.liskovsoft.smartyoutubetv2.common.misc;

import android.content.Context;
import android.view.KeyEvent;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.ClashSettingsPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.PlayerSettingsPresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class PlayerKeyTranslator extends GlobalKeyTranslator {
    private final GeneralData mGeneralData;
    private final Context mContext;
    private final Runnable likeAction = () -> {
        PlaybackPresenter playbackPresenter = getPlaybackPresenter();
        if (playbackPresenter != null && playbackPresenter.getView() != null) {
            int currentState = playbackPresenter.getView().getButtonState(R.id.action_thumbs_up);
            playbackPresenter.onButtonClicked(R.id.action_thumbs_up, currentState);
            MessageHelpers.showMessage(getContext(), currentState == PlayerUI.BUTTON_OFF ? R.string.action_like : R.string.action_like_unset);
        }
    };
    private final Runnable dislikeAction = () -> {
        PlaybackPresenter playbackPresenter = getPlaybackPresenter();
        if (playbackPresenter != null && playbackPresenter.getView() != null) {
            int currentState = playbackPresenter.getView().getButtonState(R.id.action_thumbs_down);
            playbackPresenter.onButtonClicked(R.id.action_thumbs_down, currentState);
            MessageHelpers.showMessage(getContext(), currentState == PlayerUI.BUTTON_OFF ? R.string.action_dislike : R.string.action_dislike_unset);
        }
    };
    private final Runnable speedUpAction = () -> speedUp(true);
    private final Runnable speedDownAction = () -> speedUp(false);
    private final Runnable volumeUpAction = () -> volumeUp(true);
    private final Runnable volumeDownAction = () -> volumeUp(false);
    private final Runnable speedToggleAction = () -> {
        PlaybackPresenter playbackPresenter = getPlaybackPresenter();
        if (playbackPresenter != null && playbackPresenter.getView() != null) {
            float currentSpeed = playbackPresenter.getView().getSpeed();
            playbackPresenter.onButtonClicked(R.id.action_video_speed, currentSpeed != 1.0f ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
        }
    };
    private final Runnable quickMenuAction = this::showPlayerQuickMenu;

    public PlayerKeyTranslator(Context context) {
        super(context);
        mContext = context;
        mGeneralData = GeneralData.instance(context);
    }

    @Override
    protected void initKeyMapping() {
        super.initKeyMapping();

        Map<Integer, Integer> globalKeyMapping = getKeyMapping();

        // Reset global mapping to default
        globalKeyMapping.remove(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        globalKeyMapping.remove(KeyEvent.KEYCODE_MEDIA_REWIND);
        globalKeyMapping.remove(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);

        if (mGeneralData.getFastForwardRewindAction() == GeneralData.ACTION_NEXT_PREVIOUS) {
            globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT);
            globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }

        if (mGeneralData.getNextPreviousAction() == GeneralData.ACTION_FAST_FORWARD_REWIND) {
            globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
            globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND);
        }

        if (mGeneralData.getPageUpDownAction() == GeneralData.ACTION_NEXT_PREVIOUS) {
            globalKeyMapping.put(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT);
            globalKeyMapping.put(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }

        if (mGeneralData.getChannelUpDownAction() == GeneralData.ACTION_NEXT_PREVIOUS) {
            globalKeyMapping.put(KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT);
            globalKeyMapping.put(KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }
        
        if (!PlaybackPresenter.instance(mContext).isInPipMode() && mGeneralData.isRemapPlayToOKEnabled()) {
            globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER);
        } else {
            globalKeyMapping.remove(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        }

        globalKeyMapping.put(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_0); // reset position of the video (if enabled number key handling in the settings)

        // Toggle playback on PLAY/PAUSE. NOTE: cause troubles with IoT handlers!!!
        //globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        //globalKeyMapping.put(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
    }

    @Override
    protected void initActionMapping() {
        super.initActionMapping();

        Map<Integer, Runnable> actionMapping = getActionMapping();

        // BBLLPlus-style: Menu key opens/closes quick playback settings overlay
        actionMapping.put(KeyEvent.KEYCODE_MENU, quickMenuAction);

        if (mGeneralData.isRemapSToSpeedToggleEnabled()) { // New mapping check
            actionMapping.put(KeyEvent.KEYCODE_S, speedToggleAction);
        }

        if (mGeneralData.getPageUpDownAction() == GeneralData.ACTION_LIKE_DISLIKE) {
            actionMapping.put(KeyEvent.KEYCODE_PAGE_UP, likeAction);
            actionMapping.put(KeyEvent.KEYCODE_PAGE_DOWN, dislikeAction);
        } else if (mGeneralData.getPageUpDownAction() == GeneralData.ACTION_SPEED_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_PAGE_UP, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_PAGE_DOWN, speedDownAction);
        } else if (mGeneralData.getPageUpDownAction() == GeneralData.ACTION_SPEED_DOWN_UP) {
            actionMapping.put(KeyEvent.KEYCODE_PAGE_UP, speedDownAction);
            actionMapping.put(KeyEvent.KEYCODE_PAGE_DOWN, speedUpAction);
        }

        if (mGeneralData.getChannelUpDownAction() == GeneralData.ACTION_LIKE_DISLIKE) {
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_UP, likeAction);
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_DOWN, dislikeAction);
        } else if (mGeneralData.getChannelUpDownAction() == GeneralData.ACTION_SPEED_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_UP, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_DOWN, speedDownAction);
        } else if (mGeneralData.getChannelUpDownAction() == GeneralData.ACTION_VOLUME_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_UP, volumeUpAction);
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_DOWN, volumeDownAction);
        } else if (mGeneralData.getChannelUpDownAction() == GeneralData.ACTION_SPEED_TOGGLE) {
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_UP, speedToggleAction);
            actionMapping.put(KeyEvent.KEYCODE_CHANNEL_DOWN, speedToggleAction);
        }

        if (mGeneralData.getFastForwardRewindAction() == GeneralData.ACTION_SPEED_TOGGLE) {
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, speedToggleAction);
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_REWIND, speedToggleAction);
        } else if (mGeneralData.getFastForwardRewindAction() == GeneralData.ACTION_SPEED_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_REWIND, speedDownAction);
        }

        if (mGeneralData.getNextPreviousAction() == GeneralData.ACTION_SPEED_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_NEXT, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_MEDIA_PREVIOUS, speedDownAction);
        }

        if (mGeneralData.getDpadUpDownAction() == GeneralData.ACTION_SPEED_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_DPAD_UP, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_DPAD_DOWN, speedDownAction);
        } else if (mGeneralData.getDpadUpDownAction() == GeneralData.ACTION_VOLUME_UP_DOWN) {
            actionMapping.put(KeyEvent.KEYCODE_DPAD_UP, volumeUpAction);
            actionMapping.put(KeyEvent.KEYCODE_DPAD_DOWN, volumeDownAction);
        }

        if (mGeneralData.isRemapNumbersToSpeedEnabled()) {
            actionMapping.put(KeyEvent.KEYCODE_3, speedUpAction);
            actionMapping.put(KeyEvent.KEYCODE_1, speedDownAction);
        }

        if (mGeneralData.isRemapDpadLeftToVolumeEnabled()) {
            actionMapping.put(KeyEvent.KEYCODE_DPAD_LEFT, volumeDownAction);
            actionMapping.put(KeyEvent.KEYCODE_DPAD_RIGHT, volumeUpAction);
        }
    }

    private void speedUp(boolean up) {
        PlayerTweaksData data = PlayerTweaksData.instance(mContext);
        float[] speedSteps = data.isLongSpeedListEnabled() ? Utils.SPEED_LIST_LONG :
                data.isExtraLongSpeedListEnabled() ? Utils.SPEED_LIST_EXTRA_LONG : Utils.SPEED_LIST_SHORT;

        PlaybackPresenter playbackPresenter = getPlaybackPresenter();

        if (playbackPresenter != null && playbackPresenter.getView() != null) {
            float currentSpeed = playbackPresenter.getView().getSpeed();
            int currentIndex = Arrays.binarySearch(speedSteps, currentSpeed);

            if (currentIndex < 0) {
                currentIndex = Arrays.binarySearch(speedSteps, 1.0f);
            }

            int newIndex = up ? currentIndex + 1 : currentIndex - 1;

            float speed = newIndex >= 0 && newIndex < speedSteps.length ? speedSteps[newIndex] : speedSteps[currentIndex];

            PlayerData.instance(mContext).setSpeed(speed);
            playbackPresenter.getView().setSpeed(speed);
            MessageHelpers.showMessage(mContext, String.format("%sx", speed));
        }
    }

    private void volumeUp(boolean up) {
        PlaybackPresenter playbackPresenter = getPlaybackPresenter();

        if (playbackPresenter != null && playbackPresenter.getView() != null) {
            Utils.volumeUp(mContext, playbackPresenter.getView(), up);
        }
    }

    /**
     * BBLLPlus-style quick playback menu invoked via TV remote MENU key.
     */
    private void showPlayerQuickMenu() {
        AppDialogPresenter dialog = AppDialogPresenter.instance(mContext);
        if (dialog.isDialogShown()) {
            dialog.closeDialog();
            return;
        }
        PlaybackPresenter presenter = getPlaybackPresenter();
        if (presenter == null || presenter.getView() == null) {
            return;
        }

        List<OptionItem> items = new ArrayList<>();
        items.add(UiOptionItem.from("画质 / 音轨设置", "切换 1080p / 720p / 4K 编码与音轨", opt -> {
            dialog.closeDialog();
            presenter.onButtonClicked(R.id.lb_control_high_quality, PlayerUI.BUTTON_OFF);
        }));
        items.add(UiOptionItem.from("播放倍速 (" + presenter.getView().getSpeed() + "x)", "快速调整播放速度", opt -> {
            dialog.closeDialog();
            presenter.onButtonClicked(R.id.action_video_speed, PlayerUI.BUTTON_OFF);
        }));
        items.add(UiOptionItem.from("字幕开关与语言", "选择或关闭视频字幕", opt -> {
            dialog.closeDialog();
            presenter.onButtonClicked(R.id.lb_control_closed_captioning, PlayerUI.BUTTON_OFF);
        }));
        items.add(UiOptionItem.from("快进步长设置", "调整方向键每次快进/快退秒数", opt -> {
            dialog.closeDialog();
            presenter.onButtonClicked(R.id.action_seek_interval, PlayerUI.BUTTON_OFF);
        }));
        items.add(UiOptionItem.from("画面比例 / 缩放", "调整全屏裁剪与宽高比", opt -> {
            dialog.closeDialog();
            presenter.onButtonClicked(R.id.action_video_zoom, PlayerUI.BUTTON_OFF);
        }));
        items.add(UiOptionItem.from("Clash 代理 / 切换节点", "不退出视频直接切换代理节点或测速", opt -> {
            dialog.closeDialog();
            ClashSettingsPresenter.instance(mContext).show();
        }));
        items.add(UiOptionItem.from("更多播放器设置", "打开完整播放器选项", opt -> {
            dialog.closeDialog();
            PlayerSettingsPresenter.instance(mContext).show();
        }));

        dialog.appendStringsCategory("快捷控制", items);
        dialog.showDialog("播放快捷菜单");
    }

    private PlaybackPresenter getPlaybackPresenter() {
        return PlaybackPresenter.instance(mContext);
    }

    private Context getContext() {
        return mContext;
    }
}