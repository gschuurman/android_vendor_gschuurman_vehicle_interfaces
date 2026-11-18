#include "fw_update.h"

#include <string.h>

static void fail(fwu_t *u, uint8_t err) {
    u->state = MCU_FW_ERROR;
    u->error = err;
}

void fwu_init(fwu_t *u, const fwu_ops_t *ops, uint32_t slot_base, uint32_t slot_size,
              uint8_t major, uint8_t minor, uint8_t patch, uint8_t board_rev, bool buy_pending) {
    memset(u, 0, sizeof(*u));
    u->ops = ops;
    u->slot_base = slot_base;
    u->slot_size = slot_size;
    u->own_major = major;
    u->own_minor = minor;
    u->own_patch = patch;
    u->board_rev = board_rev;
    u->buy_pending = buy_pending;
    u->state = MCU_FW_IDLE;
}

// Invalidate the slot: without its first sector the bootrom finds no image there.
static bool invalidate(fwu_t *u) {
    return u->ops->erase(u->slot_base, FWU_SECTOR);
}

void fwu_begin(fwu_t *u, uint32_t size, const uint8_t sha256[32]) {
    if (u->buy_pending) return fail(u, MCU_FW_ERR_BUSY);
    if (u->slot_size == 0) return fail(u, MCU_FW_ERR_NO_SLOTS);
    if (size == 0 || size > u->slot_size) return fail(u, MCU_FW_ERR_SIZE);
    if (!invalidate(u)) return fail(u, MCU_FW_ERR_FLASH);
    u->state = MCU_FW_RECEIVING;
    u->error = MCU_FW_OK;
    u->size = size;
    u->received = 0;
    memcpy(u->sha, sha256, 32);
    memset(u->first, 0xFF, sizeof(u->first));
    memset(u->buf, 0xFF, sizeof(u->buf));
}

static bool flush_sector(fwu_t *u, uint32_t sector) {
    uint32_t off = u->slot_base + sector * FWU_SECTOR;
    bool ok = u->ops->erase(off, FWU_SECTOR) && u->ops->program(off, u->buf, FWU_SECTOR);
    memset(u->buf, 0xFF, sizeof(u->buf));
    return ok;
}

static bool staged(const fwu_t *u) {
    return u->state == MCU_FW_STAGED || u->state == MCU_FW_APPLY_PENDING;
}

void fwu_data(fwu_t *u, uint32_t offset, const uint8_t *data, uint32_t len) {
    if (staged(u)) return;  // late duplicate (host resend): keep the staged image
    if (u->state != MCU_FW_RECEIVING) return fail(u, MCU_FW_ERR_SEQUENCE);
    if (offset != u->received) return;  // duplicate or gap: the status tells the host where to go on
    if (len == 0 || len > MCU_FW_CHUNK || offset + len > u->size) return fail(u, MCU_FW_ERR_SIZE);
    while (len) {
        uint32_t pos = u->received;
        uint32_t sector = pos / FWU_SECTOR, in = pos % FWU_SECTOR;
        uint32_t n = FWU_SECTOR - in;
        if (n > len) n = len;
        memcpy((sector == 0 ? u->first : u->buf) + in, data, n);
        u->received += n;
        data += n;
        len -= n;
        if (sector > 0 && in + n == FWU_SECTOR && !flush_sector(u, sector))
            return fail(u, MCU_FW_ERR_FLASH);
    }
}

static bool tag_ok(const mcu_fw_tag_t *t, uint8_t board_rev) {
    return t->magic0 == MCU_FW_TAG_MAGIC0 && t->magic1 == MCU_FW_TAG_MAGIC1 &&
           t->board_rev == board_rev && t->tbyb <= 1 && !t->reserved[0] && !t->reserved[1] &&
           !t->reserved[2];
}

const mcu_fw_tag_t *fwu_find_tag(const uint8_t *img, uint32_t len, uint8_t board_rev) {
    const mcu_fw_tag_t *found = NULL;
    // The tag is word aligned in .rodata; take the last match (literal pools come earlier).
    for (uint32_t i = 0; i + sizeof(mcu_fw_tag_t) <= len; i += 4) {
        mcu_fw_tag_t t;
        memcpy(&t, img + i, sizeof(t));
        if (tag_ok(&t, board_rev)) found = (const mcu_fw_tag_t *)(img + i);
    }
    return found;
}

void fwu_end(fwu_t *u) {
    if (staged(u)) return;  // duplicate END
    if (u->state != MCU_FW_RECEIVING || u->received != u->size) return fail(u, MCU_FW_ERR_SEQUENCE);
    uint32_t last = (u->size - 1) / FWU_SECTOR;
    if (last > 0 && u->size % FWU_SECTOR && !flush_sector(u, last)) return fail(u, MCU_FW_ERR_FLASH);

    uint32_t head = u->size < FWU_SECTOR ? u->size : FWU_SECTOR;
    uint32_t rest = u->size - head;
    const uint8_t *tail = rest ? u->ops->map(u->slot_base + FWU_SECTOR) : NULL;
    uint8_t sha[32];
    u->ops->sha256(u->first, head, tail, rest, sha);
    if (memcmp(sha, u->sha, 32)) return fail(u, MCU_FW_ERR_HASH);

    // Version tag (sits in .rodata, never in the first sector in practice; search both parts)
    const mcu_fw_tag_t *t = fwu_find_tag(u->first, head, u->board_rev);
    if (rest) {
        const mcu_fw_tag_t *t2 = fwu_find_tag(tail, rest, u->board_rev);
        if (t2) t = t2;
    }
    if (!t) return fail(u, MCU_FW_ERR_NOT_FW);
    memcpy(&u->staged_tag, t, sizeof(u->staged_tag));
    if (!u->staged_tag.tbyb) return fail(u, MCU_FW_ERR_NOT_TBYB);
    if (u->staged_tag.major == u->own_major && u->staged_tag.minor == u->own_minor &&
        u->staged_tag.patch == u->own_patch)
        return fail(u, MCU_FW_ERR_SAME_VERSION);

    // Everything else is in place: now the first sector makes the slot an image.
    if (!u->ops->program(u->slot_base, u->first, FWU_SECTOR)) return fail(u, MCU_FW_ERR_FLASH);
    u->ops->sha256(u->ops->map(u->slot_base), u->size, NULL, 0, sha);
    if (memcmp(sha, u->sha, 32)) {
        invalidate(u);
        return fail(u, MCU_FW_ERR_HASH);
    }
    u->state = MCU_FW_STAGED;
    u->error = MCU_FW_OK;
}

void fwu_abort(fwu_t *u) {
    if (!u->buy_pending && u->state != MCU_FW_IDLE && u->state != MCU_FW_ERROR) invalidate(u);
    u->state = MCU_FW_IDLE;
    u->error = MCU_FW_OK;
}

bool fwu_apply(fwu_t *u) {
    if (staged(u)) {
        u->state = MCU_FW_APPLY_PENDING;
        return true;
    }
    fail(u, MCU_FW_ERR_SEQUENCE);
    return false;
}

void fwu_fill_status(const fwu_t *u, mcu_fw_status_msg_t *m) {
    memset(m, 0, sizeof(*m));
    m->type = MCU_MSG_FW_STATUS;
    m->state = u->state;
    m->error = u->error;
    m->next_offset = u->received;
    m->size = u->size;
    if (staged(u)) {
        m->staged_major = u->staged_tag.major;
        m->staged_minor = u->staged_tag.minor;
        m->staged_patch = u->staged_tag.patch;
    }
    if (u->buy_pending) m->flags |= MCU_INFO_FLAG_BUY_PENDING;
}
