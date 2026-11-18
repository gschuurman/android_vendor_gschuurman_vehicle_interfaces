// Host test for fw_update.c against a RAM "flash" (erase = 0xFF, program can only clear bits).
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "fw_update.h"

#define FLASH_SIZE (64u * FWU_SECTOR)
#define SLOT_BASE (8u * FWU_SECTOR)
#define SLOT_SIZE (32u * FWU_SECTOR)

static uint8_t flash[FLASH_SIZE];
static int erases, programs;
static uint32_t last_program_off;
static bool flash_fail;

static bool f_erase(uint32_t off, uint32_t len) {
    assert(off % FWU_SECTOR == 0 && len % FWU_SECTOR == 0 && off + len <= FLASH_SIZE);
    assert(off >= SLOT_BASE && off + len <= SLOT_BASE + SLOT_SIZE);  // never outside the slot
    if (flash_fail) return false;
    memset(flash + off, 0xFF, len);
    erases++;
    return true;
}

static bool f_program(uint32_t off, const uint8_t *d, uint32_t len) {
    assert(off >= SLOT_BASE && off + len <= SLOT_BASE + SLOT_SIZE);
    if (flash_fail) return false;
    for (uint32_t i = 0; i < len; i++) flash[off + i] &= d[i];
    programs++;
    last_program_off = off;
    return true;
}

static const uint8_t *f_map(uint32_t off) { return flash + off; }

