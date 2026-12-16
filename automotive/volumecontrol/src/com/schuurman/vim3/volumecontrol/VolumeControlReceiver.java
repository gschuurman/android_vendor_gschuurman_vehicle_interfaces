package com.schuurman.vim3.volumecontrol;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;

/**
 * Handles the system bar volume buttons exactly like the hardware volume keys.
 *
 * <p>{@link AudioManager#adjustVolume} reaches CarAudioService through its external volume
 * controller (the device sets {@code config_handleVolumeKeysInWindowManager}). CarAudioService
 * picks the volume group for what is playing (media, navigation, call), handles the mute toggle
 * and shows the volume panel.
 */
public class VolumeControlReceiver extends BroadcastReceiver {

    static final String ACTION_VOLUME_UP   = "com.schuurman.vim3.volumecontrol.VOLUME_UP";
    static final String ACTION_VOLUME_DOWN = "com.schuurman.vim3.volumecontrol.VOLUME_DOWN";
    static final String ACTION_VOLUME_MUTE = "com.schuurman.vim3.volumecontrol.VOLUME_MUTE";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;

        int direction;
        switch (action) {
            case ACTION_VOLUME_UP:
                direction = AudioManager.ADJUST_RAISE;
                break;
            case ACTION_VOLUME_DOWN:
                direction = AudioManager.ADJUST_LOWER;
                break;
            case ACTION_VOLUME_MUTE:
                direction = AudioManager.ADJUST_TOGGLE_MUTE;
                break;
            default:
                return;
        }
        context.getSystemService(AudioManager.class)
                .adjustVolume(direction, AudioManager.FLAG_SHOW_UI);
    }
}
