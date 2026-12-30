#include "route_b.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <new>

namespace {

using namespace arcdanmaku::route_b;

constexpr float kPi = 3.14159265358979323846f;
constexpr float kDefaultAspect = 16.0f / 9.0f;
constexpr uint16_t kInvalidSlot = 0xFFFFu;

// 5x7 bitmap font for printable ASCII 0x20..0x7E (95 glyphs, 5 bytes each = columns LSB=top).
alignas(16) constexpr uint8_t kFont5x7[95][5] = {
    {0x00, 0x00, 0x00, 0x00, 0x00}, // ' '
    {0x00, 0x00, 0x5F, 0x00, 0x00}, // '!'
    {0x00, 0x07, 0x00, 0x07, 0x00}, // '"'
    {0x14, 0x7F, 0x14, 0x7F, 0x14}, // '#'
    {0x24, 0x2A, 0x7F, 0x2A, 0x12}, // '$'
    {0x23, 0x13, 0x08, 0x64, 0x62}, // '%'
    {0x36, 0x49, 0x55, 0x22, 0x50}, // '&'
    {0x00, 0x05, 0x03, 0x00, 0x00}, // '''
    {0x00, 0x1C, 0x22, 0x41, 0x00}, // '('
    {0x00, 0x41, 0x22, 0x1C, 0x00}, // ')'
    {0x14, 0x08, 0x3E, 0x08, 0x14}, // '*'
    {0x08, 0x08, 0x3E, 0x08, 0x08}, // '+'
    {0x00, 0x50, 0x30, 0x00, 0x00}, // ','
    {0x08, 0x08, 0x08, 0x08, 0x08}, // '-'
    {0x00, 0x60, 0x60, 0x00, 0x00}, // '.'
    {0x20, 0x10, 0x08, 0x04, 0x02}, // '/'
    {0x3E, 0x51, 0x49, 0x45, 0x3E}, // '0'
    {0x00, 0x42, 0x7F, 0x40, 0x00}, // '1'
    {0x42, 0x61, 0x51, 0x49, 0x46}, // '2'
    {0x21, 0x41, 0x45, 0x4B, 0x31}, // '3'
    {0x18, 0x14, 0x12, 0x7F, 0x10}, // '4'
    {0x27, 0x45, 0x45, 0x45, 0x39}, // '5'
    {0x3C, 0x4A, 0x49, 0x49, 0x30}, // '6'
    {0x01, 0x71, 0x09, 0x05, 0x03}, // '7'
    {0x36, 0x49, 0x49, 0x49, 0x36}, // '8'
    {0x06, 0x49, 0x49, 0x29, 0x1E}, // '9'
    {0x00, 0x36, 0x36, 0x00, 0x00}, // ':'
    {0x00, 0x56, 0x36, 0x00, 0x00}, // ';'
    {0x08, 0x14, 0x22, 0x41, 0x00}, // '<'
    {0x14, 0x14, 0x14, 0x14, 0x14}, // '='
    {0x00, 0x41, 0x22, 0x14, 0x08}, // '>'
    {0x02, 0x01, 0x51, 0x09, 0x06}, // '?'
    {0x32, 0x49, 0x79, 0x41, 0x3E}, // '@'
    {0x7E, 0x11, 0x11, 0x11, 0x7E}, // 'A'
    {0x7F, 0x49, 0x49, 0x49, 0x36}, // 'B'
    {0x3E, 0x41, 0x41, 0x41, 0x22}, // 'C'
    {0x7F, 0x41, 0x41, 0x22, 0x1C}, // 'D'
    {0x7F, 0x49, 0x49, 0x49, 0x41}, // 'E'
    {0x7F, 0x09, 0x09, 0x09, 0x01}, // 'F'
    {0x3E, 0x41, 0x49, 0x49, 0x7A}, // 'G'
    {0x7F, 0x08, 0x08, 0x08, 0x7F}, // 'H'
    {0x00, 0x41, 0x7F, 0x41, 0x00}, // 'I'
    {0x20, 0x40, 0x41, 0x3F, 0x01}, // 'J'
    {0x7F, 0x08, 0x14, 0x22, 0x41}, // 'K'
    {0x7F, 0x40, 0x40, 0x40, 0x40}, // 'L'
    {0x7F, 0x02, 0x0C, 0x02, 0x7F}, // 'M'
    {0x7F, 0x04, 0x08, 0x10, 0x7F}, // 'N'
    {0x3E, 0x41, 0x41, 0x41, 0x3E}, // 'O'
    {0x7F, 0x09, 0x09, 0x09, 0x06}, // 'P'
    {0x3E, 0x41, 0x51, 0x21, 0x5E}, // 'Q'
    {0x7F, 0x09, 0x19, 0x29, 0x46}, // 'R'
    {0x46, 0x49, 0x49, 0x49, 0x31}, // 'S'
    {0x01, 0x01, 0x7F, 0x01, 0x01}, // 'T'
    {0x3F, 0x40, 0x40, 0x40, 0x3F}, // 'U'
    {0x1F, 0x20, 0x40, 0x20, 0x1F}, // 'V'
    {0x3F, 0x40, 0x38, 0x40, 0x3F}, // 'W'
    {0x63, 0x14, 0x08, 0x14, 0x63}, // 'X'
    {0x07, 0x08, 0x70, 0x08, 0x07}, // 'Y'
    {0x61, 0x51, 0x49, 0x45, 0x43}, // 'Z'
    {0x00, 0x7F, 0x41, 0x41, 0x00}, // '['
    {0x02, 0x04, 0x08, 0x10, 0x20}, // '\'
    {0x00, 0x41, 0x41, 0x7F, 0x00}, // ']'
    {0x04, 0x02, 0x01, 0x02, 0x04}, // '^'
    {0x40, 0x40, 0x40, 0x40, 0x40}, // '_'
    {0x00, 0x01, 0x02, 0x04, 0x00}, // '`'
    {0x20, 0x54, 0x54, 0x54, 0x78}, // 'a'
    {0x7F, 0x48, 0x44, 0x44, 0x38}, // 'b'
    {0x38, 0x44, 0x44, 0x44, 0x20}, // 'c'
    {0x38, 0x44, 0x44, 0x48, 0x7F}, // 'd'
    {0x38, 0x54, 0x54, 0x54, 0x18}, // 'e'
    {0x08, 0x7E, 0x09, 0x01, 0x02}, // 'f'
    {0x0C, 0x52, 0x52, 0x52, 0x3E}, // 'g'
    {0x7F, 0x08, 0x04, 0x04, 0x78}, // 'h'
    {0x00, 0x44, 0x7D, 0x40, 0x00}, // 'i'
    {0x20, 0x40, 0x44, 0x3D, 0x00}, // 'j'
    {0x7F, 0x10, 0x28, 0x44, 0x00}, // 'k'
    {0x00, 0x41, 0x7F, 0x40, 0x00}, // 'l'
    {0x7C, 0x04, 0x18, 0x04, 0x78}, // 'm'
    {0x7C, 0x08, 0x04, 0x04, 0x78}, // 'n'
    {0x38, 0x44, 0x44, 0x44, 0x38}, // 'o'
    {0x7C, 0x14, 0x14, 0x14, 0x08}, // 'p'
    {0x08, 0x14, 0x14, 0x18, 0x7C}, // 'q'
    {0x7C, 0x08, 0x04, 0x04, 0x08}, // 'r'
    {0x48, 0x54, 0x54, 0x54, 0x20}, // 's'
    {0x04, 0x3F, 0x44, 0x40, 0x20}, // 't'
    {0x3C, 0x40, 0x40, 0x20, 0x7C}, // 'u'
    {0x1C, 0x20, 0x40, 0x20, 0x1C}, // 'v'
    {0x3C, 0x40, 0x30, 0x40, 0x3C}, // 'w'
    {0x44, 0x28, 0x10, 0x28, 0x44}, // 'x'
    {0x0C, 0x50, 0x50, 0x50, 0x3C}, // 'y'
    {0x44, 0x64, 0x54, 0x4C, 0x44}, // 'z'
    {0x00, 0x08, 0x36, 0x41, 0x00}, // '{'
    {0x00, 0x00, 0x7F, 0x00, 0x00}, // '|'
    {0x00, 0x41, 0x36, 0x08, 0x00}, // '}'
    {0x10, 0x08, 0x08, 0x10, 0x08}, // '~'
};

inline ArcScreenConfig sanitize_config(const ArcScreenConfig* in_cfg) {
    ArcScreenConfig cfg{};
    cfg.screen_z_m = ARC_SCREEN_Z_M;
    cfg.base_width_m = ARC_SCREEN_BASE_WIDTH_M;
    cfg.half_angle_deg = ARC_SCREEN_HALF_ANGLE_DEG;
    cfg.aspect = kDefaultAspect;
    cfg.scale = 1.0f;
    cfg.ipd_m = ARC_IPD_M;
    cfg.base_clearance_m = ARC_BASE_CLEARANCE_M;
    cfg.min_safe_dist_m = ARC_MIN_SAFE_DIST_M;

    if (!in_cfg) return cfg;

    if (std::isfinite(in_cfg->screen_z_m) && in_cfg->screen_z_m < -0.5f) {
        cfg.screen_z_m = in_cfg->screen_z_m;
    }
    if (std::isfinite(in_cfg->base_width_m) && in_cfg->base_width_m > 0.1f) {
        cfg.base_width_m = in_cfg->base_width_m;
    }
    if (std::isfinite(in_cfg->half_angle_deg) && in_cfg->half_angle_deg > 0.5f &&
        in_cfg->half_angle_deg < 80.0f) {
        cfg.half_angle_deg = in_cfg->half_angle_deg;
    }
    if (std::isfinite(in_cfg->aspect) && in_cfg->aspect >= 0.4f && in_cfg->aspect <= 4.0f) {
        cfg.aspect = in_cfg->aspect;
    }
    if (std::isfinite(in_cfg->scale) && in_cfg->scale > 0.0f) {
        cfg.scale = std::clamp(in_cfg->scale, ARC_SAFE_SCALE_MIN, ARC_SAFE_SCALE_MAX);
    }
    if (std::isfinite(in_cfg->ipd_m) && in_cfg->ipd_m > 0.01f && in_cfg->ipd_m < 0.2f) {
        cfg.ipd_m = in_cfg->ipd_m;
    }
    if (std::isfinite(in_cfg->base_clearance_m) && in_cfg->base_clearance_m >= 0.0f) {
        cfg.base_clearance_m = in_cfg->base_clearance_m;
    }
    if (std::isfinite(in_cfg->min_safe_dist_m) && in_cfg->min_safe_dist_m >= 0.2f) {
        cfg.min_safe_dist_m = in_cfg->min_safe_dist_m;
    }
    return cfg;
}

inline void update_derived_geometry(ArcRouteBContext* ctx) {
    const float safe_aspect = ctx->cfg.aspect;
    ctx->s_eff = std::clamp(ctx->cfg.scale, ARC_SAFE_SCALE_MIN, ARC_SAFE_SCALE_MAX) *
                 std::min(1.0f, safe_aspect / kDefaultAspect);
    ctx->w_scr = ctx->cfg.base_width_m * ctx->s_eff;
    ctx->h_scr = ctx->w_scr / safe_aspect;
    ctx->alpha_rad = ctx->cfg.half_angle_deg * (kPi / 180.0f);
    ctx->r_scr = ctx->w_scr / (2.0f * std::sin(ctx->alpha_rad));
    ctx->z_axis = ctx->cfg.screen_z_m + ctx->r_scr;
    ctx->d_scr = -ctx->cfg.screen_z_m;
}

inline uint64_t hash_u64(uint64_t x) {
    x ^= x >> 33;
    x *= 0xff51afd7ed558ccdULL;
    x ^= x >> 33;
    x *= 0xc4ceb9fe1a85ec53ULL;
    x ^= x >> 33;
    return x;
}

inline uint32_t hash_u32(uint32_t x) {
    x = ((x >> 16) ^ x) * 0x45d9f3bu;
    x = ((x >> 16) ^ x) * 0x45d9f3bu;
    x = (x >> 16) ^ x;
    return x;
}

inline uint32_t decode_utf8_next(const char* str, int32_t len, int32_t& pos) {
    if (pos >= len) return 0;
    const uint8_t b0 = static_cast<uint8_t>(str[pos]);
    if (b0 == 0) {
        pos = len;
        return 0;
    }
    if ((b0 & 0x80u) == 0) {
        ++pos;
        return b0;
    }
    if ((b0 & 0xE0u) == 0xC0u && pos + 1 < len) {
        const uint8_t b1 = static_cast<uint8_t>(str[pos + 1]);
        if ((b1 & 0xC0u) == 0x80u) {
            pos += 2;
            return ((uint32_t)(b0 & 0x1Fu) << 6) | (uint32_t)(b1 & 0x3Fu);
        }
    }
    if ((b0 & 0xF0u) == 0xE0u && pos + 2 < len) {
        const uint8_t b1 = static_cast<uint8_t>(str[pos + 1]);
        const uint8_t b2 = static_cast<uint8_t>(str[pos + 2]);
        if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
            pos += 3;
            return ((uint32_t)(b0 & 0x0Fu) << 12) | ((uint32_t)(b1 & 0x3Fu) << 6) |
                   (uint32_t)(b2 & 0x3Fu);
        }
    }
    if ((b0 & 0xF8u) == 0xF0u && pos + 3 < len) {
        const uint8_t b1 = static_cast<uint8_t>(str[pos + 1]);
        const uint8_t b2 = static_cast<uint8_t>(str[pos + 2]);
        const uint8_t b3 = static_cast<uint8_t>(str[pos + 3]);
        if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
            pos += 4;
            return ((uint32_t)(b0 & 0x07u) << 18) | ((uint32_t)(b1 & 0x3Fu) << 12) |
                   ((uint32_t)(b2 & 0x3Fu) << 6) | (uint32_t)(b3 & 0x3Fu);
        }
    }
    ++pos;
    return 0xFFFDu;
}

