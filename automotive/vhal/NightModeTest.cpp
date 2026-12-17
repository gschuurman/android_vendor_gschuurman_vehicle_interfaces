#include "NightMode.h"

#include <gtest/gtest.h>

#include <cstdlib>

using namespace android::hardware::automotive::vehicle;

// Unix seconds of a UTC date and time.
static int64_t utc(int y, int mo, int d, int h, int mi) {
    std::tm t{};
    t.tm_year = y - 1900;
    t.tm_mon = mo - 1;
    t.tm_mday = d;
    t.tm_hour = h;
    t.tm_min = mi;
    return timegm(&t);
}

// Reference times: NOAA Solar Calculator (gml.noaa.gov/grad/solcalc), rounded to the minute.
TEST(SunTest, AmsterdamWinter) {
    // 2026-12-17, Amsterdam 52.37 N 4.90 E: sunrise 07:46 UTC, sunset 15:27 UTC.
    SunInfo s = sunInfo(52.37, 4.90, utc(2026, 12, 17, 12, 0));
    EXPECT_NEAR(s.sunriseUtc, utc(2026, 12, 17, 7, 46), 3 * 60);
    EXPECT_NEAR(s.sunsetUtc, utc(2026, 12, 17, 15, 27), 3 * 60);
    EXPECT_GT(s.elevationDeg, 10.0);  // noon: ~14 deg
    EXPECT_LT(s.elevationDeg, 16.0);
}

TEST(SunTest, AmsterdamSummer) {
    // 2026-06-21: sunrise 03:18 UTC, sunset 20:06 UTC.
    SunInfo s = sunInfo(52.37, 4.90, utc(2026, 6, 21, 12, 0));
    EXPECT_NEAR(s.sunriseUtc, utc(2026, 6, 21, 3, 18), 3 * 60);
    EXPECT_NEAR(s.sunsetUtc, utc(2026, 6, 21, 20, 6), 3 * 60);
}

TEST(SunTest, DayAndNightAroundSunset) {
    const double lat = 51.96, lon = 5.76;
    SunInfo s = sunInfo(lat, lon, utc(2026, 12, 17, 12, 0));
    EXPECT_FALSE(sunDown(lat, lon, s.sunsetUtc - 120));
    EXPECT_TRUE(sunDown(lat, lon, s.sunsetUtc + 120));
    EXPECT_TRUE(sunDown(lat, lon, s.sunriseUtc - 120));
    EXPECT_FALSE(sunDown(lat, lon, s.sunriseUtc + 120));
    EXPECT_TRUE(sunDown(lat, lon, utc(2026, 12, 17, 23, 0)));
    EXPECT_TRUE(sunDown(lat, lon, utc(2026, 12, 17, 2, 0)));
    EXPECT_FALSE(sunDown(lat, lon, utc(2026, 12, 17, 10, 13)));
}

TEST(SunTest, SouthernHemisphereAndWest) {
    // Sydney 2026-12-17 (summer): sunrise 18:40 UTC (previous UTC day 05:40 AEDT), sunset 09:03 UTC.
    SunInfo s = sunInfo(-33.87, 151.21, utc(2026, 12, 17, 2, 0));
    EXPECT_NEAR(s.sunsetUtc, utc(2026, 12, 17, 9, 3), 4 * 60);
    EXPECT_FALSE(sunDown(-33.87, 151.21, utc(2026, 12, 17, 2, 0)));   // 13:00 local
    EXPECT_TRUE(sunDown(-33.87, 151.21, utc(2026, 12, 17, 14, 0)));   // 01:00 local
    // New York 2026-12-17: 12:00 local = 17:00 UTC day, 03:00 UTC night.
    EXPECT_FALSE(sunDown(40.71, -74.01, utc(2026, 12, 17, 17, 0)));
    EXPECT_TRUE(sunDown(40.71, -74.01, utc(2026, 12, 17, 3, 0)));
}

