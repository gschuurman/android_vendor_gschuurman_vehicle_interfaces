#include "btn_decode.h"

void btn_dec_init(btn_dec_t *d) {
    d->state = 0;
    d->seen = 0;
    d->t0 = 0;
    d->held = BTN_NONE;
}

btn_t btn_decode(uint8_t lines) {
    switch (lines & 0xF) {
        case BTN_LINE_S: return BTN_SCREEN;
        case BTN_LINE_U: return BTN_VOLUP;
        case BTN_LINE_D: return BTN_VOLDN;
        case BTN_LINE_M: return BTN_MUTE;
        case BTN_LINE_S | BTN_LINE_D: return BTN_HOME;
        case BTN_LINE_D | BTN_LINE_M: return BTN_PREV;
        case BTN_LINE_U | BTN_LINE_D: return BTN_PLAY;
        case BTN_LINE_U | BTN_LINE_M: return BTN_NEXT;
        case BTN_LINE_S | BTN_LINE_U: return BTN_VOICE;
        default: return BTN_NONE;
    }
}

uint16_t btn_consumer_usage(btn_t b) {
    switch (b) {
        case BTN_VOLUP: return 0x00E9;  // Volume Increment -> KEY_VOLUMEUP
        case BTN_VOLDN: return 0x00EA;  // Volume Decrement -> KEY_VOLUMEDOWN
        case BTN_MUTE: return 0x00E2;   // Mute -> KEY_MUTE
        case BTN_HOME: return 0x0223;   // AC Home -> KEY_HOMEPAGE (Generic.kl HOME)
        case BTN_PREV: return 0x00B6;   // Scan Previous Track -> KEY_PREVIOUSSONG
        case BTN_PLAY: return 0x00CD;   // Play/Pause -> KEY_PLAYPAUSE
        case BTN_NEXT: return 0x00B5;   // Scan Next Track -> KEY_NEXTSONG
        case BTN_VOICE: return 0x00CF;  // Voice Command -> KEY_VOICECOMMAND (VOICE_ASSIST)
        default: return 0;
    }
}

btn_ev_t btn_dec_step(btn_dec_t *d, uint8_t lines, uint32_t now_ms) {
    btn_ev_t ev = {BTN_NONE, BTN_NONE};
    lines &= 0xF;
    switch (d->state) {
        case 0:
            if (!lines) break;
            d->state = 1;
            d->seen = lines;
            d->t0 = now_ms;
            break;
        case 1:
            d->seen |= lines;
            if (!lines) {
                // Released before the settle time: a short tap still counts.
                ev.press = ev.release = btn_decode(d->seen);
                d->state = 0;
            } else if (now_ms - d->t0 >= BTN_SETTLE_MS) {
                d->held = btn_decode(d->seen);
                ev.press = d->held;
                d->state = 2;
            }
            break;
        default:
            // Pattern changes while held are ignored (one button at a time); wait for all up.
            if (!lines) {
                ev.release = d->held;
                d->held = BTN_NONE;
                d->state = 0;
            }
            break;
    }
    return ev;
}

uint16_t btn_hw_keycode(btn_t b) {
    switch (b) {
    case BTN_VOLUP: return 24;   // KEYCODE_VOLUME_UP
    case BTN_VOLDN: return 25;   // KEYCODE_VOLUME_DOWN
    case BTN_MUTE: return 164;   // KEYCODE_VOLUME_MUTE
    case BTN_HOME: return 3;     // KEYCODE_HOME
    case BTN_PREV: return 88;    // KEYCODE_MEDIA_PREVIOUS
    case BTN_PLAY: return 85;    // KEYCODE_MEDIA_PLAY_PAUSE
    case BTN_NEXT: return 87;    // KEYCODE_MEDIA_NEXT
    case BTN_VOICE: return 231;  // KEYCODE_VOICE_ASSIST
    default: return 0;           // screen button (handled in the MCU) and invalid patterns
    }
}