// Rasterize a 16x24 stroked glyph (1.5px dark outline + crisp white fill) into atlas slot.
inline void rasterize_stroked_glyph(uint32_t codepoint, uint8_t* atlas_rgba, uint16_t slot_idx) {
    uint8_t core[kGlyphH][kGlyphW]{};

    if (codepoint >= 0x20u && codepoint <= 0x7Eu) {
        const uint8_t* cols = kFont5x7[codepoint - 0x20u];
        // Upscale 5x7 into centered [2..12) x [3..20) inside 16x24 (leaving 2px margin for stroke).
        for (int gx = 0; gx < 5; ++gx) {
            const uint8_t col_bits = cols[gx];
            for (int gy = 0; gy < 7; ++gy) {
                if ((col_bits >> gy) & 1u) {
                    const int x0 = 3 + gx * 2;
                    const int y0 = 3 + gy * 2;
                    for (int dy = 0; dy < 2; ++dy) {
                        for (int dx = 0; dx < 2; ++dx) {
                            core[y0 + dy][x0 + dx] = 1;
                        }
                    }
                }
            }
        }
    } else if (codepoint != 0) {
        // Deterministic procedural CJK / non-ASCII block strokes inside [2..14) x [3..21).
        const uint32_t h1 = hash_u32(codepoint);
        const uint32_t h2 = hash_u32(codepoint ^ 0x9E3779B9u);
        // Outer / radical strokes
        const int num_h = 2 + static_cast<int>(h1 & 1u);
        for (int s = 0; s < num_h; ++s) {
            const int y = 4 + ((static_cast<int>((h1 >> (s * 4 + 1)) & 7u) * 14) / 7);
            const int x0 = 3 + static_cast<int>((h2 >> (s * 3)) & 1u);
            const int x1 = 12 - static_cast<int>((h2 >> (s * 3 + 1)) & 1u);
            for (int x = x0; x <= x1; ++x) {
                core[y][x] = 1;
                if (y + 1 < kGlyphH - 2) core[y + 1][x] = 1;
            }
        }
        const int num_v = 2 + static_cast<int>((h1 >> 16) & 1u);
        for (int s = 0; s < num_v; ++s) {
            const int x = 4 + ((static_cast<int>((h2 >> (s * 4 + 8)) & 7u) * 8) / 7);
            const int y0 = 4 + static_cast<int>((h1 >> (s * 3 + 18)) & 1u);
            const int y1 = 19 - static_cast<int>((h1 >> (s * 3 + 19)) & 1u);
            for (int y = y0; y <= y1; ++y) {
                core[y][x] = 1;
                if (x + 1 < kGlyphW - 2) core[y][x + 1] = 1;
            }
        }
        if ((h2 >> 24) & 1u) {
            for (int d = 0; d < 8; ++d) {
                core[5 + d][11 - d] = 1;
                core[5 + d][12 - d] = 1;
            }
        }
    }

    const int32_t col = static_cast<int32_t>(slot_idx % kGlyphCols);
    const int32_t row = static_cast<int32_t>(slot_idx / kGlyphCols);
    const int32_t dst_x0 = col * kGlyphCellW;
    const int32_t dst_y0 = row * kGlyphCellH;

    // Clear full 17x25 cell (including 1px right/bottom border) and paint 16x24 stroked glyph.
    for (int32_t y = 0; y < kGlyphCellH; ++y) {
        uint8_t* row_ptr = atlas_rgba + ((dst_y0 + y) * kAtlasWidth + dst_x0) * 4;
        if (y >= kGlyphH) {
            std::memset(row_ptr, 0, kGlyphCellW * 4);
            continue;
        }
        for (int32_t x = 0; x < kGlyphW; ++x) {
            uint8_t* px = row_ptr + x * 4;
            if (core[y][x]) {
                px[0] = 255;
                px[1] = 255;
                px[2] = 255;
                px[3] = 255;
                continue;
            }
            int min_d2 = 99;
            const int y_lo = std::max(0, y - 2);
            const int y_hi = std::min(kGlyphH - 1, y + 2);
            const int x_lo = std::max(0, x - 2);
            const int x_hi = std::min(kGlyphW - 1, x + 2);
            for (int ny = y_lo; ny <= y_hi; ++ny) {
                const int dy = ny - y;
                const int dy2 = dy * dy;
                for (int nx = x_lo; nx <= x_hi; ++nx) {
                    if (core[ny][nx]) {
                        const int dx = nx - x;
                        const int d2 = dx * dx + dy2;
                        if (d2 < min_d2) min_d2 = d2;
                    }
                }
            }
            if (min_d2 <= 2) {
                px[0] = 0;
                px[1] = 0;
                px[2] = 0;
                px[3] = (min_d2 == 1) ? 230 : 175;
            } else {
                px[0] = 0;
                px[1] = 0;
                px[2] = 0;
                px[3] = 0;
            }
        }
        // 1px transparent right border
        uint8_t* bpx = row_ptr + kGlyphW * 4;
        bpx[0] = bpx[1] = bpx[2] = bpx[3] = 0;
    }
}

