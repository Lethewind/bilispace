#include "arcdanmaku_abi.h"
#include <cstdint>
#include <cstring>

extern "C" {

void arc_default_screen_config(ArcScreenConfig* out_cfg) {
    if (!out_cfg) {
        return;
    }
    out_cfg->screen_z_m = ARC_SCREEN_Z_M;
    out_cfg->base_width_m = ARC_SCREEN_BASE_WIDTH_M;
    out_cfg->half_angle_deg = ARC_SCREEN_HALF_ANGLE_DEG;
    out_cfg->aspect = 16.0f / 9.0f;
    out_cfg->scale = 1.0f;
    out_cfg->ipd_m = ARC_IPD_M;
    out_cfg->base_clearance_m = ARC_BASE_CLEARANCE_M;
    out_cfg->min_safe_dist_m = ARC_MIN_SAFE_DIST_M;
}

void arc_vsync_init(ArcVSyncSchedulerState* st) {
    if (!st) {
        return;
    }
    st->prev_render_ns = 0;
    st->initialized = 0;
    std::memset(st->reserved, 0, sizeof(st->reserved));
}

uint8_t arc_vsync_should_render(ArcVSyncSchedulerState* st, int64_t now_ns, float refresh_hz) {
    if (!st) {
        return 0;
    }
    if (!st->initialized) {
        st->prev_render_ns = now_ns;
        st->initialized = 1;
        return 1;
    }
    const double hz = (refresh_hz >= 1.0f && refresh_hz <= 480.0f)
                          ? static_cast<double>(refresh_hz)
                          : 90.0;
    const uint64_t period_u = static_cast<uint64_t>(1000000000.0 / hz + 0.5);
    const uint64_t threshold_u = (period_u * 3ULL) / 4ULL;

    if (now_ns < st->prev_render_ns) {
        st->prev_render_ns = now_ns;
        return 1;
    }

    const uint64_t prev_u = static_cast<uint64_t>(st->prev_render_ns);
    const uint64_t now_u = static_cast<uint64_t>(now_ns);
    const uint64_t elapsed_ns = now_u - prev_u;
    if (elapsed_ns >= threshold_u) {
        if (elapsed_ns < (period_u * 3ULL) / 2ULL &&
            prev_u <= static_cast<uint64_t>(INT64_MAX) - period_u) {
            st->prev_render_ns = static_cast<int64_t>(prev_u + period_u);
        } else {
            st->prev_render_ns = now_ns;
        }
        return 1;
    }
    return 0;
}

} // extern "C"
