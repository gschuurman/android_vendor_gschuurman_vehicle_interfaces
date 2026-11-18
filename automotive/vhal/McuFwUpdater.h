// Host side of the MCU firmware update (mcu_protocol.h, "Firmware update"): loads an image,
// streams it into the MCU's other A/B slot and asks the MCU to boot it. Used by mcutool and
// the VHAL. The MCU runs the staged image once and keeps it only if it buys itself (TBYB).
#pragma once

#include <mcu_protocol.h>

#include <condition_variable>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

#include "McuLink.h"

namespace android {
namespace hardware {
namespace automotive {
namespace vehicle {

// Where the build installs the bundled image (the TBYB build of the MCU firmware).
inline constexpr const char* kMcuBundledImage = "/vendor/etc/mcu/mcu.bin";

class McuFwUpdater {
  public:
    struct Image {
        std::vector<uint8_t> data;
        uint8_t sha256[32] = {};
        bool hasTag = false;
        mcu_fw_tag_t tag{};
        std::string version() const;  // "0.3.1", or "?" without a tag
    };

    // Host-side results besides the MCU's MCU_FW_ERR_* codes.
    enum : int {
        kErrTimeout = 100,  // no answer from the MCU (link down, old firmware)
        kErrNoImage = 101,  // file missing or unreadable
        kErrBadImage = 102, // no version tag / not a TBYB build / wrong board
    };

    static bool loadImage(const std::string& path, Image* out, std::string* err);
    static std::string errorString(int err);
    static std::string stateString(int state);

    explicit McuFwUpdater(McuLink& link);
    ~McuFwUpdater();

    // Stream the image into the other slot and have the MCU verify it. Blocking.
    // progress: 0..100. Returns 0 (staged) or an error code.
    int stage(const Image& img, const std::function<void(int)>& progress);
    // Boot the staged image: at the next full power off (default) or now.
    int apply(bool now);
    int abort();
    // Current MCU state; false on timeout.
    bool query(mcu_fw_status_msg_t* out);

  private:
    void onStatus(const mcu_fw_status_msg_t& st);
    // Send a report and wait for the status that follows it.
    bool request(const void* msg, size_t len, mcu_fw_status_msg_t* out, int timeoutMs);

    McuLink& mLink;
    std::mutex mMutex;
    std::condition_variable mCv;
    mcu_fw_status_msg_t mLast{};
    uint64_t mSeq = 0;
};

}  // namespace vehicle
}  // namespace automotive
}  // namespace hardware
}  // namespace android
