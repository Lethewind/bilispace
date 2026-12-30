#pragma once
#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

// ---- Frozen Geometry & Capacity Constants (matching CurvedScreenMesh.kt & CinemaLayout.kt) ----
#define ARC_ANALYZE_W                 160
#define ARC_ANALYZE_H                 90
#define ARC_ANALYZE_PIXELS            (ARC_ANALYZE_W * ARC_ANALYZE_H)

#define ARC_SCREEN_Z_M                (-4.8f)
#define ARC_SCREEN_BASE_WIDTH_M       4.6f
#define ARC_SCREEN_HALF_ANGLE_DEG     14.0f
#define ARC_SCREEN_SEGMENTS           64
#define ARC_CONTROLS_Z_M              (-2.8f)

#define ARC_IPD_M                     0.064f
#define ARC_BASE_CLEARANCE_M          0.08f
#define ARC_MIN_SAFE_DIST_M           0.85f
#define ARC_SAFE_SCALE_MIN            0.75f
#define ARC_SAFE_SCALE_MAX            1.45f

#define ARC_DANMAKU_WIDTH_COV         0.94f
#define ARC_DANMAKU_HEIGHT_COV        0.76f
#define ARC_DANMAKU_TOP_MARGIN        0.03f

#define ARC_QUADRANTS                 4
#define ARC_MAX_DANMAKU               160
#define ARC_ROUTE_B_SEGS_PER_ITEM     8
#define ARC_ROUTE_B_VERTS_PER_ITEM    ((ARC_ROUTE_B_SEGS_PER_ITEM + 1) * 2) /* 18 */
#define ARC_ROUTE_B_INDICES_PER_ITEM  (ARC_ROUTE_B_SEGS_PER_ITEM * 6)       /* 48 */
#define ARC_ROUTE_B_MAX_VERTS         (ARC_MAX_DANMAKU * ARC_ROUTE_B_VERTS_PER_ITEM)   /* 2880 -> 90.00 KiB */
#define ARC_ROUTE_B_MAX_INDICES       (ARC_MAX_DANMAKU * ARC_ROUTE_B_INDICES_PER_ITEM) /* 7680 -> 30.00 KiB */

#define ARC_ROUTE_A_VERTS             ((ARC_SCREEN_SEGMENTS + 1) * 2)       /* 130 */
#define ARC_ROUTE_A_INDICES           (ARC_SCREEN_SEGMENTS * 6)             /* 384 */

// ---- Adversarial Mask Constants ----
#define ARC_SUBTITLE_BOTTOM_FRAC      0.14f   /* bottom 14% rows: y >= 77 in 160x90 */
#define ARC_CORNER_LOGO_W_FRAC        0.08f   /* left/right 8% cols: x < 13 || x >= 147 */
#define ARC_CORNER_LOGO_H_FRAC        0.10f   /* top 10% rows: y < 9 */
#define ARC_MIN_QUAD_TEX_RATIO        0.04f   /* 4% effective textured foreground ratio */

typedef enum ArcStereoLayout {
    ARC_STEREO_MONO = 0,
    ARC_STEREO_SBS  = 1,
    ARC_STEREO_TAB  = 2
} ArcStereoLayout;

typedef enum ArcDanmakuMode {
    ARC_DM_SCROLL = 0,
    ARC_DM_TOP    = 1,
    ARC_DM_BOTTOM = 2
} ArcDanmakuMode;

typedef struct ArcScreenConfig {
    float screen_z_m;         /* default -4.8f */
    float base_width_m;       /* default 4.6f */
    float half_angle_deg;     /* default 14.0f */
    float aspect;             /* default 16.0f / 9.0f */
    float scale;              /* in [0.75f, 1.45f], test range [1.0f, 1.45f] */
    float ipd_m;              /* default 0.064f */
    float base_clearance_m;   /* default 0.08f */
    float min_safe_dist_m;    /* default 0.85f */
} ArcScreenConfig;

typedef struct ArcVSyncSchedulerState {
    int64_t prev_render_ns;
    uint8_t initialized;
    uint8_t reserved[7];
} ArcVSyncSchedulerState;

