// BH1750 lux smoothing (hardware independent, see test/test_lux_filter.c).
#pragma once

#include <stdint.h>

// One step per sensor reading (every 200 ms). A real change of the light (more than 1.5x either way,
// and more than 4 lux apart) is followed at once; smaller differences are smoothed (3/4 old + 1/4 new)
// so noise and flicker don't move the backlight. Before 0.2.13 every change was smoothed, which took
// ~1.6 s to reach 90 % of a step; on top of Android's own 2 s ambient-light window that made adaptive
// brightness answer 3-4 s late. prev < 0 means no reading yet.
static inline int32_t lux_filter(int32_t prev, int32_t v) {
    if (prev < 0) return v;
    int32_t lo = prev < v ? prev : v;
    int32_t hi = prev < v ? v : prev;
    if (hi - lo > 4 && hi * 2 > lo * 3) return v;
    return (prev * 3 + v) / 4;
}