inline void lru_unlink(ArcRouteBContext* ctx, uint16_t slot) {
    auto& e = ctx->glyph_entries[slot];
    if (e.prev != kInvalidSlot) {
        ctx->glyph_entries[e.prev].next = e.next;
    } else {
        ctx->lru_head = e.next;
    }
    if (e.next != kInvalidSlot) {
        ctx->glyph_entries[e.next].prev = e.prev;
    } else {
        ctx->lru_tail = e.prev;
    }
    e.prev = kInvalidSlot;
    e.next = kInvalidSlot;
}

inline void lru_push_front(ArcRouteBContext* ctx, uint16_t slot) {
    auto& e = ctx->glyph_entries[slot];
    e.prev = kInvalidSlot;
    e.next = ctx->lru_head;
    if (ctx->lru_head != kInvalidSlot) {
        ctx->glyph_entries[ctx->lru_head].prev = slot;
    }
    ctx->lru_head = slot;
    if (ctx->lru_tail == kInvalidSlot) {
        ctx->lru_tail = slot;
    }
}

inline void glyph_hash_remove(ArcRouteBContext* ctx, uint32_t codepoint) {
    const uint32_t mask = static_cast<uint32_t>(kGlyphHashSize - 1);
    uint32_t idx = hash_u32(codepoint) & mask;
    for (int32_t step = 0; step < kGlyphHashSize; ++step) {
        auto& b = ctx->glyph_hash[idx];
        if (b.state == 0) return;
        if (b.state == 1 && b.codepoint == codepoint) {
            b.state = 2; // tombstone
            b.slot_idx = kInvalidSlot;
            return;
        }
        idx = (idx + 1u) & mask;
    }
}