typedef struct ArcDisparityEnvelope {
    float d_min_px;                   /* global near (max crossed) foreground disparity in 160x90 px */
    float z_safe_m;                   /* global safe Z (signed, negative in front of viewer) */
    float r_safe_global_m;            /* global concentric cylinder radius R_scr - clearance */
    float d_quad_px[ARC_QUADRANTS];   /* per-quadrant near disparity in 160x90 px (q=0..3 left->right) */
    float z_quad_m[ARC_QUADRANTS];    /* per-quadrant safe Z (signed) */
    float r_quad_m[ARC_QUADRANTS];    /* per-quadrant concentric cylinder radius */
    float tex_ratio_quad[ARC_QUADRANTS]; /* fraction of unmasked quadrant pixels passing texture+fg gates */
    float diopter_rate_dps;           /* |d(1/D)/dt| in diopter/s */
    uint32_t valid_fg_pixels;         /* total valid textured foreground pixels */
    uint8_t adversarial_suppressed;   /* 1 if all quadrants suppressed by anti-false-disparity gates */
    uint8_t scene_cut_detected;       /* 1 if frame luma SAD > 25.0/px triggered cut detector */
    uint8_t reserved[2];
} ArcDisparityEnvelope;

typedef struct ArcDanmakuItem {
    uint64_t id;
    int32_t  track_id;         /* 0..31 (matches uint32_t dirty bitmask & trackCount >= 16) */
    uint32_t color_argb;       /* 0xAARRGGBB */
    float    font_scale;       /* 1.0f default */
    float    x_norm;           /* left edge in [0..1] across danmaku width (may exceed bounds) */
    float    y_norm;           /* top edge in [0..1] across danmaku height */
    float    width_norm;       /* normalized width on danmaku arc */
    float    height_norm;      /* normalized height on danmaku arc */
    float    speed_norm;       /* horizontal speed (1/s) */
    uint8_t  mode;             /* ArcDanmakuMode */
    uint8_t  is_self;          /* 0 or 1 */
    uint16_t text_len;         /* UTF-8 byte length <= 127 */
    char     text_utf8[128];   /* NUL-terminated */
} ArcDanmakuItem;

/* Matches ScreenGeometry.kt STRIDE = 8 * Float.SIZE_BYTES = 32 B */
typedef struct ArcMeshVertex {
    float px, py, pz;
    float nx, ny, nz;
    float u, v;
} ArcMeshVertex;

typedef struct ArcDanmakuGeomSample {
    uint64_t id;
    uint8_t  mode;
    uint8_t  quad_mask;     /* bitmask of occupied quadrants 0..3 */
    uint16_t reserved;
    float    u_start;       /* [0..1] along screen arc */
    float    u_end;         /* [0..1] along screen arc */
    float    v_top;         /* [0..1] top->bottom */
    float    v_bot;
    float    r_cyl_m;       /* cylinder radius used (0.0f if flat B1+) */
    float    z_center_m;    /* world Z at midpoint (u_start+u_end)/2 */
    float    z_min_m;       /* most negative (farthest) world Z across item span */
    float    z_max_m;       /* least negative (closest to viewer) world Z across item span */
} ArcDanmakuGeomSample;

typedef struct ArcFrameMetrics {
    double   step_cpu_ms;
    uint64_t alloc_count_during_step;
    uint32_t active_items;
    uint32_t dirty_or_used_count; /* Route A: dirty track bitmask; Route B: active vertex count */
    uint8_t  used_unlit_fallback; /* Route A: 1 when UnlitMaterial fallback active */
    uint8_t  reserved[7];
} ArcFrameMetrics;

#ifdef __cplusplus
static_assert(sizeof(ArcMeshVertex) == 32, "ArcMeshVertex must match 32-byte RawMesh stride");
static_assert(ARC_ROUTE_B_MAX_VERTS * sizeof(ArcMeshVertex) == 92160, "Route B vertex buffer must be 90.00 KiB");
static_assert(ARC_ROUTE_B_MAX_INDICES * sizeof(uint32_t) == 30720, "Route B index buffer must be 30.00 KiB");
#endif

/* ---- Shared Helper & VSync API (implemented in native/disparity/) ---- */
void arc_default_screen_config(ArcScreenConfig* out_cfg);
void arc_vsync_init(ArcVSyncSchedulerState* st);
uint8_t arc_vsync_should_render(ArcVSyncSchedulerState* st, int64_t now_ns, float refresh_hz);

/* ---- Disparity Core API (implemented in native/disparity/) ---- */
typedef struct ArcDisparityContext ArcDisparityContext;
ArcDisparityContext* arc_disparity_create(const ArcScreenConfig* cfg);
void arc_disparity_destroy(ArcDisparityContext* ctx);
void arc_disparity_reset(ArcDisparityContext* ctx);
void arc_disparity_set_config(ArcDisparityContext* ctx, const ArcScreenConfig* cfg);
void arc_disparity_step(
    ArcDisparityContext* ctx,
    const uint8_t* luma_left_160x90,
    const uint8_t* luma_right_160x90,
    ArcStereoLayout layout,
    float dt_sec,
    ArcDisparityEnvelope* out_env
);
/* Copies 160x90 estimated crossed disparity (px, >=0, NAN/negative if invalid) for MAE evaluation */
void arc_disparity_get_map(const ArcDisparityContext* ctx, float* out_disp_160x90);