// ---- minimal SHA-256 ----
static const uint32_t K[64] = {
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
#define ROR(x, n) (((x) >> (n)) | ((x) << (32 - (n))))
typedef struct { uint32_t h[8]; uint8_t blk[64]; uint32_t n; uint64_t total; } sha_t;
static void sha_block(sha_t *s, const uint8_t *p) {
    uint32_t w[64], a[8];
    for (int i = 0; i < 16; i++) w[i] = (uint32_t)p[4*i] << 24 | p[4*i+1] << 16 | p[4*i+2] << 8 | p[4*i+3];
    for (int i = 16; i < 64; i++)
        w[i] = (ROR(w[i-2],17) ^ ROR(w[i-2],19) ^ (w[i-2] >> 10)) + w[i-7] +
               (ROR(w[i-15],7) ^ ROR(w[i-15],18) ^ (w[i-15] >> 3)) + w[i-16];
    memcpy(a, s->h, sizeof(a));
    for (int i = 0; i < 64; i++) {
        uint32_t t1 = a[7] + (ROR(a[4],6) ^ ROR(a[4],11) ^ ROR(a[4],25)) + ((a[4] & a[5]) ^ (~a[4] & a[6])) + K[i] + w[i];
        uint32_t t2 = (ROR(a[0],2) ^ ROR(a[0],13) ^ ROR(a[0],22)) + ((a[0] & a[1]) ^ (a[0] & a[2]) ^ (a[1] & a[2]));
        memmove(a + 1, a, 7 * sizeof(uint32_t));
        a[4] += t1;
        a[0] = t1 + t2;
    }
    for (int i = 0; i < 8; i++) s->h[i] += a[i];
}
static void sha_init(sha_t *s) {
    static const uint32_t h0[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                                   0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
    memcpy(s->h, h0, sizeof(h0)); s->n = 0; s->total = 0;
}
static void sha_update(sha_t *s, const uint8_t *d, uint32_t len) {
    s->total += len;
    while (len--) { s->blk[s->n++] = *d++; if (s->n == 64) { sha_block(s, s->blk); s->n = 0; } }
}
static void sha_final(sha_t *s, uint8_t out[32]) {
    uint64_t bits = s->total * 8;
    uint8_t one = 0x80, zero = 0;
    sha_update(s, &one, 1);
    while (s->n != 56) sha_update(s, &zero, 1);
    for (int i = 7; i >= 0; i--) { uint8_t b = (uint8_t)(bits >> (8 * i)); sha_update(s, &b, 1); }
    for (int i = 0; i < 8; i++) { out[4*i] = s->h[i] >> 24; out[4*i+1] = s->h[i] >> 16; out[4*i+2] = s->h[i] >> 8; out[4*i+3] = s->h[i]; }
}
static void f_sha(const uint8_t *a, uint32_t alen, const uint8_t *b, uint32_t blen, uint8_t out[32]) {
    sha_t s;
    sha_init(&s);
    if (alen) sha_update(&s, a, alen);
    if (blen) sha_update(&s, b, blen);
    sha_final(&s, out);
}

static const fwu_ops_t ops = {f_erase, f_program, f_map, f_sha};
static fwu_t u;

// Fake image: pseudo-random bytes, a decoy magic pair (like a literal pool) early on, and the
// real tag near the end.
static uint8_t *make_image(uint32_t size, int with_tag, uint8_t tbyb, uint8_t maj, uint8_t min, uint8_t pat) {
    uint8_t *img = malloc(size);
    uint32_t x = 12345;
    for (uint32_t i = 0; i < size; i++) { x = x * 1103515245u + 12345u; img[i] = (uint8_t)(x >> 16); }
    uint32_t decoy[3] = {MCU_FW_TAG_MAGIC0, MCU_FW_TAG_MAGIC1, 0xdeadbeef};
    memcpy(img + 0x200, decoy, sizeof(decoy));
    if (with_tag) {
        mcu_fw_tag_t t = {MCU_FW_TAG_MAGIC0, MCU_FW_TAG_MAGIC1, maj, min, pat, 6, tbyb, {0, 0, 0}};
        memcpy(img + (size - 64) / 4 * 4, &t, sizeof(t));
    }
    return img;
}

static void send(const uint8_t *img, uint32_t size) {
    for (uint32_t off = 0; off < size;) {
        uint32_t n = size - off < MCU_FW_CHUNK ? size - off : MCU_FW_CHUNK;
        fwu_data(&u, off, img + off, n);
        assert(u.state == MCU_FW_RECEIVING);
        off = u.received;
    }
}

static void reset_flash(void) {
    memset(flash, 0xA5, sizeof(flash));  // stale old image everywhere
    erases = programs = 0;
    flash_fail = false;
}

static void transfer(uint8_t *img, uint32_t size, const uint8_t *sha_override) {
    uint8_t sha[32];
    f_sha(img, size, NULL, 0, sha);
    fwu_begin(&u, size, sha_override ? sha_override : sha);
    assert(u.state == MCU_FW_RECEIVING);
    send(img, size);
    fwu_end(&u);
}

int main(void) {
    const uint32_t size = 3 * FWU_SECTOR + 1234;

    // 1. good transfer: staged, slot holds the image, first sector written last
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    uint8_t *img = make_image(size, 1, 1, 0, 3, 1);
    transfer(img, size, NULL);
    assert(u.state == MCU_FW_STAGED && u.error == MCU_FW_OK);
    assert(memcmp(flash + SLOT_BASE, img, size) == 0);
    assert(last_program_off == SLOT_BASE);
    for (uint32_t i = size; i < 4 * FWU_SECTOR; i++) assert(flash[SLOT_BASE + i] == 0xFF);
    assert(flash[SLOT_BASE + SLOT_SIZE] == 0xA5);  // past the slot untouched
    mcu_fw_status_msg_t st;
    fwu_fill_status(&u, &st);
    assert(st.staged_major == 0 && st.staged_minor == 3 && st.staged_patch == 1);
    // late duplicates keep the staged image; apply
    fwu_data(&u, 0, img, MCU_FW_CHUNK);
    fwu_end(&u);
    assert(u.state == MCU_FW_STAGED);
    assert(fwu_apply(&u) && u.state == MCU_FW_APPLY_PENDING);
    free(img);

    // 2. hash mismatch: error, slot has no image (first sector erased)
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    img = make_image(size, 1, 1, 0, 3, 1);
    uint8_t bad[32] = {1};
    transfer(img, size, bad);
    assert(u.state == MCU_FW_ERROR && u.error == MCU_FW_ERR_HASH);
    for (uint32_t i = 0; i < FWU_SECTOR; i++) assert(flash[SLOT_BASE + i] == 0xFF);
    free(img);

    // 3. same version, 4. plain (not TBYB), 5. no tag: refused, first sector stays erased
    struct { int tag; uint8_t tbyb, maj, min, pat; uint8_t err; } cases[] = {
        {1, 1, 0, 3, 0, MCU_FW_ERR_SAME_VERSION},
        {1, 0, 0, 3, 1, MCU_FW_ERR_NOT_TBYB},
        {0, 1, 0, 3, 1, MCU_FW_ERR_NOT_FW},
    };
    for (unsigned c = 0; c < sizeof(cases) / sizeof(cases[0]); c++) {
        reset_flash();
        fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
        img = make_image(size, cases[c].tag, cases[c].tbyb, cases[c].maj, cases[c].min, cases[c].pat);
        transfer(img, size, NULL);
        assert(u.state == MCU_FW_ERROR && u.error == cases[c].err);
        for (uint32_t i = 0; i < FWU_SECTOR; i++) assert(flash[SLOT_BASE + i] == 0xFF);
        free(img);
    }

    // 6. buy pending: refused before touching flash (the target slot is the fallback)
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, true);
    uint8_t sha[32] = {0};
    fwu_begin(&u, size, sha);
    assert(u.state == MCU_FW_ERROR && u.error == MCU_FW_ERR_BUSY && erases == 0);
    fwu_abort(&u);
    assert(erases == 0);

    // 7. too big / empty / no slots
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    fwu_begin(&u, SLOT_SIZE + 1, sha);
    assert(u.error == MCU_FW_ERR_SIZE);
    fwu_begin(&u, 0, sha);
    assert(u.error == MCU_FW_ERR_SIZE);
    fwu_init(&u, &ops, 0, 0, 0, 3, 0, 6, false);
    fwu_begin(&u, 100, sha);
    assert(u.error == MCU_FW_ERR_NO_SLOTS);

    // 8. duplicates and gaps do not move next_offset; END before all data is a sequence error
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    img = make_image(size, 1, 1, 0, 3, 1);
    f_sha(img, size, NULL, 0, sha);
    fwu_begin(&u, size, sha);
    fwu_data(&u, 0, img, MCU_FW_CHUNK);
    fwu_data(&u, 0, img, MCU_FW_CHUNK);          // duplicate
    fwu_data(&u, 5 * MCU_FW_CHUNK, img, 10);     // gap
    assert(u.state == MCU_FW_RECEIVING && u.received == MCU_FW_CHUNK);
    fwu_data(&u, MCU_FW_CHUNK, img + MCU_FW_CHUNK, MCU_FW_CHUNK + 1);  // too long a chunk
    assert(u.state == MCU_FW_ERROR && u.error == MCU_FW_ERR_SIZE);

    // 9. interrupted transfer then abort: slot invalid, idle
    fwu_begin(&u, size, sha);
    fwu_data(&u, 0, img, MCU_FW_CHUNK);
    fwu_abort(&u);
    assert(u.state == MCU_FW_IDLE);
    for (uint32_t i = 0; i < FWU_SECTOR; i++) assert(flash[SLOT_BASE + i] == 0xFF);
    // apply without a staged image
    assert(!fwu_apply(&u) && u.error == MCU_FW_ERR_SEQUENCE);
    free(img);

    // 10. flash failure while writing
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    img = make_image(size, 1, 1, 0, 3, 1);
    f_sha(img, size, NULL, 0, sha);
    fwu_begin(&u, size, sha);
    flash_fail = true;
    for (uint32_t off = 0; u.state == MCU_FW_RECEIVING && off < size; off = u.received)
        fwu_data(&u, off, img + off, size - off < MCU_FW_CHUNK ? size - off : MCU_FW_CHUNK);
    assert(u.state == MCU_FW_ERROR && u.error == MCU_FW_ERR_FLASH);
    free(img);

    // 11. image smaller than one sector
    reset_flash();
    fwu_init(&u, &ops, SLOT_BASE, SLOT_SIZE, 0, 3, 0, 6, false);
    img = make_image(1000, 1, 1, 0, 4, 0);
    transfer(img, 1000, NULL);
    assert(u.state == MCU_FW_STAGED && memcmp(flash + SLOT_BASE, img, 1000) == 0);
    free(img);

    printf("test_fw_update: all passed\n");
    return 0;
}
