#include "route_a.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kDefaultAspect = 16.0f / 9.0f;
constexpr uint64_t kFnvOffset = 14695981039346656037ULL;

inline ArcScreenConfig sanitize_config(const ArcScreenConfig* cfg) noexcept {
    ArcScreenConfig out{};
    if (cfg) {
        out = *cfg;
    } else {
        out.screen_z_m = ARC_SCREEN_Z_M;
        out.base_width_m = ARC_SCREEN_BASE_WIDTH_M;
        out.half_angle_deg = ARC_SCREEN_HALF_ANGLE_DEG;
        out.aspect = kDefaultAspect;
        out.scale = 1.0f;
        out.ipd_m = ARC_IPD_M;
        out.base_clearance_m = ARC_BASE_CLEARANCE_M;
        out.min_safe_dist_m = ARC_MIN_SAFE_DIST_M;
    }
    if (!std::isfinite(out.screen_z_m) || out.screen_z_m >= -0.5f) out.screen_z_m = ARC_SCREEN_Z_M;
    if (!std::isfinite(out.base_width_m) || out.base_width_m <= 0.1f) out.base_width_m = ARC_SCREEN_BASE_WIDTH_M;
    if (!std::isfinite(out.half_angle_deg) || out.half_angle_deg <= 0.1f || out.half_angle_deg >= 85.0f) {
        out.half_angle_deg = ARC_SCREEN_HALF_ANGLE_DEG;
    }
    if (!std::isfinite(out.aspect) || out.aspect <= 0.1f) out.aspect = kDefaultAspect;
    if (!std::isfinite(out.scale)) out.scale = 1.0f;
    out.scale = std::clamp(out.scale, ARC_SAFE_SCALE_MIN, ARC_SAFE_SCALE_MAX);
    if (!std::isfinite(out.ipd_m) || out.ipd_m <= 0.01f) out.ipd_m = ARC_IPD_M;
    if (!std::isfinite(out.base_clearance_m) || out.base_clearance_m < 0.0f) out.base_clearance_m = ARC_BASE_CLEARANCE_M;
    if (!std::isfinite(out.min_safe_dist_m) || out.min_safe_dist_m <= 0.2f) out.min_safe_dist_m = ARC_MIN_SAFE_DIST_M;
    return out;
}

inline void compute_screen_params(
    const ArcScreenConfig& cfg,
    float& out_w_scr,
    float& out_h_scr,
    float& out_alpha,
    float& out_r_scr,
    float& out_z_axis
) noexcept {
    const float s_eff = cfg.scale * std::min(1.0f, cfg.aspect / kDefaultAspect);
    out_w_scr = cfg.base_width_m * s_eff;
    out_h_scr = out_w_scr / cfg.aspect;
    out_alpha = cfg.half_angle_deg * (kPi / 180.0f);
    out_r_scr = out_w_scr / (2.0f * std::sin(out_alpha));
    out_z_axis = cfg.screen_z_m + out_r_scr;
}

inline void update_mesh_geometry(ArcRouteAContext* ctx, const ArcDisparityEnvelope* env) noexcept {
    float w_scr = 0.0f, h_scr = 0.0f, alpha = 0.0f, r_scr = 0.0f, z_axis = 0.0f;
    compute_screen_params(ctx->cfg, w_scr, h_scr, alpha, r_scr, z_axis);

    float r_dm = r_scr - ctx->cfg.base_clearance_m;
    if (env != nullptr && std::isfinite(env->r_safe_global_m) && env->r_safe_global_m > 0.1f) {
        r_dm = env->r_safe_global_m;
    }
    const float min_r_for_safe_z = z_axis + ctx->cfg.min_safe_dist_m;
    r_dm = std::clamp(r_dm, std::max(0.2f, min_r_for_safe_z), r_scr);

    const float z_center = z_axis - r_dm;
    const float h_dm = h_scr * (std::fabs(z_center) / std::fabs(ctx->cfg.screen_z_m));
    const float half_h = 0.5f * h_dm;

    ctx->r_dm_current = r_dm;
    ctx->z_center_current = z_center;

    const float v_top_uv = ctx->use_unlit_fallback ? 0.0f : 1.0f;
    const float v_bot_uv = ctx->use_unlit_fallback ? 1.0f : 0.0f;

    for (uint32_t col = 0; col <= ARC_SCREEN_SEGMENTS; ++col) {
        const float u = static_cast<float>(col) / static_cast<float>(ARC_SCREEN_SEGMENTS);
        const float theta = (2.0f * u - 1.0f) * alpha;
        const float s = std::sin(theta);
        const float c = std::cos(theta);

        const float px = r_dm * s;
        const float pz = z_axis - r_dm * c;
        const float nx = -s;
        const float nz = c;

        ArcMeshVertex& vt = ctx->mesh_verts[col * 2 + 0];
        vt.px = px;
        vt.py = +half_h;
        vt.pz = pz;
        vt.nx = nx;
        vt.ny = 0.0f;
        vt.nz = nz;
        vt.u = u;
        vt.v = v_top_uv;

        ArcMeshVertex& vb = ctx->mesh_verts[col * 2 + 1];
        vb.px = px;
        vb.py = -half_h;
        vb.pz = pz;
        vb.nx = nx;
        vb.ny = 0.0f;
        vb.nz = nz;
        vb.u = u;
        vb.v = v_bot_uv;
    }
}

