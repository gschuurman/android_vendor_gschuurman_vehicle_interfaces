// Wire protocol between the peripheral board MCU (RP2350B) and the VHAL.
//
// Shared by the firmware (C) and the VHAL (C++). Keep it plain C and change
// MCU_PROTO_VERSION whenever a message layout changes.
//
// Transport: USB HID, vendor usage page 0xFF00, no report IDs, 64-byte input
// and output reports. Android sees it as /dev/hidraw*: one read() returns one
// report, one write() sends one. All integers are little endian.
//
// The MCU sends property updates keyed by real VHAL property IDs (standard IDs
// from VehicleProperty.aidl, plus the vendor IDs below). The host sends
// property writes the same way. A property carries up to two int32 values;
// for FLOAT properties (type bits 0x00600000) v0 holds the IEEE-754 bits.
#ifndef MCU_PROTOCOL_H
#define MCU_PROTOCOL_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MCU_USB_VID 0x2E8A        // Raspberry Pi
#define MCU_USB_PID 0xCA50        // private, not allocated by Raspberry Pi
#define MCU_PROTO_VERSION 1
#define MCU_REPORT_SIZE 64
#define MCU_HID_USAGE_PAGE 0xFF00

// ---- Message types (first byte of every report) ----
enum {
    // MCU -> host
    MCU_MSG_PROPS = 0x01,       // mcu_props_msg_t: property updates
    MCU_MSG_INFO = 0x02,        // mcu_info_msg_t: firmware and board info
    MCU_MSG_LOG = 0x03,         // mcu_log_msg_t: one line of text
    MCU_MSG_FW_STATUS = 0x04,   // mcu_fw_status_msg_t: firmware update state (answers 0x86-0x8B)
    // host -> MCU
    MCU_MSG_HOST_HELLO = 0x81,  // mcu_hello_msg_t: heartbeat, send every second
    MCU_MSG_HOST_SET = 0x82,    // mcu_props_msg_t: property writes
    MCU_MSG_HOST_SNAPSHOT = 0x83, // ask for MCU_MSG_INFO plus every property
    MCU_MSG_HOST_BOOTSEL = 0x84,  // reboot into the USB bootloader (needs magic)
    MCU_MSG_HOST_REBOOT = 0x85,   // mcu_bootsel_msg_t with MCU_REBOOT_MAGIC: plain reboot
    // Firmware update into the other A/B slot (see "Firmware update" below)
    MCU_MSG_HOST_FW_BEGIN = 0x86, // mcu_fw_begin_msg_t
    MCU_MSG_HOST_FW_DATA = 0x87,  // mcu_fw_data_msg_t
    MCU_MSG_HOST_FW_END = 0x88,   // mcu_fw_cmd_msg_t: all data sent, verify and stage
    MCU_MSG_HOST_FW_APPLY = 0x89, // mcu_fw_cmd_msg_t: boot the staged image (arg = MCU_FW_APPLY_*)
    MCU_MSG_HOST_FW_ABORT = 0x8A, // mcu_fw_cmd_msg_t: drop a transfer or staged image
    MCU_MSG_HOST_FW_QUERY = 0x8B, // mcu_fw_cmd_msg_t: just answer with MCU_MSG_FW_STATUS
};

// Flags in mcu_props_msg_t.flags
#define MCU_PROPS_FLAG_SNAPSHOT 0x01      // part of a full snapshot
#define MCU_PROPS_FLAG_SNAPSHOT_END 0x02  // last report of a snapshot

#define MCU_PROPS_PER_MSG 5

typedef struct __attribute__((packed)) {
    uint32_t prop;
    int32_t v0;
    int32_t v1;
} mcu_prop_t;

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_PROPS or MCU_MSG_HOST_SET
    uint8_t seq;
    uint8_t count;  // 1..MCU_PROPS_PER_MSG
    uint8_t flags;
    mcu_prop_t props[MCU_PROPS_PER_MSG];
} mcu_props_msg_t;

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_INFO
    uint8_t proto_version;
    uint8_t fw_major, fw_minor, fw_patch;
    uint8_t reset_reason;   // MCU_RESET_*
    uint8_t board_rev;      // 6 = rev 0.6
    uint8_t flags;          // MCU_INFO_FLAG_*
    uint32_t uptime_s;
    char build[52];         // NUL-terminated build id
} mcu_info_msg_t;