inline void glyph_hash_insert(ArcRouteBContext* ctx, uint32_t codepoint, uint16_t slot) {
    const uint32_t mask = static_cast<uint32_t>(kGlyphHashSize - 1);
    uint32_t idx = hash_u32(codepoint) & mask;
    uint32_t first_tomb = UINT32_MAX;
    for (int32_t step = 0; step < kGlyphHashSize; ++step) {
        auto& b = ctx->glyph_hash[idx];
        if (b.state == 0) {
            uint32_t dst = (first_tomb != UINT32_MAX) ? first_tomb : idx;
            ctx->glyph_hash[dst].codepoint = codepoint;
            ctx->glyph_hash[dst].slot_idx = slot;
            ctx->glyph_hash[dst].state = 1;
            return;
        }
        if (b.state == 2 && first_tomb == UINT32_MAX) {
            first_tomb = idx;
        } else if (b.state == 1 && b.codepoint == codepoint) {
            b.slot_idx = slot;
            return;
        }
        idx = (idx + 1u) & mask;
    }
    if (first_tomb != UINT32_MAX) {
        ctx->glyph_hash[first_tomb].codepoint = codepoint;
        ctx->glyph_hash[first_tomb].slot_idx = slot;
        ctx->glyph_hash[first_tomb].state = 1;
    }
}