inline uint8_t compute_quad_mask(float u0, float u1) noexcept {
    uint8_t mask = 0;
    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        const float q0 = 0.25f * static_cast<float>(q);
        const float q1 = 0.25f * static_cast<float>(q + 1);
        if (u1 > q0 && u0 < q1) {
            mask |= static_cast<uint8_t>(1u << q);
        } else if (u0 == u1 && u0 >= q0 && (u0 < q1 || (q == ARC_QUADRANTS - 1 && u0 <= q1))) {
            mask |= static_cast<uint8_t>(1u << q);
        }
    }
    return mask;
}

inline uint64_t fnv1a_mix(uint64_t h, const void* data, size_t len) noexcept {
    const uint8_t* p = static_cast<const uint8_t*>(data);
    for (size_t i = 0; i < len; ++i) {
        h ^= p[i];
        h *= 1099511628211ULL;
    }
    return h;
}

inline uint64_t hash_item(uint64_t h, const ArcDanmakuItem& item) noexcept {
    h = fnv1a_mix(h, &item.id, sizeof(item.id));
    h = fnv1a_mix(h, &item.color_argb, sizeof(item.color_argb));
    h = fnv1a_mix(h, &item.font_scale, sizeof(item.font_scale));
    h = fnv1a_mix(h, &item.x_norm, sizeof(item.x_norm));
    h = fnv1a_mix(h, &item.y_norm, sizeof(item.y_norm));
    h = fnv1a_mix(h, &item.width_norm, sizeof(item.width_norm));
    h = fnv1a_mix(h, &item.height_norm, sizeof(item.height_norm));
    h = fnv1a_mix(h, &item.mode, sizeof(item.mode));
    h = fnv1a_mix(h, &item.is_self, sizeof(item.is_self));
    const uint16_t len = std::min<uint16_t>(item.text_len, 127u);
    h = fnv1a_mix(h, &len, sizeof(len));
    h = fnv1a_mix(h, item.text_utf8, len);
    return h;
}

inline ArcRouteAContext::Rect item_pixel_rect(
    const ArcDanmakuItem& item,
    int32_t tex_w,
    int32_t tex_h
) noexcept {
    const float u0 = ARC_DANMAKU_TOP_MARGIN + item.x_norm * ARC_DANMAKU_WIDTH_COV;
    const float v0 = ARC_DANMAKU_TOP_MARGIN + item.y_norm * ARC_DANMAKU_HEIGHT_COV;
    const int32_t x0 = static_cast<int32_t>(std::floor(u0 * static_cast<float>(tex_w)));
    const int32_t y0 = static_cast<int32_t>(std::floor(v0 * static_cast<float>(tex_h)));

    const uint16_t len = std::min<uint16_t>(item.text_len, 127u);
    int32_t text_w = static_cast<int32_t>(len) * arcdanmaku::GlyphAtlas::kCellW;
    const int32_t norm_w = static_cast<int32_t>(
        std::ceil(std::max(0.0f, item.width_norm) * ARC_DANMAKU_WIDTH_COV * static_cast<float>(tex_w))
    );
    const int32_t norm_h = static_cast<int32_t>(
        std::ceil(std::max(0.0f, item.height_norm) * ARC_DANMAKU_HEIGHT_COV * static_cast<float>(tex_h))
    );
    const int32_t pad = item.is_self ? 6 : 2;
    const int32_t w = std::max(text_w, norm_w) + pad * 2;
    const int32_t h = std::max<int32_t>(arcdanmaku::GlyphAtlas::kCellH, norm_h) + pad * 2;

    ArcRouteAContext::Rect r{};
    r.x0 = std::clamp(x0 - pad, 0, tex_w);
    r.y0 = std::clamp(y0 - pad, 0, tex_h);
    r.x1 = std::clamp(x0 + w, 0, tex_w);
    r.y1 = std::clamp(y0 + h, 0, tex_h);
    return r;
}

