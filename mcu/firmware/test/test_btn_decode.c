#include <assert.h>
#include <stdio.h>

#include "btn_decode.h"

static btn_dec_t d;
static uint32_t t;

// Run the decoder for ms milliseconds with the given lines low; return the first press/release.
static btn_ev_t run(uint8_t lines, uint32_t ms) {
    btn_ev_t out = {BTN_NONE, BTN_NONE};
    for (uint32_t i = 0; i < ms; i++, t++) {
        btn_ev_t e = btn_dec_step(&d, lines, t);
        if (e.press && !out.press) out.press = e.press;
        if (e.release && !out.release) out.release = e.release;
    }
    return out;
}

int main(void) {
    btn_dec_init(&d);
    t = 1000;

    // Single buttons: press after the settle time, release when up.
    btn_ev_t e = run(BTN_LINE_U, 100);
    assert(e.press == BTN_VOLUP && e.release == BTN_NONE);
    e = run(0, 10);
    assert(e.press == BTN_NONE && e.release == BTN_VOLUP);

    // Combo with the second line 8 ms late (debounce skew): one Play, no vol+.
    e = run(BTN_LINE_U, 8);
    assert(e.press == BTN_NONE);
    e = run(BTN_LINE_U | BTN_LINE_D, 200);
    assert(e.press == BTN_PLAY);
    e = run(0, 5);
    assert(e.release == BTN_PLAY);

    // Every combo decodes.
    const struct { uint8_t l; btn_t b; } map[] = {
        {BTN_LINE_S, BTN_SCREEN}, {BTN_LINE_D, BTN_VOLDN}, {BTN_LINE_M, BTN_MUTE},
        {BTN_LINE_S | BTN_LINE_D, BTN_HOME}, {BTN_LINE_D | BTN_LINE_M, BTN_PREV},
        {BTN_LINE_U | BTN_LINE_M, BTN_NEXT}, {BTN_LINE_S | BTN_LINE_U, BTN_VOICE}};
    for (unsigned i = 0; i < sizeof map / sizeof map[0]; i++) {
        e = run(map[i].l, 60);
        assert(e.press == map[i].b);
        e = run(0, 5);
        assert(e.release == map[i].b);
    }

    // Short tap (released inside the settle window) still gives press + release.
    e = run(BTN_LINE_M, 10);
    assert(e.press == BTN_NONE);
    e = btn_dec_step(&d, 0, t++);
    assert(e.press == BTN_MUTE && e.release == BTN_MUTE);

    // A second line during a hold is ignored until everything is up.
    e = run(BTN_LINE_D, 60);
    assert(e.press == BTN_VOLDN);
    e = run(BTN_LINE_D | BTN_LINE_U, 60);
    assert(e.press == BTN_NONE && e.release == BTN_NONE);
    e = run(0, 5);
    assert(e.release == BTN_VOLDN);

    // Invalid pattern (3 lines, e.g. a stuck line plus a combo): reported as BTN_NONE.
    e = run(BTN_LINE_S | BTN_LINE_U | BTN_LINE_D, 60);
    assert(e.press == BTN_NONE);
    run(0, 5);

    // Timer wrap.
    btn_dec_init(&d);
    t = 0xFFFFFFF0u;
    e = run(BTN_LINE_S, 60);
    assert(e.press == BTN_SCREEN);

    assert(btn_consumer_usage(BTN_SCREEN) == 0);
    assert(btn_hw_keycode(BTN_SCREEN) == 0 && btn_hw_keycode(BTN_NONE) == 0);
    assert(btn_hw_keycode(BTN_VOLUP) == 24 && btn_hw_keycode(BTN_VOLDN) == 25);
    assert(btn_hw_keycode(BTN_MUTE) == 164 && btn_hw_keycode(BTN_HOME) == 3);
    assert(btn_hw_keycode(BTN_PREV) == 88 && btn_hw_keycode(BTN_PLAY) == 85);
    assert(btn_hw_keycode(BTN_NEXT) == 87 && btn_hw_keycode(BTN_VOICE) == 231);
    assert(btn_consumer_usage(BTN_HOME) == 0x0223);
    printf("test_btn_decode: OK\n");
    return 0;
}