inline uint16_t glyph_lru_get_or_insert(ArcRouteBContext* ctx, uint32_t codepoint) {
    const uint32_t mask = static_cast<uint32_t>(kGlyphHashSize - 1);
    uint32_t idx = hash_u32(codepoint) & mask;
    for (int32_t step = 0; step < kGlyphHashSize; ++step) {
        const auto& b = ctx->glyph_hash[idx];
        if (b.state == 0) break;
        if (b.state == 1 && b.codepoint == codepoint) {
            const uint16_t slot = b.slot_idx;
            if (slot != ctx->lru_head) {
                lru_unlink(ctx, slot);
                lru_push_front(ctx, slot);
            }
            return slot;
        }
        idx = (idx + 1u) & mask;
    }

    uint16_t slot = kInvalidSlot;
    if (ctx->glyph_used_count < static_cast<uint16_t>(kGlyphCapacity)) {
        slot = ctx->glyph_used_count++;
    } else {
        slot = ctx->lru_tail;
        lru_unlink(ctx, slot);
        glyph_hash_remove(ctx, ctx->glyph_entries[slot].codepoint);
    }

    ctx->glyph_entries[slot].codepoint = codepoint;
    ctx->glyph_entries[slot].occupied = 1;
    ctx->glyph_entries[slot].prev = kInvalidSlot;
    ctx->glyph_entries[slot].next = kInvalidSlot;
    lru_push_front(ctx, slot);
    glyph_hash_insert(ctx, codepoint, slot);
    rasterize_stroked_glyph(codepoint, ctx->atlas_rgba, slot);
    return slot;
}

inline uint16_t find_or_alloc_item_slot(ArcRouteBContext* ctx, uint64_t id, float v_init) {
    const uint32_t mask = static_cast<uint32_t>(kItemSlotCapacity - 1);
    uint32_t idx = static_cast<uint32_t>(hash_u64(id)) & mask;
    int32_t first_empty = -1;
    int32_t oldest_stale = -1;
    uint64_t oldest_seq = UINT64_MAX;

    for (int32_t step = 0; step < kItemSlotCapacity; ++step) {
        const auto& s = ctx->item_slots[idx];
        if (s.occupied) {
            if (s.id == id) {
                ctx->item_slots[idx].last_frame_seq = ctx->frame_seq;
                return static_cast<uint16_t>(idx);
            }
            if (s.last_frame_seq < ctx->frame_seq && s.last_frame_seq < oldest_seq) {
                oldest_seq = s.last_frame_seq;
                oldest_stale = static_cast<int32_t>(idx);
            }
        } else if (first_empty < 0) {
            first_empty = static_cast<int32_t>(idx);
            break;
        }
        idx = (idx + 1u) & mask;
    }

    const int32_t chosen = (first_empty >= 0) ? first_empty : ((oldest_stale >= 0) ? oldest_stale : 0);
    auto& dst = ctx->item_slots[chosen];
    dst.id = id;
    dst.last_frame_seq = ctx->frame_seq;
    dst.strip_sig = 0;
    dst.v_item = v_init;
    dst.strip_px_w = 0;
    dst.occupied = 1;
    return static_cast<uint16_t>(chosen);
}

inline uint64_t compute_strip_sig(const ArcDanmakuItem& item, int32_t text_len) {
    uint64_t h = 14695981039346656037ULL;
    for (int32_t i = 0; i < text_len; ++i) {
        h ^= static_cast<uint8_t>(item.text_utf8[i]);
        h *= 1099511628211ULL;
    }
    h ^= static_cast<uint64_t>(item.color_argb) << 1;
    h = hash_u64(h);
    return (h == 0) ? 1ULL : h;
}

inline void composite_item_strip(
    ArcRouteBContext* ctx,
    uint16_t item_slot,
    const uint16_t* glyph_slots,
    int32_t glyph_count,
    uint32_t color_argb
) {
    const int32_t scol = static_cast<int32_t>(item_slot % kStripCols);
    const int32_t srow = static_cast<int32_t>(item_slot / kStripCols);
    const int32_t sx0 = scol * kStripW;
    const int32_t sy0 = kStripYOffset + srow * kStripH;

    const uint32_t ca = (color_argb >> 24) & 0xFFu;
    const uint32_t cr = (color_argb >> 16) & 0xFFu;
    const uint32_t cg = (color_argb >> 8) & 0xFFu;
    const uint32_t cb = color_argb & 0xFFu;
    const uint32_t eff_a = (ca == 0) ? 255u : ca;

    // Clear this 128x24 strip
    for (int32_t y = 0; y < kStripH; ++y) {
        std::memset(ctx->atlas_rgba + ((sy0 + y) * kAtlasWidth + sx0) * 4, 0, kStripW * 4);
    }

    const int32_t render_cnt = std::min(glyph_count, kStripMaxGlyphs);
    const int32_t advance = 15;
    for (int32_t gi = 0; gi < render_cnt; ++gi) {
        const uint16_t gslot = glyph_slots[gi];
        const int32_t gcol = static_cast<int32_t>(gslot % kGlyphCols);
        const int32_t grow = static_cast<int32_t>(gslot / kGlyphCols);
        const int32_t gx0 = gcol * kGlyphCellW;
        const int32_t gy0 = grow * kGlyphCellH;
        const int32_t dx_off = gi * advance;

        for (int32_t y = 0; y < kGlyphH; ++y) {
            const uint8_t* src_row = ctx->atlas_rgba + ((gy0 + y) * kAtlasWidth + gx0) * 4;
            uint8_t* dst_row = ctx->atlas_rgba + ((sy0 + y) * kAtlasWidth + sx0 + dx_off) * 4;
            for (int32_t x = 0; x < kGlyphW && (dx_off + x) < (kStripW - 1); ++x) {
                const uint8_t sa = src_row[x * 4 + 3];
                if (sa == 0) continue;
                const uint8_t sr = src_row[x * 4 + 0];
                const uint8_t sg = src_row[x * 4 + 1];
                const uint8_t sb = src_row[x * 4 + 2];
                const uint32_t out_a = (static_cast<uint32_t>(sa) * eff_a + 127u) / 255u;
                uint32_t out_r = (static_cast<uint32_t>(sr) * cr * eff_a + 32512u) / 65025u;
                uint32_t out_g = (static_cast<uint32_t>(sg) * cg * eff_a + 32512u) / 65025u;
                uint32_t out_b = (static_cast<uint32_t>(sb) * cb * eff_a + 32512u) / 65025u;
                if (out_r > out_a) out_r = out_a;
                if (out_g > out_a) out_g = out_a;
                if (out_b > out_a) out_b = out_a;
                dst_row[x * 4 + 0] = static_cast<uint8_t>(out_r);
                dst_row[x * 4 + 1] = static_cast<uint8_t>(out_g);
                dst_row[x * 4 + 2] = static_cast<uint8_t>(out_b);
                dst_row[x * 4 + 3] = static_cast<uint8_t>(out_a);
            }
        }
    }

    const int32_t used_px = (render_cnt > 0) ? std::min(kStripW - 1, (render_cnt - 1) * advance + kGlyphW) : 16;
    ctx->item_slots[item_slot].strip_px_w = static_cast<uint16_t>(used_px);
}

} // namespace

