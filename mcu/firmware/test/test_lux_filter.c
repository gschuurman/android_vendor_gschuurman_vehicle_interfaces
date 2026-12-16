#include <assert.h>
#include <stdio.h>

#include "lux_filter.h"

int main(void) {
    // First reading is taken as is.
    assert(lux_filter(-1, 37) == 37);
    // Big steps follow at once, both ways (flashlight, tunnel).
    assert(lux_filter(0, 66) == 66);
    assert(lux_filter(300, 5000) == 5000);
    assert(lux_filter(5000, 300) == 300);
    assert(lux_filter(66, 0) == 0);
    // Small differences are smoothed.
    assert(lux_filter(100, 120) == 105);   // 1.2x
    assert(lux_filter(100, 80) == 95);
    assert(lux_filter(1000, 1400) == 1100); // 1.4x
    // Tiny absolute differences in the dark are smoothed even when the ratio is large.
    assert(lux_filter(1, 4) == 1);
    assert(lux_filter(2, 0) == 1);
    // Just past the ratio and the absolute limit: follow.
    assert(lux_filter(10, 16) == 16);
    // Maximum BH1750 value does not overflow.
    assert(lux_filter(54612, 54000) == (54612 * 3 + 54000) / 4);
    printf("lux_filter: ok\n");
    return 0;
}