/* ---- Route A API (implemented in native/route_a/) ---- */
typedef struct ArcRouteAContext ArcRouteAContext;
ArcRouteAContext* arc_route_a_create(int32_t tex_w, int32_t tex_h, const ArcScreenConfig* cfg);
void arc_route_a_destroy(ArcRouteAContext* ctx);
void arc_route_a_set_config(ArcRouteAContext* ctx, const ArcScreenConfig* cfg);
void arc_route_a_set_transparent_fallback(ArcRouteAContext* ctx, uint8_t use_unlit_fallback);
void arc_route_a_step(
    ArcRouteAContext* ctx,
    const ArcDisparityEnvelope* env,
    const ArcDanmakuItem* items,
    int32_t item_count,
    ArcFrameMetrics* out_metrics
);
const uint8_t* arc_route_a_get_rgba(const ArcRouteAContext* ctx, int32_t* out_w, int32_t* out_h);
void arc_route_a_get_mesh(
    const ArcRouteAContext* ctx,
    const ArcMeshVertex** out_verts, uint32_t* out_vert_count,
    const uint32_t** out_indices, uint32_t* out_index_count
);
int32_t arc_route_a_get_item_samples(const ArcRouteAContext* ctx, ArcDanmakuGeomSample* out_samples, int32_t max_samples);

/* ---- Route B API (implemented in native/route_b/) ---- */
/* Preallocates 2880 verts (90.00 KiB), 7680 indices (30.00 KiB), per-item diopter slot table,
   and stroked glyph LRU atlas at create(). arc_route_b_step() performs zero heap allocations. */
typedef struct ArcRouteBContext ArcRouteBContext;
ArcRouteBContext* arc_route_b_create(const ArcScreenConfig* cfg);
void arc_route_b_destroy(ArcRouteBContext* ctx);
void arc_route_b_set_config(ArcRouteBContext* ctx, const ArcScreenConfig* cfg);
void arc_route_b_set_dt(ArcRouteBContext* ctx, float dt_sec);
void arc_route_b_step(
    ArcRouteBContext* ctx,
    const ArcDisparityEnvelope* env,
    const ArcDanmakuItem* items,
    int32_t item_count,
    ArcFrameMetrics* out_metrics
);
void arc_route_b_get_buffers(
    const ArcRouteBContext* ctx,
    const ArcMeshVertex** out_verts, uint32_t* out_vert_count,
    const uint32_t** out_indices, uint32_t* out_index_count
);
const uint8_t* arc_route_b_get_atlas_rgba(const ArcRouteBContext* ctx, int32_t* out_w, int32_t* out_h);
int32_t arc_route_b_get_item_samples(const ArcRouteBContext* ctx, ArcDanmakuGeomSample* out_samples, int32_t max_samples);

/* ---- Strong Baseline B1+ API (implemented in native/baseline_b1/) ---- */
typedef struct ArcBaselineB1Context ArcBaselineB1Context;
ArcBaselineB1Context* arc_baseline_b1_create(int32_t tex_w, int32_t tex_h, const ArcScreenConfig* cfg);
void arc_baseline_b1_destroy(ArcBaselineB1Context* ctx);
void arc_baseline_b1_set_config(ArcBaselineB1Context* ctx, const ArcScreenConfig* cfg);
void arc_baseline_b1_step(
    ArcBaselineB1Context* ctx,
    const ArcDisparityEnvelope* env,
    const ArcDanmakuItem* items,
    int32_t item_count,
    ArcFrameMetrics* out_metrics
);
const uint8_t* arc_baseline_b1_get_rgba(const ArcBaselineB1Context* ctx, int32_t* out_w, int32_t* out_h);
void arc_baseline_b1_get_mesh(
    const ArcBaselineB1Context* ctx,
    const ArcMeshVertex** out_verts, uint32_t* out_vert_count,
    const uint32_t** out_indices, uint32_t* out_index_count
);
int32_t arc_baseline_b1_get_item_samples(const ArcBaselineB1Context* ctx, ArcDanmakuGeomSample* out_samples, int32_t max_samples);

#ifdef __cplusplus
}
#endif