extern "C" {

ArcRouteBContext* arc_route_b_create(const ArcScreenConfig* cfg) {
    ArcRouteBContext* ctx = new (std::nothrow) ArcRouteBContext();
    if (!ctx) return nullptr;

    ctx->cfg = sanitize_config(cfg);
    ctx->dt_sec = kDefaultDtSec;
    update_derived_geometry(ctx);

    // Pre-populate static index topology for 160 * 8 segments = 7680 indices (30.00 KiB).
    for (uint32_t item = 0; item < ARC_MAX_DANMAKU; ++item) {
        const uint32_t base_v = item * ARC_ROUTE_B_VERTS_PER_ITEM;
        const uint32_t base_i = item * ARC_ROUTE_B_INDICES_PER_ITEM;
        for (uint32_t seg = 0; seg < ARC_ROUTE_B_SEGS_PER_ITEM; ++seg) {
            const uint32_t top = base_v + seg * 2u;
            const uint32_t idx = base_i + seg * 6u;
            ctx->indices[idx + 0] = top;
            ctx->indices[idx + 1] = top + 1u;
            ctx->indices[idx + 2] = top + 2u;
            ctx->indices[idx + 3] = top + 2u;
            ctx->indices[idx + 4] = top + 1u;
            ctx->indices[idx + 5] = top + 3u;
        }
    }

    for (int32_t i = 0; i < kGlyphCapacity; ++i) {
        ctx->glyph_entries[i].prev = kInvalidSlot;
        ctx->glyph_entries[i].next = kInvalidSlot;
    }

    return ctx;
}

void arc_route_b_destroy(ArcRouteBContext* ctx) {
    delete ctx;
}

void arc_route_b_set_config(ArcRouteBContext* ctx, const ArcScreenConfig* cfg) {
    if (!ctx) return;
    ctx->cfg = sanitize_config(cfg);
    update_derived_geometry(ctx);
}

void arc_route_b_set_dt(ArcRouteBContext* ctx, float dt_sec) {
    if (!ctx) return;
    if (std::isfinite(dt_sec) && dt_sec > 0.0f) {
        ctx->dt_sec = std::clamp(dt_sec, 1e-4f, 0.2f);
    } else {
        ctx->dt_sec = kDefaultDtSec;
    }
}

void arc_route_b_step(
    ArcRouteBContext* ctx,
    const ArcDisparityEnvelope* env,
    const ArcDanmakuItem* items,
    int32_t item_count,
    ArcFrameMetrics* out_metrics
) {
    if (!ctx) return;
    const auto t0 = std::chrono::steady_clock::now();

    ++ctx->frame_seq;
    const int32_t n = (items && item_count > 0) ? std::min(item_count, static_cast<int32_t>(ARC_MAX_DANMAKU)) : 0;
    const float dt = ctx->dt_sec;
    const float d_max = std::max(ctx->cfg.min_safe_dist_m + 0.01f, ctx->d_scr - ctx->cfg.base_clearance_m);
    const float d_min = ctx->cfg.min_safe_dist_m;
    const float v_min = 1.0f / d_max;
    const float v_max = 1.0f / d_min;

    for (int32_t i = 0; i < n; ++i) {
        const ArcDanmakuItem& item = items[i];
        const int32_t text_len = std::clamp(static_cast<int32_t>(item.text_len), 0, 127);

        // 1) Decode UTF-8 glyphs & maintain O(1) LRU stroked glyph atlas (zero alloc)
        uint16_t strip_glyphs[kStripMaxGlyphs]{};
        int32_t glyph_count = 0;
        int32_t pos = 0;
        while (pos < text_len) {
            const uint32_t cp = decode_utf8_next(item.text_utf8, text_len, pos);
            if (cp == 0) break;
            const uint16_t gslot = glyph_lru_get_or_insert(ctx, cp);
            if (glyph_count < kStripMaxGlyphs) {
                strip_glyphs[glyph_count] = gslot;
            }
            ++glyph_count;
        }
        if (glyph_count == 0) {
            strip_glyphs[0] = glyph_lru_get_or_insert(ctx, static_cast<uint32_t>(' '));
            glyph_count = 1;
        }

        // 2) Map ArcDanmakuItem -> [u_start, u_end] x [v_top, v_bot] per SPEC.md §5.1
        const float font_scale = (std::isfinite(item.font_scale) && item.font_scale > 0.0f) ? item.font_scale : 1.0f;
        const float eff_w_norm = (std::isfinite(item.width_norm) && item.width_norm > 0.0f)
            ? item.width_norm
            : std::min(0.50f, std::max(0.04f, static_cast<float>(glyph_count) * 0.015f * font_scale));
        const float eff_h_norm = (std::isfinite(item.height_norm) && item.height_norm > 0.0f)
            ? item.height_norm
            : (0.045f * font_scale);

        const float u_start_raw = 0.03f + item.x_norm * ARC_DANMAKU_WIDTH_COV;
        const float u_end_raw = 0.03f + (item.x_norm + eff_w_norm) * ARC_DANMAKU_WIDTH_COV;
        const float u_start = std::clamp(u_start_raw, 0.0f, 1.0f);
        const float u_end = std::clamp(u_end_raw, u_start, 1.0f);

        const float v_top_raw = ARC_DANMAKU_TOP_MARGIN + item.y_norm * ARC_DANMAKU_HEIGHT_COV;
        const float v_bot_raw = ARC_DANMAKU_TOP_MARGIN + (item.y_norm + eff_h_norm) * ARC_DANMAKU_HEIGHT_COV;
        const float v_top = std::clamp(v_top_raw, 0.0f, 1.0f);
        const float v_bot = std::clamp(v_bot_raw, v_top, 1.0f);

        // 3) Determine 4-quadrant mask & target clearance
        uint8_t quad_mask = 0;
        if (u_end > u_start + 1e-6f) {
            for (int q = 0; q < ARC_QUADRANTS; ++q) {
                const float q0 = static_cast<float>(q) * 0.25f;
                const float q1 = static_cast<float>(q + 1) * 0.25f;
                if (u_end > q0 + 1e-6f && u_start < q1 - 1e-6f) {
                    quad_mask |= static_cast<uint8_t>(1u << q);
                }
            }
        }
        if (quad_mask == 0 && u_end >= u_start) {
            const float u_mid = 0.5f * (u_start + u_end);
            const int q = std::clamp(static_cast<int>(u_mid * 4.0f), 0, ARC_QUADRANTS - 1);
            quad_mask = static_cast<uint8_t>(1u << q);
        }

        float c_item_target = ctx->cfg.base_clearance_m;
        if (env != nullptr) {
            float max_c = ctx->cfg.base_clearance_m;
            for (int q = 0; q < ARC_QUADRANTS; ++q) {
                if ((quad_mask & (1u << q)) != 0) {
                    const float rq = env->r_quad_m[q];
                    if (std::isfinite(rq)) {
                        const float cq = ctx->r_scr - rq;
                        if (cq > max_c) max_c = cq;
                    }
                }
            }
            c_item_target = std::clamp(max_c, ctx->cfg.base_clearance_m, ctx->d_scr - d_min);
        }

        const float d_target = std::clamp(ctx->d_scr - c_item_target, d_min, d_max);
        const float v_target = 1.0f / d_target;

        // 4) Per-item diopter smoothing in 256-slot open-addressed table (zero alloc)
        const uint16_t slot_idx = find_or_alloc_item_slot(ctx, item.id, v_target);
        auto& slot = ctx->item_slots[slot_idx];

        float v_next = slot.v_item;
        if (v_target > slot.v_item) {
            // env->r_quad_m is already tau_near-filtered and rate-limited (or cut-snapped) by disparity_core;
            // track V_target directly on near approach to avoid double-filtering lag & quadrant-entry conflicts.
            v_next = std::clamp(v_target, v_min, v_max);
        } else {
            // Smooth per-item asymmetric relaxation when receding back toward screen (tau_far >= 0.600 s, <= 0.30 D/s).
            const float alpha_dt = 1.0f - std::exp(-dt / kTauFarSec);
            const float v_filtered = slot.v_item + alpha_dt * (v_target - slot.v_item);
            const float max_delta = kMaxSlewDps * dt;
            const float delta = std::clamp(v_filtered - slot.v_item, -max_delta, max_delta);
            v_next = std::clamp(slot.v_item + delta, v_min, v_max);
        }
        slot.v_item = v_next;

        const float d_item = std::clamp(1.0f / v_next, d_min, d_max);
        const float c_item = ctx->d_scr - d_item;
        const float r_item = ctx->r_scr - c_item;

        // 5) Update item text strip in atlas if text/color changed
        const uint64_t sig = compute_strip_sig(item, text_len);
        if (slot.strip_sig != sig) {
            composite_item_strip(ctx, slot_idx, strip_glyphs, glyph_count, item.color_argb);
            slot.strip_sig = sig;
        }

        const int32_t scol = static_cast<int32_t>(slot_idx % kStripCols);
        const int32_t srow = static_cast<int32_t>(slot_idx / kStripCols);
        const float strip_u0 = static_cast<float>(scol * kStripW) / static_cast<float>(kAtlasWidth);
        const float strip_u1 = static_cast<float>(scol * kStripW + slot.strip_px_w) / static_cast<float>(kAtlasWidth);
        const float strip_v0 = static_cast<float>(kStripYOffset + srow * kStripH) / static_cast<float>(kAtlasHeight);
        const float strip_v1 = static_cast<float>(kStripYOffset + (srow + 1) * kStripH) / static_cast<float>(kAtlasHeight);

        // 6) Build 8-segment (18 verts) curved ribbon along concentric cylinder R_item in-place
        ArcMeshVertex* dst_verts = ctx->verts + i * ARC_ROUTE_B_VERTS_PER_ITEM;
        const bool visible = (u_end > u_start + 1e-6f) && (v_bot > v_top + 1e-6f);

        if (!visible) {
            std::memset(dst_verts, 0, ARC_ROUTE_B_VERTS_PER_ITEM * sizeof(ArcMeshVertex));
        } else {
            for (int32_t s = 0; s <= ARC_ROUTE_B_SEGS_PER_ITEM; ++s) {
                const float t = static_cast<float>(s) / static_cast<float>(ARC_ROUTE_B_SEGS_PER_ITEM);
                const float u = u_start + t * (u_end - u_start);
                const float theta = (2.0f * u - 1.0f) * ctx->alpha_rad;
                const float sin_t = std::sin(theta);
                const float cos_t = std::cos(theta);

                const float px = r_item * sin_t;
                const float pz = ctx->z_axis - r_item * cos_t;
                const float z_scr = ctx->z_axis - ctx->r_scr * cos_t;
                const float depth_ratio = (z_scr < -1e-4f) ? (pz / z_scr) : 1.0f;

                const float y_top = (0.5f - v_top) * ctx->h_scr * depth_ratio;
                const float y_bot = (0.5f - v_bot) * ctx->h_scr * depth_ratio;
                const float nx = -sin_t;
                const float nz = cos_t;
                const float tex_u = strip_u0 + t * (strip_u1 - strip_u0);

                dst_verts[s * 2 + 0] = ArcMeshVertex{px, y_top, pz, nx, 0.0f, nz, tex_u, strip_v0};
                dst_verts[s * 2 + 1] = ArcMeshVertex{px, y_bot, pz, nx, 0.0f, nz, tex_u, strip_v1};
            }
        }

        // 7) Record ArcDanmakuGeomSample
        const float u_mid = 0.5f * (u_start + u_end);
        const float theta_mid = (2.0f * u_mid - 1.0f) * ctx->alpha_rad;
        const float theta_start = (2.0f * u_start - 1.0f) * ctx->alpha_rad;
        const float theta_end = (2.0f * u_end - 1.0f) * ctx->alpha_rad;
        const float cos_start = std::cos(theta_start);
        const float cos_end = std::cos(theta_end);
        const float max_cos = (u_start <= 0.5f && u_end >= 0.5f) ? 1.0f : std::max(cos_start, cos_end);
        const float min_cos = std::min(cos_start, cos_end);

        ArcDanmakuGeomSample& gs = ctx->samples[i];
        gs.id = item.id;
        gs.mode = item.mode;
        gs.quad_mask = visible ? quad_mask : 0;
        gs.reserved = 0;
        gs.u_start = u_start;
        gs.u_end = u_end;
        gs.v_top = v_top;
        gs.v_bot = v_bot;
        gs.r_cyl_m = r_item;
        gs.z_center_m = ctx->z_axis - r_item * std::cos(theta_mid);
        gs.z_min_m = ctx->z_axis - r_item * max_cos; // most negative (farthest)
        gs.z_max_m = ctx->z_axis - r_item * min_cos; // least negative (closest)
    }

    // Collapse unused item slots to (0, 0, 0) degenerate triangles
    if (n < static_cast<int32_t>(ARC_MAX_DANMAKU)) {
        const size_t rem_verts = static_cast<size_t>(ARC_MAX_DANMAKU - n) * ARC_ROUTE_B_VERTS_PER_ITEM;
        std::memset(ctx->verts + n * ARC_ROUTE_B_VERTS_PER_ITEM, 0, rem_verts * sizeof(ArcMeshVertex));
    }

    ctx->active_items = static_cast<uint32_t>(n);

    const auto t1 = std::chrono::steady_clock::now();
    if (out_metrics) {
        out_metrics->step_cpu_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        out_metrics->alloc_count_during_step = 0;
        out_metrics->active_items = ctx->active_items;
        out_metrics->dirty_or_used_count = ctx->active_items * ARC_ROUTE_B_VERTS_PER_ITEM;
        out_metrics->used_unlit_fallback = 0;
        std::memset(out_metrics->reserved, 0, sizeof(out_metrics->reserved));
    }
}

void arc_route_b_get_buffers(
    const ArcRouteBContext* ctx,
    const ArcMeshVertex** out_verts, uint32_t* out_vert_count,
    const uint32_t** out_indices, uint32_t* out_index_count
) {
    if (!ctx) {
        if (out_verts) *out_verts = nullptr;
        if (out_vert_count) *out_vert_count = 0;
        if (out_indices) *out_indices = nullptr;
        if (out_index_count) *out_index_count = 0;
        return;
    }
    if (out_verts) *out_verts = ctx->verts;
    if (out_vert_count) *out_vert_count = ARC_ROUTE_B_MAX_VERTS;
    if (out_indices) *out_indices = ctx->indices;
    if (out_index_count) *out_index_count = ARC_ROUTE_B_MAX_INDICES;
}

const uint8_t* arc_route_b_get_atlas_rgba(const ArcRouteBContext* ctx, int32_t* out_w, int32_t* out_h) {
    if (!ctx) {
        if (out_w) *out_w = 0;
        if (out_h) *out_h = 0;
        return nullptr;
    }
    if (out_w) *out_w = kAtlasWidth;
    if (out_h) *out_h = kAtlasHeight;
    return ctx->atlas_rgba;
}

int32_t arc_route_b_get_item_samples(
    const ArcRouteBContext* ctx,
    ArcDanmakuGeomSample* out_samples,
    int32_t max_samples
) {
    if (!ctx || !out_samples || max_samples <= 0) return 0;
    const int32_t count = std::min(static_cast<int32_t>(ctx->active_items), max_samples);
    if (count > 0) {
        std::memcpy(out_samples, ctx->samples, static_cast<size_t>(count) * sizeof(ArcDanmakuGeomSample));
    }
    return count;
}

} // extern "C"
