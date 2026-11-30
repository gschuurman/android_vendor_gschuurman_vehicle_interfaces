// Display button bar decoder (button bar v4 on J12).
//
// Four lines, each pulled up on the main board and pulled low by a button: S (screen), U (vol+),
// D (vol-), M (mute). Five more buttons pull two lines low at once through Schottky diodes:
// Home S+D, Prev D+M, Play U+D, Next U+M, Voice S+U. The decoder collects the lines that go low
// for BTN_SETTLE_MS after the first one (both lines of a combo fall together, but the per-line
// debounce can finish a few ms apart), then reports one button until every line is released.
// Pure C, no SDK: tested on the host (test/test_btn_decode.c).
#pragma once
#include <stdbool.h>
#include <stdint.h>

#define BTN_LINE_S 0x1u
#define BTN_LINE_U 0x2u
#define BTN_LINE_D 0x4u
#define BTN_LINE_M 0x8u

#define BTN_SETTLE_MS 25u

typedef enum {
    BTN_NONE = 0,
    BTN_SCREEN,
    BTN_VOLUP,
    BTN_VOLDN,
    BTN_MUTE,
    BTN_HOME,
    BTN_PREV,
    BTN_PLAY,
    BTN_NEXT,
    BTN_VOICE,
} btn_t;

typedef struct {
    uint8_t state;   // 0 idle, 1 collecting, 2 held
    uint8_t seen;    // lines seen low while collecting
    uint32_t t0;     // first line low
    btn_t held;      // button reported as pressed (state 2)
} btn_dec_t;

typedef struct {
    btn_t press;     // button that went down this step, or BTN_NONE
    btn_t release;   // button that came up this step, or BTN_NONE
} btn_ev_t;

void btn_dec_init(btn_dec_t *d);
// lines: BTN_LINE_* bits of the lines that are low (pressed) now, already debounced.
// A press and its release can come in the same step (a tap shorter than BTN_SETTLE_MS).
btn_ev_t btn_dec_step(btn_dec_t *d, uint8_t lines, uint32_t now_ms);
// The button a set of low lines means (BTN_NONE for an invalid pattern such as 3 lines).
btn_t btn_decode(uint8_t lines);
// Android keycode of a button. All buttons except Screen reach Android as VHAL HW_KEY_INPUT
// (MCU_PROP_HW_KEY); 0 for Screen, which the MCU handles itself.
uint16_t btn_hw_keycode(btn_t b);
// HID consumer-control usage for a button (0 for the screen button, which the MCU handles).
uint16_t btn_consumer_usage(btn_t b);
