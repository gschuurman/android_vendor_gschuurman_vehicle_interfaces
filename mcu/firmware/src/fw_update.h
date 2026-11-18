// Firmware update into the other A/B slot (protocol: mcu_protocol.h, "Firmware update").
// Pure logic: flash and SHA-256 are injected, so the host tests run it against a RAM flash.
#pragma once
#include <stdbool.h>
#include <stdint.h>

#include "mcu_protocol.h"

#define FWU_SECTOR 4096u

typedef struct {
    // Storage offsets (from the start of flash), sector aligned, len a multiple of FWU_SECTOR.
    bool (*erase)(uint32_t off, uint32_t len);
    bool (*program)(uint32_t off, const uint8_t *data, uint32_t len);
    // Read access to storage (untranslated), valid for the whole slot.
    const uint8_t *(*map)(uint32_t off);
    // SHA-256 over a then b.
    void (*sha256)(const uint8_t *a, uint32_t alen, const uint8_t *b, uint32_t blen, uint8_t out[32]);
} fwu_ops_t;

typedef struct {
    const fwu_ops_t *ops;
    // The slot we may write (the one we are not running from); size 0 = no A/B table.
    uint32_t slot_base, slot_size;
    uint8_t own_major, own_minor, own_patch, board_rev;
    bool buy_pending;  // running image not bought: its old slot (our target) is the fallback

    uint8_t state, error;
    uint32_t size, received;
    uint8_t sha[32];
    mcu_fw_tag_t staged_tag;
    uint8_t first[FWU_SECTOR];  // sector 0, written last
    uint8_t buf[FWU_SECTOR];    // sector being filled (sectors >= 1)
} fwu_t;

void fwu_init(fwu_t *u, const fwu_ops_t *ops, uint32_t slot_base, uint32_t slot_size,
              uint8_t major, uint8_t minor, uint8_t patch, uint8_t board_rev, bool buy_pending);
void fwu_begin(fwu_t *u, uint32_t size, const uint8_t sha256[32]);
void fwu_data(fwu_t *u, uint32_t offset, const uint8_t *data, uint32_t len);
void fwu_end(fwu_t *u);
void fwu_abort(fwu_t *u);
// APPLY: true if accepted (state goes to APPLY_PENDING; the caller reboots when allowed).
bool fwu_apply(fwu_t *u);
void fwu_fill_status(const fwu_t *u, mcu_fw_status_msg_t *m);

// Find the version tag in an image (last valid match). NULL if none.
const mcu_fw_tag_t *fwu_find_tag(const uint8_t *img, uint32_t len, uint8_t board_rev);
