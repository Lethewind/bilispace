#include <jni.h>
#include <algorithm>
#include <cstring>
#include <new>
#include "native/route_b/route_b.hpp"

#include "arcdanmaku_abi.h"

namespace {

inline ArcScreenConfig make_config(
    jfloat screen_z,
    jfloat base_width,
    jfloat half_angle_deg,
    jfloat aspect,
    jfloat scale,
    jfloat ipd,
    jfloat base_clearance,
    jfloat min_safe_dist
) {
    ArcScreenConfig cfg{};
    cfg.screen_z_m = screen_z;
    cfg.base_width_m = base_width;
    cfg.half_angle_deg = half_angle_deg;
    cfg.aspect = aspect;
    cfg.scale = scale;
    cfg.ipd_m = ipd;
    cfg.base_clearance_m = base_clearance;
    cfg.min_safe_dist_m = min_safe_dist;
    return cfg;
}

// env_floats layout (18 floats):
// [0] d_min_px, [1] z_safe_m, [2] r_safe_global_m,
// [3..6] d_quad_px[0..3], [7..10] z_quad_m[0..3], [11..14] r_quad_m[0..3],
// [15..18] tex_ratio_quad[0..3], [19] diopter_rate_dps -> total 20 floats
// env_ints layout (3 ints):
// [0] valid_fg_pixels, [1] adversarial_suppressed, [2] scene_cut_detected
inline void pack_envelope(const ArcDisparityEnvelope& env, jfloat* out_f, jint* out_i) {
    out_f[0] = env.d_min_px;
    out_f[1] = env.z_safe_m;
    out_f[2] = env.r_safe_global_m;
    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        out_f[3 + q] = env.d_quad_px[q];
        out_f[7 + q] = env.z_quad_m[q];
        out_f[11 + q] = env.r_quad_m[q];
        out_f[15 + q] = env.tex_ratio_quad[q];
    }
    out_f[19] = env.diopter_rate_dps;
    out_i[0] = static_cast<jint>(env.valid_fg_pixels);
    out_i[1] = static_cast<jint>(env.adversarial_suppressed);
    out_i[2] = static_cast<jint>(env.scene_cut_detected);
}

inline void unpack_envelope(const jfloat* in_f, const jint* in_i, ArcDisparityEnvelope& env) {
    std::memset(&env, 0, sizeof(env));
    env.d_min_px = in_f[0];
    env.z_safe_m = in_f[1];
    env.r_safe_global_m = in_f[2];
    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        env.d_quad_px[q] = in_f[3 + q];
        env.z_quad_m[q] = in_f[7 + q];
        env.r_quad_m[q] = in_f[11 + q];
        env.tex_ratio_quad[q] = in_f[15 + q];
    }
    env.diopter_rate_dps = in_f[19];
    env.valid_fg_pixels = static_cast<uint32_t>(std::max<jint>(0, in_i[0]));
    env.adversarial_suppressed = static_cast<uint8_t>(in_i[1] != 0 ? 1 : 0);
    env.scene_cut_detected = static_cast<uint8_t>(in_i[2] != 0 ? 1 : 0);
}

