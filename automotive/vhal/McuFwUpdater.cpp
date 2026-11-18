#include "McuFwUpdater.h"

#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/stringprintf.h>
#include <openssl/sha.h>

#include <string.h>

#include <chrono>

namespace android {
namespace hardware {
namespace automotive {
namespace vehicle {

namespace {

constexpr int kStatusTimeoutMs = 1000;
constexpr int kBeginTimeoutMs = 3000;   // erases the slot's first sector
constexpr int kEndTimeoutMs = 10000;    // two SHA-256 passes plus the first sector write
constexpr int kRetries = 5;
constexpr uint8_t kBoardRev = 6;

bool tagOk(const mcu_fw_tag_t& t) {
    return t.magic0 == MCU_FW_TAG_MAGIC0 && t.magic1 == MCU_FW_TAG_MAGIC1 &&
           t.board_rev == kBoardRev && t.tbyb <= 1 && !t.reserved[0] && !t.reserved[1] &&
           !t.reserved[2];
}

}  // namespace

std::string McuFwUpdater::Image::version() const {
    if (!hasTag) return "?";
    return android::base::StringPrintf("%u.%u.%u", tag.major, tag.minor, tag.patch);
}

bool McuFwUpdater::loadImage(const std::string& path, Image* out, std::string* err) {
    std::string content;
    if (!android::base::ReadFileToString(path, &content) || content.empty()) {
        if (err) *err = "cannot read " + path;
        return false;
    }
    out->data.assign(content.begin(), content.end());
    SHA256(out->data.data(), out->data.size(), out->sha256);
    out->hasTag = false;
    // Same search as the firmware (fwu_find_tag): last valid match, word aligned.
    for (size_t i = 0; i + sizeof(mcu_fw_tag_t) <= out->data.size(); i += 4) {
        mcu_fw_tag_t t;
        memcpy(&t, out->data.data() + i, sizeof(t));
        if (tagOk(t)) {
            out->tag = t;
            out->hasTag = true;
        }
    }
    if (!out->hasTag) {
        if (err) *err = path + " is not a firmware image for this board";
        return false;
    }
    if (!out->tag.tbyb) {
        if (err) *err = path + " is the plain build (BOOTSEL only); use carradio_mcu_tbyb.bin";
        return false;
    }
    return true;
}

std::string McuFwUpdater::errorString(int err) {
    switch (err) {
        case MCU_FW_OK: return "ok";
        case MCU_FW_ERR_BUSY: return "the running image has not bought itself yet";
        case MCU_FW_ERR_SIZE: return "image empty or larger than the slot";
        case MCU_FW_ERR_SEQUENCE: return "out of sequence";
        case MCU_FW_ERR_HASH: return "SHA-256 mismatch after writing";
        case MCU_FW_ERR_NOT_FW: return "no version tag: not a firmware for this board";
        case MCU_FW_ERR_SAME_VERSION: return "same version as the running firmware";
        case MCU_FW_ERR_NOT_TBYB: return "plain image (BOOTSEL only)";
        case MCU_FW_ERR_FLASH: return "flash write failed";
        case MCU_FW_ERR_NO_SLOTS: return "no A/B partition table (install 0.3.0 over BOOTSEL first)";
        case kErrTimeout: return "no answer from the MCU";
        case kErrNoImage: return "image file missing";
        case kErrBadImage: return "not a TBYB firmware image for this board";
        default: return "error " + std::to_string(err);
    }
}

std::string McuFwUpdater::stateString(int state) {
    switch (state) {
        case MCU_FW_IDLE: return "idle";
        case MCU_FW_RECEIVING: return "receiving";
        case MCU_FW_STAGED: return "staged";
        case MCU_FW_APPLY_PENDING: return "boots at the next power off";
        case MCU_FW_ERROR: return "error";
        default: return "state " + std::to_string(state);
    }
}

McuFwUpdater::McuFwUpdater(McuLink& link) : mLink(link) {
    mLink.setFwStatusCallback([this](const mcu_fw_status_msg_t& st) { onStatus(st); });
}

McuFwUpdater::~McuFwUpdater() {
    mLink.setFwStatusCallback(nullptr);
}

void McuFwUpdater::onStatus(const mcu_fw_status_msg_t& st) {
    {
        std::lock_guard<std::mutex> lk(mMutex);
        mLast = st;
        mSeq++;
    }
    mCv.notify_all();
}

bool McuFwUpdater::request(const void* msg, size_t len, mcu_fw_status_msg_t* out, int timeoutMs) {
    uint64_t seq;
    {
        std::lock_guard<std::mutex> lk(mMutex);
        seq = mSeq;
    }
    if (!mLink.sendReport(msg, len)) return false;
    std::unique_lock<std::mutex> lk(mMutex);
    if (!mCv.wait_for(lk, std::chrono::milliseconds(timeoutMs), [&] { return mSeq != seq; }))
        return false;
    *out = mLast;
    return true;
}

bool McuFwUpdater::query(mcu_fw_status_msg_t* out) {
    mcu_fw_cmd_msg_t m{};
    m.type = MCU_MSG_HOST_FW_QUERY;
    m.magic = MCU_FW_MAGIC;
    for (int i = 0; i < 3; i++)
        if (request(&m, sizeof(m), out, kStatusTimeoutMs)) return true;
    return false;
}

int McuFwUpdater::stage(const Image& img, const std::function<void(int)>& progress) {
    if (!img.hasTag || !img.tag.tbyb) return kErrBadImage;
    const uint32_t size = static_cast<uint32_t>(img.data.size());
    mcu_fw_status_msg_t st{};

    mcu_fw_begin_msg_t b{};
    b.type = MCU_MSG_HOST_FW_BEGIN;
    b.magic = MCU_FW_MAGIC;
    b.size = size;
    memcpy(b.sha256, img.sha256, sizeof(b.sha256));
    if (!request(&b, sizeof(b), &st, kBeginTimeoutMs)) return kErrTimeout;
    if (st.state != MCU_FW_RECEIVING) return st.error ? st.error : MCU_FW_ERR_SEQUENCE;

    int lastPct = -1, retries = 0;
    uint32_t next = st.next_offset;
    while (next < size) {
        mcu_fw_data_msg_t d{};
        d.type = MCU_MSG_HOST_FW_DATA;
        d.offset = next;
        d.len = static_cast<uint8_t>(std::min<uint32_t>(MCU_FW_CHUNK, size - next));
        memcpy(d.data, img.data.data() + next, d.len);
        // A sector erase + program takes ~50 ms every 4 KiB: the timeout covers it.
        if (!request(&d, sizeof(d), &st, kStatusTimeoutMs)) {
            if (++retries > kRetries) return kErrTimeout;
            LOG(WARNING) << "MCU fw: no answer at offset " << next << ", resending";
            continue;
        }
        if (st.state != MCU_FW_RECEIVING) return st.error ? st.error : MCU_FW_ERR_SEQUENCE;
        if (st.next_offset != next) retries = 0;
        next = st.next_offset;
        int pct = static_cast<int>(static_cast<uint64_t>(next) * 100 / size);
        if (pct != lastPct && progress) progress(pct);
        lastPct = pct;
    }

    mcu_fw_cmd_msg_t e{};
    e.type = MCU_MSG_HOST_FW_END;
    e.magic = MCU_FW_MAGIC;
    if (!request(&e, sizeof(e), &st, kEndTimeoutMs)) {
        // The answer may just have been slow: ask once more.
        if (!query(&st)) return kErrTimeout;
    }
    if (st.state != MCU_FW_STAGED) return st.error ? st.error : MCU_FW_ERR_SEQUENCE;
    return MCU_FW_OK;
}

int McuFwUpdater::apply(bool now) {
    mcu_fw_cmd_msg_t m{};
    m.type = MCU_MSG_HOST_FW_APPLY;
    m.arg = now ? MCU_FW_APPLY_NOW : MCU_FW_APPLY_WHEN_OFF;
    m.magic = MCU_FW_MAGIC;
    mcu_fw_status_msg_t st{};
    if (!request(&m, sizeof(m), &st, kStatusTimeoutMs)) {
        // APPLY NOW reboots the MCU right after answering: a lost answer is not an error.
        return now ? MCU_FW_OK : kErrTimeout;
    }
    if (st.state != MCU_FW_APPLY_PENDING) return st.error ? st.error : MCU_FW_ERR_SEQUENCE;
    return MCU_FW_OK;
}

int McuFwUpdater::abort() {
    mcu_fw_cmd_msg_t m{};
    m.type = MCU_MSG_HOST_FW_ABORT;
    m.magic = MCU_FW_MAGIC;
    mcu_fw_status_msg_t st{};
    if (!request(&m, sizeof(m), &st, kStatusTimeoutMs)) return kErrTimeout;
    return st.state == MCU_FW_IDLE ? MCU_FW_OK : st.error;
}

}  // namespace vehicle
}  // namespace automotive
}  // namespace hardware
}  // namespace android