#define MCU_INFO_FLAG_EN_PULLUP 0x01  // VIM3 supply survives MCU resets (R72 is a pull-up)
#define MCU_INFO_FLAG_FW_UPDATE 0x02  // A/B slots: accepts MCU_MSG_HOST_FW_* (firmware >= 0.3.0)
#define MCU_INFO_FLAG_BUY_PENDING 0x04  // running a staged image that has not bought itself yet
#define MCU_INFO_FLAG_SLOT_B    0x08  // running from slot B (else A)

enum { MCU_RESET_POWER_ON = 0, MCU_RESET_WATCHDOG = 1, MCU_RESET_HOST = 2, MCU_RESET_OTHER = 3 };

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_LOG
    uint8_t len;
    char text[62];
} mcu_log_msg_t;

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_HOST_HELLO
    uint8_t proto_version;
    uint8_t reserved[2];
    uint32_t host_uptime_s;
} mcu_hello_msg_t;

#define MCU_BOOTSEL_MAGIC 0xB007CAFEu
#define MCU_REBOOT_MAGIC 0x8E8007EDu

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_HOST_BOOTSEL
    uint8_t reserved[3];
    uint32_t magic; // MCU_BOOTSEL_MAGIC
} mcu_bootsel_msg_t;

// ---- Firmware update ----
// The image is the TBYB build (carradio_mcu_tbyb.bin, shipped as /vendor/etc/mcu/mcu.bin).
// BEGIN, then DATA in order (stop-and-wait: send the next chunk at status.next_offset),
// END (the MCU checks size, SHA-256 and the version tag, writes the first sector last),
// APPLY. The staged image boots once and stays only if it buys itself; see firmware/README.
#define MCU_FW_MAGIC 0x4D465743u   // "CWFM"
#define MCU_FW_CHUNK 56

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_HOST_FW_BEGIN
    uint8_t reserved[3];
    uint32_t magic; // MCU_FW_MAGIC
    uint32_t size;  // image size in bytes
    uint8_t sha256[32];
} mcu_fw_begin_msg_t;

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_HOST_FW_DATA
    uint8_t len;    // 1..MCU_FW_CHUNK
    uint8_t reserved[2];
    uint32_t offset;
    uint8_t data[MCU_FW_CHUNK];
} mcu_fw_data_msg_t;

typedef struct __attribute__((packed)) {
    uint8_t type;   // MCU_MSG_HOST_FW_END/APPLY/ABORT/QUERY
    uint8_t arg;    // APPLY: MCU_FW_APPLY_*
    uint8_t reserved[2];
    uint32_t magic; // MCU_FW_MAGIC
} mcu_fw_cmd_msg_t;

#define MCU_FW_APPLY_WHEN_OFF 1  // at the next full power off (ACC off, VIM3 off): the default
#define MCU_FW_APPLY_NOW 2       // now; with R72 as a pull-down this cuts the VIM3 supply

enum {
    MCU_FW_IDLE = 0,
    MCU_FW_RECEIVING = 1,
    MCU_FW_STAGED = 2,       // verified in the other slot, waiting for APPLY
    MCU_FW_APPLY_PENDING = 3, // APPLY WHEN_OFF accepted, waiting for power off
    MCU_FW_ERROR = 4,
};

enum {
    MCU_FW_OK = 0,
    MCU_FW_ERR_BUSY = 1,      // a staged image is still buying itself: its old slot is the fallback
    MCU_FW_ERR_SIZE = 2,      // empty or larger than the slot
    MCU_FW_ERR_SEQUENCE = 3,  // DATA/END/APPLY out of order
    MCU_FW_ERR_HASH = 4,      // SHA-256 mismatch after writing
    MCU_FW_ERR_NOT_FW = 5,    // no version tag: not a firmware for this board
    MCU_FW_ERR_SAME_VERSION = 6, // same version as the running one (A/B order undefined)
    MCU_FW_ERR_NOT_TBYB = 7,  // plain image: would not survive the next reset
    MCU_FW_ERR_FLASH = 8,
    MCU_FW_ERR_NO_SLOTS = 9,  // no A/B partition table
};

typedef struct __attribute__((packed)) {
    uint8_t type;      // MCU_MSG_FW_STATUS
    uint8_t state;     // MCU_FW_*
    uint8_t error;     // MCU_FW_ERR_*
    int8_t running_slot;  // 0 = A, 1 = B, -1 unknown
    uint32_t next_offset;
    uint32_t size;
    uint8_t staged_major, staged_minor, staged_patch;  // valid in STAGED/APPLY_PENDING
    uint8_t flags;     // MCU_INFO_FLAG_BUY_PENDING
} mcu_fw_status_msg_t;