inline int32_t unpack_items(
    JNIEnv* env,
    jint count,
    jlongArray j_ids,
    jintArray j_tracks,
    jintArray j_colors,
    jfloatArray j_floats,
    jbyteArray j_modes_self,
    jbyteArray j_text_bytes,
    jintArray j_text_offsets,
    jintArray j_text_lengths,
    ArcDanmakuItem* out_items
) {
    if (count <= 0) return 0;
    const int32_t n = std::min<int32_t>(count, ARC_MAX_DANMAKU);
    // GetArrayElements may allocate a VM-side copy on every frame. Read bounded
    // regions into stack storage instead, including for non-pinned collectors.
    if (!j_ids || !j_tracks || !j_colors || !j_floats || !j_modes_self ||
        !j_text_bytes || !j_text_offsets || !j_text_lengths ||
        env->GetArrayLength(j_ids) < n || env->GetArrayLength(j_tracks) < n ||
        env->GetArrayLength(j_colors) < n || env->GetArrayLength(j_floats) < 6 * n ||
        env->GetArrayLength(j_modes_self) < 2 * n || env->GetArrayLength(j_text_offsets) < n ||
        env->GetArrayLength(j_text_lengths) < n) return 0;

    jlong ids[ARC_MAX_DANMAKU];
    jint tracks[ARC_MAX_DANMAKU], colors[ARC_MAX_DANMAKU];
    jfloat floats[ARC_MAX_DANMAKU * 6];
    jbyte modes_self[ARC_MAX_DANMAKU * 2];
    jint text_offsets[ARC_MAX_DANMAKU], text_lengths[ARC_MAX_DANMAKU];
    env->GetLongArrayRegion(j_ids, 0, n, ids);
    env->GetIntArrayRegion(j_tracks, 0, n, tracks);
    env->GetIntArrayRegion(j_colors, 0, n, colors);
    env->GetFloatArrayRegion(j_floats, 0, n * 6, floats);
    env->GetByteArrayRegion(j_modes_self, 0, n * 2, modes_self);
    env->GetIntArrayRegion(j_text_offsets, 0, n, text_offsets);
    env->GetIntArrayRegion(j_text_lengths, 0, n, text_lengths);
    const jsize total_text_bytes = env->GetArrayLength(j_text_bytes);

    for (int32_t i = 0; i < n; ++i) {
        ArcDanmakuItem& it = out_items[i];
        std::memset(&it, 0, sizeof(it));
        it.id = static_cast<uint64_t>(ids[i]);
        it.track_id = static_cast<int32_t>(tracks[i]);
        it.color_argb = static_cast<uint32_t>(colors[i]);
        const int32_t fbase = i * 6;
        it.font_scale = floats[fbase + 0];
        it.x_norm = floats[fbase + 1];
        it.y_norm = floats[fbase + 2];
        it.width_norm = floats[fbase + 3];
        it.height_norm = floats[fbase + 4];
        it.speed_norm = floats[fbase + 5];
        it.mode = static_cast<uint8_t>(modes_self[i * 2 + 0]);
        it.is_self = static_cast<uint8_t>(modes_self[i * 2 + 1] != 0 ? 1 : 0);

        const jint off = text_offsets[i];
        const jint len = text_lengths[i];
        if (off >= 0 && len > 0 && off < total_text_bytes) {
            const jint avail = total_text_bytes - off;
            const uint16_t copy_len = static_cast<uint16_t>(std::min<jint>(127, std::min(len, avail)));
            env->GetByteArrayRegion(j_text_bytes, off, copy_len, reinterpret_cast<jbyte*>(it.text_utf8));
            it.text_utf8[copy_len] = '\0';
            it.text_len = copy_len;
        } else {
            it.text_len = 0;
            it.text_utf8[0] = '\0';
        }
    }

    return n;
}

inline void write_metrics(JNIEnv* env, jdoubleArray j_metrics, const ArcFrameMetrics& m) {
    if (!j_metrics) return;
    if (env->GetArrayLength(j_metrics) < 5) return;
    jdouble buf[5];
    buf[0] = m.step_cpu_ms;
    buf[1] = static_cast<jdouble>(m.alloc_count_during_step);
    buf[2] = static_cast<jdouble>(m.active_items);
    buf[3] = static_cast<jdouble>(m.dirty_or_used_count);
    buf[4] = static_cast<jdouble>(m.used_unlit_fallback);
    env->SetDoubleArrayRegion(j_metrics, 0, 5, buf);
}

} // namespace

