#pragma once

#include "arcdanmaku_abi.h"
#include "glyph_atlas.hpp"

#include <cstdint>

struct ArcRouteAContext {
    ArcScreenConfig cfg{};
    int32_t tex_w = 1920;
    int32_t tex_h = 880;
    uint8_t use_unlit_fallback = 0;

    uint8_t* rgba_buf = nullptr;
    size_t rgba_bytes = 0;

    arcdanmaku::GlyphAtlas atlas{};

    ArcMeshVertex mesh_verts[ARC_ROUTE_A_VERTS]{};
    uint32_t mesh_indices[ARC_ROUTE_A_INDICES]{};

    ArcDanmakuGeomSample samples[ARC_MAX_DANMAKU]{};
    int32_t sample_count = 0;

    float r_dm_current = 0.0f;
    float z_center_current = 0.0f;

    struct Rect {
        int32_t x0 = 0;
        int32_t y0 = 0;
        int32_t x1 = 0;
        int32_t y1 = 0;

        bool empty() const noexcept { return x0 >= x1 || y0 >= y1; }
        bool operator!=(const Rect& o) const noexcept {
            return x0 != o.x0 || y0 != o.y0 || x1 != o.x1 || y1 != o.y1;
        }
        bool intersects(const Rect& o) const noexcept {
            if (empty() || o.empty()) return false;
            return x0 < o.x1 && x1 > o.x0 && y0 < o.y1 && y1 > o.y0;
        }
    };

    Rect prev_track_rect[32]{};
    uint64_t prev_track_hash[32]{};
};
