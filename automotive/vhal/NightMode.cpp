#include "NightMode.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace android {
namespace hardware {
namespace automotive {
namespace vehicle {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kRad = kPi / 180.0;

struct SolarTerms {
    double eqTimeMin;  // equation of time, minutes
    double declRad;    // solar declination
};

// NOAA fractional-year series. dayOfYear is 1-based; hour is UTC (fractional).
SolarTerms solarTerms(int dayOfYear, double hour, bool leap) {
    const double g = 2.0 * kPi / (leap ? 366.0 : 365.0) * (dayOfYear - 1 + (hour - 12.0) / 24.0);
    SolarTerms t;
    t.eqTimeMin = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) -
                            0.014615 * cos(2 * g) - 0.040849 * sin(2 * g));
    t.declRad = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) +
                0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g);
    return t;
}

bool isLeap(int year) {
    return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
}

// Sunrise (rising = true) or sunset of the UTC day starting at dayStart, in Unix seconds; 0 if none.
// Two passes: the second evaluates the series at the first estimate's time of day.
int64_t riseOrSet(double latDeg, double lonDeg, int64_t dayStart, int dayOfYear, bool leap,
                  bool rising) {
    double minutes = 720.0;
    for (int pass = 0; pass < 2; pass++) {
        const SolarTerms t = solarTerms(dayOfYear, minutes / 60.0, leap);
        const double cosHa = cos((90.0 - kSunsetElevationDeg) * kRad) /
                                     (cos(latDeg * kRad) * cos(t.declRad)) -
                             tan(latDeg * kRad) * tan(t.declRad);
        if (cosHa > 1.0 || cosHa < -1.0) return 0;  // polar night / midnight sun
        const double haDeg = acos(cosHa) / kRad;
        minutes = 720.0 - 4.0 * (lonDeg + (rising ? haDeg : -haDeg)) - t.eqTimeMin;
    }
    return dayStart + static_cast<int64_t>(llround(minutes * 60.0));
}

}  // namespace

SunInfo sunInfo(double latDeg, double lonDeg, int64_t utc) {
    const time_t tt = static_cast<time_t>(utc);
    std::tm tm{};
    gmtime_r(&tt, &tm);
    const bool leap = isLeap(tm.tm_year + 1900);
    const int dayOfYear = tm.tm_yday + 1;
    const double hour = tm.tm_hour + tm.tm_min / 60.0 + tm.tm_sec / 3600.0;

    const SolarTerms t = solarTerms(dayOfYear, hour, leap);
    // True solar time (minutes) and hour angle.
    const double tst = hour * 60.0 + t.eqTimeMin + 4.0 * lonDeg;
    const double haRad = (tst / 4.0 - 180.0) * kRad;
    double cosZenith = sin(latDeg * kRad) * sin(t.declRad) +
                       cos(latDeg * kRad) * cos(t.declRad) * cos(haRad);
    cosZenith = std::clamp(cosZenith, -1.0, 1.0);

    SunInfo info;
    info.elevationDeg = 90.0 - acos(cosZenith) / kRad;
    const int64_t dayStart = utc - (tm.tm_hour * 3600 + tm.tm_min * 60 + tm.tm_sec);
    info.sunriseUtc = riseOrSet(latDeg, lonDeg, dayStart, dayOfYear, leap, true);
    info.sunsetUtc = riseOrSet(latDeg, lonDeg, dayStart, dayOfYear, leap, false);
    return info;
}

void LuxDarkness::reset() {
    mCount = 0;
    mNext = 0;
    mDark = false;
}

int LuxDarkness::countLast(int seconds, bool wantDark, const Config& config) const {
    int n = 0;
    for (int i = 1; i <= seconds; i++) {
        const int32_t lux = mHistory[(mNext - i + kMaxSeconds) % kMaxSeconds];
        const bool isDark = lux >= 0 && lux < config.darkLux;
        const bool isLight = lux < 0 || lux >= config.lightLux;
        if (wantDark ? isDark : isLight) n++;
    }
    return n;
}

bool LuxDarkness::sample(int32_t lux, const Config& config) {
    mHistory[mNext] = lux;
    mNext = (mNext + 1) % kMaxSeconds;
    if (mCount < kMaxSeconds) mCount++;

    const int darkS = std::clamp(config.darkSeconds, 1, kMaxSeconds);
    const int lightS = std::clamp(config.lightSeconds, 1, kMaxSeconds);
    if (!mDark) {
        if (mCount >= darkS && countLast(darkS, true, config) * 10 >= darkS * 9) mDark = true;
    } else {
        if (mCount >= lightS && countLast(lightS, false, config) * 10 >= lightS * 9) mDark = false;
    }
    return mDark;
}

bool parseLatLon(const std::string& text, double* lat, double* lon) {
    const char* s = text.c_str();
    char* end = nullptr;
    const double a = strtod(s, &end);
    if (end == s || *end != ',') return false;
    const char* s2 = end + 1;
    const double b = strtod(s2, &end);
    if (end == s2 || *end != '\0') return false;
    if (!std::isfinite(a) || !std::isfinite(b) || a < -90 || a > 90 || b < -180 || b > 180)
        return false;
    *lat = a;
    *lon = b;
    return true;
}

}  // namespace vehicle
}  // namespace automotive
}  // namespace hardware
}  // namespace android