// Version tag every firmware image carries (found by scanning the image).
#define MCU_FW_TAG_MAGIC0 0x52414343u  // "CCAR"
#define MCU_FW_TAG_MAGIC1 0x57464F49u  // "IOFW"
typedef struct __attribute__((packed)) {
    uint32_t magic0, magic1;
    uint8_t major, minor, patch;
    uint8_t board_rev;
    uint8_t tbyb;      // 1 = try-before-you-buy build
    uint8_t reserved[3];
} mcu_fw_tag_t;

// ---- Property IDs ----
// Standard VHAL properties the link carries (values as in VehicleProperty.aidl).
#define MCU_PROP_PERF_VEHICLE_SPEED    0x11600207  // float m/s, from GNSS (MCU -> host)
#define MCU_PROP_GEAR_SELECTION        0x11400400  // VehicleGear: REVERSE or PARK (MCU -> host)
#define MCU_PROP_NIGHT_MODE            0x11200407  // illumination input (MCU -> host)
#define MCU_PROP_IGNITION_STATE        0x11400409  // VehicleIgnitionState: ON or OFF (MCU -> host)
#define MCU_PROP_AP_POWER_STATE_REQ    0x11410A00  // {VehicleApPowerStateReq, param} (MCU -> host)
#define MCU_PROP_AP_POWER_STATE_REPORT 0x11410A01  // {VehicleApPowerStateReport, param} (host -> MCU)
#define MCU_PROP_DISPLAY_BRIGHTNESS    0x11400A03  // 0..100 (host -> MCU, echoed back)

// Vendor properties (VENDOR | GLOBAL | type | id).
#define MCU_PROP_SCREEN_POWER    0x21400555  // 0/1 backlight on. Both ways (screen button, VHAL)
#define MCU_PROP_BATTERY_MV      0x21400600  // battery voltage at ISO A4, mV
#define MCU_PROP_RAIL_5V_MV      0x21400601  // +5V_SYS (VIM3/screen supply), mV
#define MCU_PROP_BOARD_TEMP      0x21400602  // board temperature (NTC TH1), 0.1 degC
#define MCU_PROP_LUX             0x21400603  // BH1750 light level, lux; -1 = no sensor
#define MCU_PROP_AMP_MODE        0x21400604  // RW: 0 off, 1 on, 2 auto (default)
#define MCU_PROP_AMP_ON          0x21400605  // amp remote output state
#define MCU_PROP_AUDIO_MUTE      0x21400606  // RW: host mute request for the DACs
#define MCU_PROP_INPUTS          0x21400607  // MCU_IN_* bitmask, debounced
#define MCU_PROP_STATUS          0x21400608  // MCU_ST_* bitmask
#define MCU_PROP_POWER_STATE     0x21400609  // mcu_power_state_t
#define MCU_PROP_OFF_DELAY_S     0x2140060A  // RW: suspend -> full power off delay, seconds
#define MCU_PROP_GNSS_CMD        0x2140060B  // W: MCU_GNSS_CMD_*
#define MCU_PROP_GNSS_FIX        0x2141060C  // INT32_VEC {fix 0/1, satellites used}
// INT32_VEC {PPS count, microseconds from the GNSS PPS rising edge to the moment the
// report was queued on the USB endpoint} (MCU -> host). Sent as its own report ahead of
// everything else, once per pulse. The host subtracts v1 from its read() timestamp
// (plus up to one 1 ms USB frame) to date the top of the UTC second. Not a VHAL property.
#define MCU_PROP_GNSS_PPS        0x2141060D
#define MCU_PROP_SUSPEND_SAVE    0x2140060E  // RW: MCU_SAVE_* bits, extra power savings in suspend (default 0)
#define MCU_PROP_TPS_MODE        0x2140060F  // R: TPS55288 MODE register (06h), raw

#define MCU_PROP_IS_FLOAT(p) (((p) & 0x00FF0000u) == 0x00600000u)

// MCU_PROP_INPUTS bits
#define MCU_IN_ACC        (1u << 0)
#define MCU_IN_REVERSE    (1u << 1)
#define MCU_IN_ILLUM      (1u << 2)
#define MCU_IN_HANDBRAKE  (1u << 3)  // reads 0 when the wire is not connected
#define MCU_IN_SBC_ON     (1u << 4)  // VIM3 3.3V rail present
#define MCU_IN_SERVICE    (1u << 5)  // service jumper JP1 fitted
#define MCU_IN_BTN_SCREEN (1u << 8)
#define MCU_IN_BTN_VOLUP  (1u << 9)
#define MCU_IN_BTN_VOLDN  (1u << 10)
#define MCU_IN_BTN_MUTE   (1u << 11)