extern "C" {

// ---- VSync Scheduler ----

JNIEXPORT jlong JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeVsyncCreate(JNIEnv*, jclass) {
    auto* st = new (std::nothrow) ArcVSyncSchedulerState();
    if (!st) return 0;
    arc_vsync_init(st);
    return reinterpret_cast<jlong>(st);
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeVsyncDestroy(JNIEnv*, jclass, jlong handle) {
    auto* st = reinterpret_cast<ArcVSyncSchedulerState*>(handle);
    delete st;
}

JNIEXPORT jboolean JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeVsyncShouldRender(
    JNIEnv*, jclass, jlong handle, jlong now_ns, jfloat refresh_hz
) {
    auto* st = reinterpret_cast<ArcVSyncSchedulerState*>(handle);
    if (!st) return JNI_FALSE;
    return arc_vsync_should_render(st, static_cast<int64_t>(now_ns), static_cast<float>(refresh_hz))
               ? JNI_TRUE
               : JNI_FALSE;
}

// ---- Disparity Core ----

JNIEXPORT jlong JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparityCreate(
    JNIEnv*, jclass,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    return reinterpret_cast<jlong>(arc_disparity_create(&cfg));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparityDestroy(JNIEnv*, jclass, jlong handle) {
    arc_disparity_destroy(reinterpret_cast<ArcDisparityContext*>(handle));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparityReset(JNIEnv*, jclass, jlong handle) {
    arc_disparity_reset(reinterpret_cast<ArcDisparityContext*>(handle));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparitySetConfig(
    JNIEnv*, jclass, jlong handle,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    arc_disparity_set_config(reinterpret_cast<ArcDisparityContext*>(handle), &cfg);
}

JNIEXPORT jboolean JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparityStep(
    JNIEnv* env, jclass, jlong handle,
    jbyteArray j_left, jbyteArray j_right, jint layout, jfloat dt_sec,
    jfloatArray j_out_f, jintArray j_out_i
) {
    auto* ctx = reinterpret_cast<ArcDisparityContext*>(handle);
    if (!ctx || !j_left || !j_out_f || !j_out_i) return JNI_FALSE;
    if (env->GetArrayLength(j_left) < ARC_ANALYZE_PIXELS) return JNI_FALSE;
    if (env->GetArrayLength(j_out_f) < 20 || env->GetArrayLength(j_out_i) < 3) return JNI_FALSE;

    const bool stereo = layout == ARC_STEREO_SBS || layout == ARC_STEREO_TAB;
    if (stereo && (!j_right || env->GetArrayLength(j_right) < ARC_ANALYZE_PIXELS)) return JNI_FALSE;
    jbyte left[ARC_ANALYZE_PIXELS], right[ARC_ANALYZE_PIXELS];
    env->GetByteArrayRegion(j_left, 0, ARC_ANALYZE_PIXELS, left);
    if (stereo) env->GetByteArrayRegion(j_right, 0, ARC_ANALYZE_PIXELS, right);
    ArcDisparityEnvelope out_env{};
    arc_disparity_step(
        ctx, reinterpret_cast<const uint8_t*>(left),
        stereo ? reinterpret_cast<const uint8_t*>(right) : nullptr,
        static_cast<ArcStereoLayout>(layout), dt_sec, &out_env
    );

    jfloat f_buf[20];
    jint i_buf[3];
    pack_envelope(out_env, f_buf, i_buf);
    env->SetFloatArrayRegion(j_out_f, 0, 20, f_buf);
    env->SetIntArrayRegion(j_out_i, 0, 3, i_buf);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeDisparityGetMap(
    JNIEnv* env, jclass, jlong handle, jfloatArray j_out_disp
) {
    auto* ctx = reinterpret_cast<const ArcDisparityContext*>(handle);
    if (!ctx || !j_out_disp || env->GetArrayLength(j_out_disp) < ARC_ANALYZE_PIXELS) return JNI_FALSE;
    float buf[ARC_ANALYZE_PIXELS];
    arc_disparity_get_map(ctx, buf);
    env->SetFloatArrayRegion(j_out_disp, 0, ARC_ANALYZE_PIXELS, buf);
    return JNI_TRUE;
}

// ---- Route A ----

JNIEXPORT jlong JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteACreate(
    JNIEnv*, jclass, jint tex_w, jint tex_h,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    return reinterpret_cast<jlong>(arc_route_a_create(tex_w, tex_h, &cfg));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteADestroy(JNIEnv*, jclass, jlong handle) {
    arc_route_a_destroy(reinterpret_cast<ArcRouteAContext*>(handle));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteASetConfig(
    JNIEnv*, jclass, jlong handle,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    arc_route_a_set_config(reinterpret_cast<ArcRouteAContext*>(handle), &cfg);
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteASetTransparentFallback(
    JNIEnv*, jclass, jlong handle, jboolean use_unlit
) {
    arc_route_a_set_transparent_fallback(
        reinterpret_cast<ArcRouteAContext*>(handle), use_unlit == JNI_TRUE ? 1u : 0u);
}

JNIEXPORT jint JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteAStep(
    JNIEnv* env, jclass, jlong handle,
    jfloatArray j_env_f, jintArray j_env_i,
    jint item_count,
    jlongArray j_ids, jintArray j_tracks, jintArray j_colors,
    jfloatArray j_floats, jbyteArray j_modes_self,
    jbyteArray j_text_bytes, jintArray j_text_offsets, jintArray j_text_lengths,
    jdoubleArray j_out_metrics
) {
    auto* ctx = reinterpret_cast<ArcRouteAContext*>(handle);
    if (!ctx || !j_env_f || !j_env_i ||
        env->GetArrayLength(j_env_f) < 20 || env->GetArrayLength(j_env_i) < 3) return 0;

    jfloat ef[20];
    jint ei[3];
    env->GetFloatArrayRegion(j_env_f, 0, 20, ef);
    env->GetIntArrayRegion(j_env_i, 0, 3, ei);
    ArcDisparityEnvelope disp_env{};
    unpack_envelope(ef, ei, disp_env);

    ArcDanmakuItem items[ARC_MAX_DANMAKU];
    const int32_t n = (item_count > 0)
        ? unpack_items(env, item_count, j_ids, j_tracks, j_colors, j_floats, j_modes_self, j_text_bytes, j_text_offsets, j_text_lengths, items)
        : 0;

    ArcFrameMetrics metrics{};
    arc_route_a_step(ctx, &disp_env, items, n, &metrics);
    write_metrics(env, j_out_metrics, metrics);
    return static_cast<jint>(metrics.dirty_or_used_count);
}

JNIEXPORT jboolean JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteACopyMesh(
    JNIEnv* env, jclass, jlong handle, jobject j_vert_buf, jobject j_idx_buf
) {
    auto* ctx = reinterpret_cast<const ArcRouteAContext*>(handle);
    if (!ctx || !j_vert_buf) return JNI_FALSE;

    const ArcMeshVertex* verts = nullptr;
    const uint32_t* indices = nullptr;
    uint32_t v_cnt = 0;
    uint32_t i_cnt = 0;
    arc_route_a_get_mesh(ctx, &verts, &v_cnt, &indices, &i_cnt);

    void* v_dst = env->GetDirectBufferAddress(j_vert_buf);
    const jlong v_cap = env->GetDirectBufferCapacity(j_vert_buf);
    const size_t v_bytes = static_cast<size_t>(v_cnt) * sizeof(ArcMeshVertex);
    if (!v_dst || v_cap < static_cast<jlong>(v_bytes)) return JNI_FALSE;
    std::memcpy(v_dst, verts, v_bytes);

    if (j_idx_buf) {
        void* i_dst = env->GetDirectBufferAddress(j_idx_buf);
        const jlong i_cap = env->GetDirectBufferCapacity(j_idx_buf);
        const size_t i_bytes = static_cast<size_t>(i_cnt) * sizeof(uint32_t);
        if (!i_dst || i_cap < static_cast<jlong>(i_bytes)) return JNI_FALSE;
        std::memcpy(i_dst, indices, i_bytes);
    }
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteACopyRgba(
    JNIEnv* env, jclass, jlong handle, jobject j_rgba_buf
) {
    auto* ctx = reinterpret_cast<const ArcRouteAContext*>(handle);
    jintArray dims = env->NewIntArray(2);
    jint wh[2] = {0, 0};
    if (!ctx || !j_rgba_buf) {
        env->SetIntArrayRegion(dims, 0, 2, wh);
        return dims;
    }
    int32_t w = 0, h = 0;
    const uint8_t* src = arc_route_a_get_rgba(ctx, &w, &h);
    void* dst = env->GetDirectBufferAddress(j_rgba_buf);
    const jlong cap = env->GetDirectBufferCapacity(j_rgba_buf);
    const size_t bytes = static_cast<size_t>(w) * static_cast<size_t>(h) * 4u;
    if (src && dst && cap >= static_cast<jlong>(bytes)) {
        std::memcpy(dst, src, bytes);
        wh[0] = w;
        wh[1] = h;
    }
    env->SetIntArrayRegion(dims, 0, 2, wh);
    return dims;
}

// ---- Route B ----

JNIEXPORT jlong JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBCreate(
    JNIEnv*, jclass,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    return reinterpret_cast<jlong>(arc_route_b_create(&cfg));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBDestroy(JNIEnv*, jclass, jlong handle) {
    arc_route_b_destroy(reinterpret_cast<ArcRouteBContext*>(handle));
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBSetConfig(
    JNIEnv*, jclass, jlong handle,
    jfloat screen_z, jfloat base_width, jfloat half_angle_deg,
    jfloat aspect, jfloat scale, jfloat ipd,
    jfloat base_clearance, jfloat min_safe_dist
) {
    const ArcScreenConfig cfg = make_config(
        screen_z, base_width, half_angle_deg, aspect, scale, ipd, base_clearance, min_safe_dist);
    arc_route_b_set_config(reinterpret_cast<ArcRouteBContext*>(handle), &cfg);
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBResetDepth(
    JNIEnv*, jclass, jlong handle
) {
    // A revoked video read must bypass the per-item 650 ms relaxation immediately.
    // Invalidate history in place, retaining the atlas, mesh and static topology.
    auto* ctx = reinterpret_cast<ArcRouteBContext*>(handle);
    if (ctx) {
        for (auto& slot : ctx->item_slots) slot.occupied = 0;
    }
}

JNIEXPORT void JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBSetDt(JNIEnv*, jclass, jlong handle, jfloat dt_sec) {
    arc_route_b_set_dt(reinterpret_cast<ArcRouteBContext*>(handle), dt_sec);
}

JNIEXPORT jint JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBStep(
    JNIEnv* env, jclass, jlong handle,
    jfloatArray j_env_f, jintArray j_env_i,
    jint item_count,
    jlongArray j_ids, jintArray j_tracks, jintArray j_colors,
    jfloatArray j_floats, jbyteArray j_modes_self,
    jbyteArray j_text_bytes, jintArray j_text_offsets, jintArray j_text_lengths,
    jdoubleArray j_out_metrics
) {
    auto* ctx = reinterpret_cast<ArcRouteBContext*>(handle);
    if (!ctx || !j_env_f || !j_env_i ||
        env->GetArrayLength(j_env_f) < 20 || env->GetArrayLength(j_env_i) < 3) return 0;

    jfloat ef[20];
    jint ei[3];
    env->GetFloatArrayRegion(j_env_f, 0, 20, ef);
    env->GetIntArrayRegion(j_env_i, 0, 3, ei);
    ArcDisparityEnvelope disp_env{};
    unpack_envelope(ef, ei, disp_env);

    ArcDanmakuItem items[ARC_MAX_DANMAKU];
    const int32_t n = (item_count > 0)
        ? unpack_items(env, item_count, j_ids, j_tracks, j_colors, j_floats, j_modes_self, j_text_bytes, j_text_offsets, j_text_lengths, items)
        : 0;

    ArcFrameMetrics metrics{};
    arc_route_b_step(ctx, &disp_env, items, n, &metrics);
    write_metrics(env, j_out_metrics, metrics);
    return static_cast<jint>(metrics.dirty_or_used_count);
}

JNIEXPORT jboolean JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBCopyBuffers(
    JNIEnv* env, jclass, jlong handle, jobject j_vert_buf, jobject j_idx_buf
) {
    auto* ctx = reinterpret_cast<const ArcRouteBContext*>(handle);
    if (!ctx || !j_vert_buf) return JNI_FALSE;

    const ArcMeshVertex* verts = nullptr;
    const uint32_t* indices = nullptr;
    uint32_t v_cnt = 0;
    uint32_t i_cnt = 0;
    arc_route_b_get_buffers(ctx, &verts, &v_cnt, &indices, &i_cnt);

    void* v_dst = env->GetDirectBufferAddress(j_vert_buf);
    const jlong v_cap = env->GetDirectBufferCapacity(j_vert_buf);
    const size_t v_bytes = static_cast<size_t>(v_cnt) * sizeof(ArcMeshVertex);
    if (!v_dst || v_cap < static_cast<jlong>(v_bytes)) return JNI_FALSE;
    std::memcpy(v_dst, verts, v_bytes);

    if (j_idx_buf) {
        void* i_dst = env->GetDirectBufferAddress(j_idx_buf);
        const jlong i_cap = env->GetDirectBufferCapacity(j_idx_buf);
        const size_t i_bytes = static_cast<size_t>(i_cnt) * sizeof(uint32_t);
        if (!i_dst || i_cap < static_cast<jlong>(i_bytes)) return JNI_FALSE;
        std::memcpy(i_dst, indices, i_bytes);
    }
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBCopyAtlasRgba(
    JNIEnv* env, jclass, jlong handle, jobject j_rgba_buf
) {
    auto* ctx = reinterpret_cast<const ArcRouteBContext*>(handle);
    jintArray dims = env->NewIntArray(2);
    jint wh[2] = {0, 0};
    if (!ctx || !j_rgba_buf) {
        env->SetIntArrayRegion(dims, 0, 2, wh);
        return dims;
    }
    int32_t w = 0, h = 0;
    const uint8_t* src = arc_route_b_get_atlas_rgba(ctx, &w, &h);
    void* dst = env->GetDirectBufferAddress(j_rgba_buf);
    const jlong cap = env->GetDirectBufferCapacity(j_rgba_buf);
    const size_t bytes = static_cast<size_t>(w) * static_cast<size_t>(h) * 4u;
    if (src && dst && cap >= static_cast<jlong>(bytes)) {
        std::memcpy(dst, src, bytes);
        wh[0] = w;
        wh[1] = h;
    }
    env->SetIntArrayRegion(dims, 0, 2, wh);
    return dims;
}

JNIEXPORT jint JNICALL
Java_dev_lethewind_bilispace_cinema_ArcDanmakuJni_nativeRouteBGetSamples(
    JNIEnv* env, jclass, jlong handle,
    jlongArray j_out_ids, jintArray j_out_mode_quad, jfloatArray j_out_geom
) {
    auto* ctx = reinterpret_cast<const ArcRouteBContext*>(handle);
    if (!ctx || !j_out_ids || !j_out_mode_quad || !j_out_geom) return 0;

    ArcDanmakuGeomSample samples[ARC_MAX_DANMAKU];
    const int32_t cap_ids = env->GetArrayLength(j_out_ids);
    const int32_t cap_mq = env->GetArrayLength(j_out_mode_quad) / 2;
    const int32_t cap_g = env->GetArrayLength(j_out_geom) / 8;
    const int32_t max_s = std::min({static_cast<int32_t>(ARC_MAX_DANMAKU), cap_ids, cap_mq, cap_g});
    if (max_s <= 0) return 0;

    const int32_t n = arc_route_b_get_item_samples(ctx, samples, max_s);
    if (n <= 0) return 0;

    jlong ids[ARC_MAX_DANMAKU];
    jint mq[ARC_MAX_DANMAKU * 2];
    jfloat geom[ARC_MAX_DANMAKU * 8];
    for (int32_t i = 0; i < n; ++i) {
        ids[i] = static_cast<jlong>(samples[i].id);
        mq[i * 2 + 0] = static_cast<jint>(samples[i].mode);
        mq[i * 2 + 1] = static_cast<jint>(samples[i].quad_mask);
        const int32_t b = i * 8;
        geom[b + 0] = samples[i].u_start;
        geom[b + 1] = samples[i].u_end;
        geom[b + 2] = samples[i].v_top;
        geom[b + 3] = samples[i].v_bot;
        geom[b + 4] = samples[i].r_cyl_m;
        geom[b + 5] = samples[i].z_center_m;
        geom[b + 6] = samples[i].z_min_m;
        geom[b + 7] = samples[i].z_max_m;
    }
    env->SetLongArrayRegion(j_out_ids, 0, n, ids);
    env->SetIntArrayRegion(j_out_mode_quad, 0, n * 2, mq);
    env->SetFloatArrayRegion(j_out_geom, 0, n * 8, geom);
    return static_cast<jint>(n);
}

} // extern "C"
