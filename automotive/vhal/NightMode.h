// Day/night for VehicleProperty::NIGHT_MODE (CarNightService -> UiModeManager -> every app's
// night configuration): night while the sun is below the horizon at the car's position, or while
// the light sensor reports sustained darkness (tunnel, parking garage). The headlight input is
// not used: the driver always has the lights on.
//
// Hardware independent (host test: NightModeTest.cpp).
#pragma once

#include <cstdint>
#include <ctime>
#include <string>

namespace android {
namespace hardware {
namespace automotive {
namespace vehicle {

// Sun position after NOAA's "General Solar Position Calculations" (fractional-year series for the
// equation of time and the declination; about a minute from the full ephemeris).
struct SunInfo {
    double elevationDeg;  // geometric elevation of the sun's centre
    // Today's (UTC date of `utc`) sunrise and sunset in Unix seconds; 0 when the sun does not rise
    // or set that day (polar night / midnight sun).
    int64_t sunriseUtc;
    int64_t sunsetUtc;
};
SunInfo sunInfo(double latDeg, double lonDeg, int64_t utc);

// Sunrise/sunset are the moments the upper limb touches the horizon (refraction 34' + radius 16').
constexpr double kSunsetElevationDeg = -0.833;
inline bool sunDown(double latDeg, double lonDeg, int64_t utc) {
    return sunInfo(latDeg, lonDeg, utc).elevationDeg < kSunsetElevationDeg;
}

// "Sustained darkness" from the lux readings, sampled once a second. Dark starts when at least 90 %
// of the last `darkSeconds` samples were below `darkLux`, and ends when at least 90 % of the last
// `lightSeconds` samples were at or above `lightLux` (both a level and a time hysteresis, so neither
// the shadow of a bridge nor a passing lamp flips the theme). An unknown reading (-1: no sensor)
// counts as light, so a missing sensor leaves only the sun.
class LuxDarkness {
  public:
    struct Config {
        int darkLux = 5;
        int lightLux = 10;
        int darkSeconds = 15;
        int lightSeconds = 5;
    };
    static constexpr int kMaxSeconds = 120;

    // One sample (call once a second). Returns the dark state after it.
    bool sample(int32_t lux, const Config& config);
    bool dark() const { return mDark; }
    void reset();

  private:
    int countLast(int seconds, bool wantDark, const Config& config) const;

    int32_t mHistory[kMaxSeconds] = {};
    int mCount = 0;  // valid samples in mHistory (up to kMaxSeconds)
    int mNext = 0;   // ring index of the next sample
    bool mDark = false;
};

// "lat,lon" in degrees (as written by the GNSS HAL to persist.vendor.gnss.last_fix). False when the
// text is not a plausible position.
bool parseLatLon(const std::string& text, double* lat, double* lon);

}  // namespace vehicle
}  // namespace automotive
}  // namespace hardware
}  // namespace android
