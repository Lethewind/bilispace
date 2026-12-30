#pragma once

#include "arcdanmaku_abi.h"

#include <cstdint>

namespace arcdanmaku::route_b {

// Atlas layout: 1024x1024 RGBA8888 (4.0 MiB, preallocated once at create()).
// - Rows [0, 256):    600 stroked glyph LRU slots (60 cols x 10 rows of 17x25 cells, 16x24 glyph + 1px border).
// - Rows [256, 1024): 256 per-item text strip slots (8 cols x 32 rows of 128x24 cells).
inline constexpr int32_t kAtlasWidth = 1024;
inline constexpr int32_t kAtlasHeight = 1024;
inline constexpr int32_t kAtlasBytes = kAtlasWidth * kAtlasHeight * 4;

inline constexpr int32_t kGlyphW = 16;
inline constexpr int32_t kGlyphH = 24;
inline constexpr int32_t kGlyphCellW = 17; // 16 + 1px right border
inline constexpr int32_t kGlyphCellH = 25; // 24 + 1px bottom border
inline constexpr int32_t kGlyphCols = 60;  // 60 * 17 = 1020 <= 1024
inline constexpr int32_t kGlyphRows = 10;  // 10 * 25 = 250 <= 256
inline constexpr int32_t kGlyphCapacity = kGlyphCols * kGlyphRows; // 600
inline constexpr int32_t kGlyphHashSize = 1024; // power of 2 > 600

inline constexpr int32_t kItemSlotCapacity = 256; // 256-slot open-addressed table
inline constexpr int32_t kStripW = 128;
inline constexpr int32_t kStripH = 24;
inline constexpr int32_t kStripCols = 8;   // 8 * 128 = 1024
inline constexpr int32_t kStripRows = 32;  // 32 * 24 = 768 (256..1024)
inline constexpr int32_t kStripYOffset = 256;
inline constexpr int32_t kStripMaxGlyphs = 8; // 8 * 15px advance + 8px <= 128px

inline constexpr float kTauNearSec = 0.050f;     // <= 0.080 s
inline constexpr float kTauFarSec = 0.650f;      // >= 0.600 s
inline constexpr float kMaxSlewDps = 0.30f;      // <= 0.30 D/s
inline constexpr float kDefaultDtSec = 1.0f / 90.0f;

struct DiopterItemSlot {
    uint64_t id;
    uint64_t last_frame_seq;
    uint64_t strip_sig;
    float    v_item;
    uint16_t strip_px_w;
    uint8_t  occupied;
    uint8_t  reserved;
};

struct GlyphCacheEntry {
    uint32_t codepoint;
    uint16_t prev;
    uint16_t next;
    uint8_t  occupied;
    uint8_t  reserved[3];
};

struct GlyphHashBucket {
    uint32_t codepoint;
    uint16_t slot_idx;
    uint8_t  state; // 0 = empty, 1 = occupied, 2 = tombstone
    uint8_t  reserved;
};

} // namespace arcdanmaku::route_b

struct ArcRouteBContext {
    ArcScreenConfig cfg{};
    float dt_sec = arcdanmaku::route_b::kDefaultDtSec;

    // Derived screen geometry
    float s_eff = 1.0f;
    float w_scr = ARC_SCREEN_BASE_WIDTH_M;
    float h_scr = ARC_SCREEN_BASE_WIDTH_M / (16.0f / 9.0f);
    float alpha_rad = 14.0f * 3.14159265358979323846f / 180.0f;
    float r_scr = 9.50703f;
    float z_axis = -4.8f + 9.50703f;
    float d_scr = 4.8f;

    uint64_t frame_seq = 0;
    uint32_t active_items = 0;

    // Preallocated fixed mesh buffers (90.00 KiB verts + 30.00 KiB indices)
    ArcMeshVertex verts[ARC_ROUTE_B_MAX_VERTS]{};
    uint32_t indices[ARC_ROUTE_B_MAX_INDICES]{};

    // Preallocated sample export buffer
    ArcDanmakuGeomSample samples[ARC_MAX_DANMAKU]{};

    // Preallocated 256-slot open-addressed per-item diopter & strip table
    arcdanmaku::route_b::DiopterItemSlot item_slots[arcdanmaku::route_b::kItemSlotCapacity]{};

    // Preallocated O(1) LRU stroked glyph cache
    arcdanmaku::route_b::GlyphCacheEntry glyph_entries[arcdanmaku::route_b::kGlyphCapacity]{};
    arcdanmaku::route_b::GlyphHashBucket glyph_hash[arcdanmaku::route_b::kGlyphHashSize]{};
    uint16_t lru_head = 0xFFFFu;
    uint16_t lru_tail = 0xFFFFu;
    uint16_t glyph_used_count = 0;

    // Preallocated 1024x1024 RGBA8888 atlas buffer
    uint8_t atlas_rgba[arcdanmaku::route_b::kAtlasBytes]{};
};