TEST(SunTest, PolarDayAndNight) {
    SunInfo summer = sunInfo(69.65, 18.96, utc(2026, 6, 21, 0, 0));  // Tromsø midnight sun
    EXPECT_EQ(summer.sunriseUtc, 0);
    EXPECT_EQ(summer.sunsetUtc, 0);
    EXPECT_GT(summer.elevationDeg, 0.0);
    SunInfo winter = sunInfo(69.65, 18.96, utc(2026, 12, 21, 11, 0));  // polar night
    EXPECT_EQ(winter.sunriseUtc, 0);
    EXPECT_LT(winter.elevationDeg, kSunsetElevationDeg);
}

static LuxDarkness::Config cfg() { return LuxDarkness::Config{}; }  // 5 / 10 lux, 15 / 5 s

TEST(LuxTest, SustainedDarkness) {
    LuxDarkness d;
    for (int i = 0; i < 14; i++) EXPECT_FALSE(d.sample(2, cfg()));
    EXPECT_TRUE(d.sample(2, cfg()));  // after 15 s
}

TEST(LuxTest, ShortDarknessIgnored) {
    LuxDarkness d;
    for (int i = 0; i < 100; i++) d.sample(500, cfg());
    for (int i = 0; i < 10; i++) EXPECT_FALSE(d.sample(0, cfg()));  // bridge / short underpass
    for (int i = 0; i < 20; i++) EXPECT_FALSE(d.sample(500, cfg()));
}

TEST(LuxTest, OneLampDoesNotStopDarkening) {
    LuxDarkness d;
    for (int i = 0; i < 7; i++) d.sample(1, cfg());
    d.sample(40, cfg());  // one lamp
    bool dark = false;
    for (int i = 0; i < 7; i++) dark = d.sample(1, cfg());
    EXPECT_TRUE(dark);
}

TEST(LuxTest, Hysteresis) {
    LuxDarkness d;
    for (int i = 0; i < 20; i++) d.sample(3, cfg());
    ASSERT_TRUE(d.dark());
    for (int i = 0; i < 60; i++) EXPECT_TRUE(d.sample(7, cfg()));  // between the thresholds: stays
    for (int i = 0; i < 4; i++) EXPECT_TRUE(d.sample(50, cfg()));
    EXPECT_FALSE(d.sample(50, cfg()));  // 5 s light
    for (int i = 0; i < 60; i++) EXPECT_FALSE(d.sample(7, cfg()));  // between: stays light
}

TEST(LuxTest, MissingSensorIsLight) {
    LuxDarkness d;
    for (int i = 0; i < 60; i++) EXPECT_FALSE(d.sample(-1, cfg()));
    for (int i = 0; i < 20; i++) d.sample(0, cfg());
    ASSERT_TRUE(d.dark());
    for (int i = 0; i < 5; i++) d.sample(-1, cfg());
    EXPECT_FALSE(d.dark());
}

TEST(LuxTest, BenchReadingIsDay) {
    LuxDarkness d;  // the bench sensor reads a steady 5 lux in daytime
    for (int i = 0; i < 120; i++) EXPECT_FALSE(d.sample(5, cfg()));
}

TEST(ParseTest, LatLon) {
    double lat = 0, lon = 0;
    EXPECT_TRUE(parseLatLon("52.0,5.8", &lat, &lon));
    EXPECT_DOUBLE_EQ(lat, 52.0);
    EXPECT_DOUBLE_EQ(lon, 5.8);
    EXPECT_TRUE(parseLatLon("-33.9,151.2", &lat, &lon));
    EXPECT_FALSE(parseLatLon("", &lat, &lon));
    EXPECT_FALSE(parseLatLon("52.0", &lat, &lon));
    EXPECT_FALSE(parseLatLon("95,5", &lat, &lon));
    EXPECT_FALSE(parseLatLon("52,5x", &lat, &lon));
}