inline ArcRouteAContext::Rect union_rect(
    const ArcRouteAContext::Rect& a,
    const ArcRouteAContext::Rect& b
) noexcept {
    if (a.empty()) return b;
    if (b.empty()) return a;
    return ArcRouteAContext::Rect{
        std::min(a.x0, b.x0),
        std::min(a.y0, b.y0),
        std::max(a.x1, b.x1),
        std::max(a.y1, b.y1),
    };
}

} // namespace

extern "C" {

ArcRouteAContext* arc_route_a_create(int32_t tex_w, int32_t tex_h, const ArcScreenConfig* cfg) {
    const int32_t w = (tex_w > 0) ? std::clamp(tex_w, 64, 4096) : 1920;
    const int32_t h = (tex_h > 0) ? std::clamp(tex_h, 64, 4096) : 880;

    ArcRouteAContext* ctx = new (std::nothrow) ArcRouteAContext();
    if (!ctx) return nullptr;

    ctx->cfg = sanitize_config(cfg);
    ctx->tex_w = w;
    ctx->tex_h = h;
    ctx->use_unlit_fallback = 0;

    ctx->rgba_bytes = static_cast<size_t>(w) * static_cast<size_t>(h) * 4u;
    ctx->rgba_buf = static_cast<uint8_t*>(arcdanmaku::GlyphAtlas::aligned_alloc_32(ctx->rgba_bytes));
    if (!ctx->rgba_buf || !ctx->atlas.init()) {
        arc_route_a_destroy(ctx);
        return nullptr;
    }
    std::memset(ctx->rgba_buf, 0, ctx->rgba_bytes);
    for (int t = 0; t < 32; ++t) {
        ctx->prev_track_hash[t] = kFnvOffset;
    }

    for (uint32_t col = 0; col < ARC_SCREEN_SEGMENTS; ++col) {
        const uint32_t top = col * 2;
        const uint32_t idx = col * 6;
        ctx->mesh_indices[idx + 0] = top;
        ctx->mesh_indices[idx + 1] = top + 1;
        ctx->mesh_indices[idx + 2] = top + 2;
        ctx->mesh_indices[idx + 3] = top + 2;
        ctx->mesh_indices[idx + 4] = top + 1;
        ctx->mesh_indices[idx + 5] = top + 3;
    }

    update_mesh_geometry(ctx, nullptr);
    return ctx;
}

void arc_route_a_destroy(ArcRouteAContext* ctx) {
    if (!ctx) return;
    if (ctx->rgba_buf) {
        std::free(ctx->rgba_buf);
        ctx->rgba_buf = nullptr;
    }
    ctx->atlas.destroy();
    delete ctx;
}

void arc_route_a_set_config(ArcRouteAContext* ctx, const ArcScreenConfig* cfg) {
    if (!ctx) return;
    ctx->cfg = sanitize_config(cfg);
    update_mesh_geometry(ctx, nullptr);
}

void arc_route_a_set_transparent_fallback(ArcRouteAContext* ctx, uint8_t use_unlit_fallback) {
    if (!ctx) return;
    ctx->use_unlit_fallback = (use_unlit_fallback != 0) ? 1u : 0u;
    const float v_top = ctx->use_unlit_fallback ? 0.0f : 1.0f;
    const float v_bot = ctx->use_unlit_fallback ? 1.0f : 0.0f;
    for (uint32_t col = 0; col <= ARC_SCREEN_SEGMENTS; ++col) {
        ctx->mesh_verts[col * 2 + 0].v = v_top;
        ctx->mesh_verts[col * 2 + 1].v = v_bot;
    }
}

void arc_route_a_step(
    ArcRouteAContext* ctx,
    const ArcDisparityEnvelope* env,
    const ArcDanmakuItem* items,
    int32_t item_count,
    ArcFrameMetrics* out_metrics
) {
    if (!ctx) return;
    const auto t0 = std::chrono::steady_clock::now();

    update_mesh_geometry(ctx, env);

    float w_scr = 0.0f, h_scr = 0.0f, alpha = 0.0f, r_scr = 0.0f, z_axis = 0.0f;
    compute_screen_params(ctx->cfg, w_scr, h_scr, alpha, r_scr, z_axis);
    const float r_dm = ctx->r_dm_current;

    const int32_t count = (items && item_count > 0)
        ? std::min<int32_t>(item_count, ARC_MAX_DANMAKU)
        : 0;
    ctx->sample_count = count;

    // Aggregate track dirty rects & hashes 0..31 without heap allocation
    ArcRouteAContext::Rect curr_track_rect[32]{};
    uint64_t curr_track_hash[32];
    for (int t = 0; t < 32; ++t) {
        curr_track_hash[t] = kFnvOffset;
    }

    for (int32_t i = 0; i < count; ++i) {
        const ArcDanmakuItem& it = items[i];
        const uint32_t tid = static_cast<uint32_t>(it.track_id) & 31u;
        curr_track_hash[tid] = hash_item(curr_track_hash[tid], it);
        curr_track_rect[tid] = union_rect(curr_track_rect[tid], item_pixel_rect(it, ctx->tex_w, ctx->tex_h));

        // Geometry sample (SPEC.md §5.1)
        const float u0_raw = ARC_DANMAKU_TOP_MARGIN + it.x_norm * ARC_DANMAKU_WIDTH_COV;
        const float u1_raw = ARC_DANMAKU_TOP_MARGIN + (it.x_norm + it.width_norm) * ARC_DANMAKU_WIDTH_COV;
        float u0 = std::clamp(u0_raw, 0.0f, 1.0f);
        float u1 = std::clamp(u1_raw, 0.0f, 1.0f);
        if (u1 < u0) std::swap(u0, u1);

        const float v0_raw = ARC_DANMAKU_TOP_MARGIN + it.y_norm * ARC_DANMAKU_HEIGHT_COV;
        const float v1_raw = ARC_DANMAKU_TOP_MARGIN + (it.y_norm + it.height_norm) * ARC_DANMAKU_HEIGHT_COV;
        float v0 = std::clamp(v0_raw, 0.0f, 1.0f);
        float v1 = std::clamp(v1_raw, 0.0f, 1.0f);
        if (v1 < v0) std::swap(v0, v1);

        const float u_mid = 0.5f * (u0 + u1);
        const float theta_mid = (2.0f * u_mid - 1.0f) * alpha;
        const float z_center = z_axis - r_dm * std::cos(theta_mid);

        const float d0 = std::fabs(u0 - 0.5f);
        const float d1 = std::fabs(u1 - 0.5f);
        const float d_min_to_center = (u0 <= 0.5f && 0.5f <= u1) ? 0.0f : std::min(d0, d1);
        const float d_max_from_center = std::max(d0, d1);

        const float theta_closest_axis = 2.0f * d_min_to_center * alpha;
        const float theta_farthest_axis = 2.0f * d_max_from_center * alpha;

        // Larger cos(theta) => more negative z (farthest from viewer)
        const float z_min = z_axis - r_dm * std::cos(theta_closest_axis);
        const float z_max = z_axis - r_dm * std::cos(theta_farthest_axis);

        ArcDanmakuGeomSample& s = ctx->samples[i];
        s.id = it.id;
        s.mode = it.mode;
        s.quad_mask = compute_quad_mask(u0, u1);
        s.reserved = 0;
        s.u_start = u0;
        s.u_end = u1;
        s.v_top = v0;
        s.v_bot = v1;
        s.r_cyl_m = r_dm;
        s.z_center_m = z_center;
        s.z_min_m = z_min;
        s.z_max_m = z_max;
    }

    uint32_t dirty_mask = 0;
    for (int t = 0; t < 32; ++t) {
        if (curr_track_hash[t] != ctx->prev_track_hash[t] ||
            curr_track_rect[t] != ctx->prev_track_rect[t]) {
            dirty_mask |= (1u << t);
        }
    }

    if (dirty_mask != 0) {
        uint32_t redraw_mask = dirty_mask;
        for (int t = 0; t < 32; ++t) {
            if ((dirty_mask & (1u << t)) == 0) continue;
            if (!ctx->prev_track_rect[t].empty()) {
                arcdanmaku::GlyphAtlas::clear_rect_simd(
                    ctx->rgba_buf, ctx->tex_w, ctx->tex_h,
                    ctx->prev_track_rect[t].x0, ctx->prev_track_rect[t].y0,
                    ctx->prev_track_rect[t].x1, ctx->prev_track_rect[t].y1
                );
                // Any non-dirty track intersecting a cleared rect must also be redrawn
                for (int o = 0; o < 32; ++o) {
                    if ((redraw_mask & (1u << o)) == 0 &&
                        curr_track_rect[o].intersects(ctx->prev_track_rect[t])) {
                        redraw_mask |= (1u << o);
                    }
                }
            }
        }

        for (int32_t i = 0; i < count; ++i) {
            const ArcDanmakuItem& it = items[i];
            const uint32_t tid = static_cast<uint32_t>(it.track_id) & 31u;
            if ((redraw_mask & (1u << tid)) == 0) continue;

            const float u0 = ARC_DANMAKU_TOP_MARGIN + it.x_norm * ARC_DANMAKU_WIDTH_COV;
            const float v0 = ARC_DANMAKU_TOP_MARGIN + it.y_norm * ARC_DANMAKU_HEIGHT_COV;
            const int32_t start_x = static_cast<int32_t>(std::floor(u0 * static_cast<float>(ctx->tex_w)));
            const int32_t start_y = static_cast<int32_t>(std::floor(v0 * static_cast<float>(ctx->tex_h)));
            const uint16_t len = std::min<uint16_t>(it.text_len, 127u);
            const float fscale = (std::isfinite(it.font_scale) && it.font_scale > 0.1f) ? it.font_scale : 1.0f;

            if (it.is_self) {
                const int32_t pill_w = std::max<int32_t>(
                    arcdanmaku::GlyphAtlas::kAdvanceX * static_cast<int32_t>(len),
                    static_cast<int32_t>(std::ceil(std::max(0.0f, it.width_norm) * ARC_DANMAKU_WIDTH_COV * static_cast<float>(ctx->tex_w)))
                );
                arcdanmaku::GlyphAtlas::fill_solid_rect_blend(
                    ctx->rgba_buf, ctx->tex_w, ctx->tex_h,
                    start_x - 4, start_y - 2,
                    start_x + pill_w + 4, start_y + arcdanmaku::GlyphAtlas::kCellH + 2,
                    0x34u, 0x13u, 0x28u, 0x99u
                );
            }

            ctx->atlas.blit_utf8_string(
                ctx->rgba_buf, ctx->tex_w, ctx->tex_h,
                start_x, start_y,
                it.text_utf8, len,
                it.color_argb, fscale
            );
        }
    }

    for (int t = 0; t < 32; ++t) {
        ctx->prev_track_rect[t] = curr_track_rect[t];
        ctx->prev_track_hash[t] = curr_track_hash[t];
    }

    const auto t1 = std::chrono::steady_clock::now();
    if (out_metrics) {
        out_metrics->step_cpu_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        out_metrics->alloc_count_during_step = 0;
        out_metrics->active_items = static_cast<uint32_t>(count);
        out_metrics->dirty_or_used_count = dirty_mask;
        out_metrics->used_unlit_fallback = ctx->use_unlit_fallback;
        std::memset(out_metrics->reserved, 0, sizeof(out_metrics->reserved));
    }
}

const uint8_t* arc_route_a_get_rgba(const ArcRouteAContext* ctx, int32_t* out_w, int32_t* out_h) {
    if (!ctx) {
        if (out_w) *out_w = 0;
        if (out_h) *out_h = 0;
        return nullptr;
    }
    if (out_w) *out_w = ctx->tex_w;
    if (out_h) *out_h = ctx->tex_h;
    return ctx->rgba_buf;
}

void arc_route_a_get_mesh(
    const ArcRouteAContext* ctx,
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
    if (out_verts) *out_verts = ctx->mesh_verts;
    if (out_vert_count) *out_vert_count = ARC_ROUTE_A_VERTS;
    if (out_indices) *out_indices = ctx->mesh_indices;
    if (out_index_count) *out_index_count = ARC_ROUTE_A_INDICES;
}

int32_t arc_route_a_get_item_samples(const ArcRouteAContext* ctx, ArcDanmakuGeomSample* out_samples, int32_t max_samples) {
    if (!ctx || !out_samples || max_samples <= 0) return 0;
    const int32_t n = std::min<int32_t>(ctx->sample_count, max_samples);
    if (n > 0) {
        std::memcpy(out_samples, ctx->samples, static_cast<size_t>(n) * sizeof(ArcDanmakuGeomSample));
    }
    return n;
}

} // extern "C"