// MCU_PROP_SUSPEND_SAVE bits (from SUSPEND_SAVE_AFTER_MS into a suspend, undone when it ends)
#define MCU_SAVE_HUB_PARK    (1u << 0)   // hold hub 1 in reset (this MCU's USB, touch, GNSS, hub 2)
#define MCU_SAVE_TPS_PFM     (1u << 1)   // TPS55288 PFM at light load instead of forced PWM

// MCU_PROP_STATUS bits
#define MCU_ST_USBP_PG       (1u << 0)   // phone-port 5V supply power good
#define MCU_ST_USBP_FAULT1   (1u << 1)   // phone port 1 over-current
#define MCU_ST_USBP_FAULT2   (1u << 2)   // phone port 2 over-current
#define MCU_ST_BB_PRESENT    (1u << 3)   // TPS55288 answers on I2C
#define MCU_ST_BB_SCP        (1u << 4)   // TPS55288 short-circuit flag
#define MCU_ST_BB_OCP        (1u << 5)   // TPS55288 over-current flag
#define MCU_ST_BB_OVP        (1u << 6)   // TPS55288 over-voltage flag
#define MCU_ST_LUX_PRESENT   (1u << 7)   // BH1750 answers on I2C
#define MCU_ST_GNSS_POWER    (1u << 8)   // GNSS supply on
#define MCU_ST_GNSS_NMEA     (1u << 9)   // valid NMEA seen in the last 3 s
#define MCU_ST_EN_PULLUP     (1u << 10)  // R72 fitted as a pull-up
#define MCU_ST_LOW_BATTERY   (1u << 11)
#define MCU_ST_HOT           (1u << 12)  // board above the derating temperature
#define MCU_ST_DAC_UNMUTED   (1u << 13)

typedef enum {
    MCU_PWR_OFF = 0,          // VIM3 unpowered, waiting for ACC
    MCU_PWR_BOOTING = 1,      // VIM3 supply on, waiting for its 3.3V rail
    MCU_PWR_RUNNING = 2,      // VIM3 running, ACC on
    MCU_PWR_SHUTDOWN_PREP = 3,// ACC off, Android asked to prepare for sleep
    MCU_PWR_SUSPENDED = 4,    // Android in suspend-to-RAM, VIM3 still powered
    MCU_PWR_WAKING = 5,       // power key pressed, waiting for Android
    MCU_PWR_SHUTTING_DOWN = 6,// Android shutting down, power cut when its rail drops
    MCU_PWR_LATCHED_OFF = 7,  // VIM3 was shut down with ACC on; waits for ACC off
} mcu_power_state_t;

enum {
    MCU_GNSS_CMD_RESET = 1,        // pulse RESET_N
    MCU_GNSS_CMD_POWER_CYCLE = 2,  // supply off for 1 s
    MCU_GNSS_CMD_SAFEBOOT = 3,     // power cycle with SAFEBOOT_N low (firmware recovery)
    MCU_GNSS_CMD_NORMAL = 4,       // leave safeboot: power cycle with SAFEBOOT_N released
};

#ifdef __cplusplus
}
#define MCU_STATIC_ASSERT static_assert
#else
#define MCU_STATIC_ASSERT _Static_assert
#endif

MCU_STATIC_ASSERT(sizeof(mcu_prop_t) == 12, "mcu_prop_t layout");
MCU_STATIC_ASSERT(sizeof(mcu_props_msg_t) == MCU_REPORT_SIZE, "mcu_props_msg_t layout");
MCU_STATIC_ASSERT(sizeof(mcu_info_msg_t) == MCU_REPORT_SIZE, "mcu_info_msg_t layout");
MCU_STATIC_ASSERT(sizeof(mcu_log_msg_t) == MCU_REPORT_SIZE, "mcu_log_msg_t layout");
MCU_STATIC_ASSERT(sizeof(mcu_hello_msg_t) <= MCU_REPORT_SIZE, "mcu_hello_msg_t layout");
MCU_STATIC_ASSERT(sizeof(mcu_bootsel_msg_t) <= MCU_REPORT_SIZE, "mcu_bootsel_msg_t layout");

#endif  // MCU_PROTOCOL_H
