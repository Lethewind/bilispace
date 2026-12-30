#include "disparity_core.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <new>

#if defined(__x86_64__) || defined(_M_X64)
#if defined(__AVX2__)
#include <immintrin.h>
#endif
#elif defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace arc_disparity_internal {

static constexpr int kW = ARC_ANALYZE_W;
static constexpr int kH = ARC_ANALYZE_H;
static constexpr int kMaxDisp = ArcDisparityContext::kMaxDisp;

static inline int popcnt32(uint32_t v) {
#if defined(__GNUC__) || defined(__clang__)
    return __builtin_popcount(v);
#else
    v = v - ((v >> 1) & 0x55555555u);
    v = (v & 0x33333333u) + ((v >> 2) & 0x33333333u);
    return static_cast<int>((((v + (v >> 4)) & 0x0F0F0F0Fu) * 0x01010101u) >> 24);
#endif
}

void compute_census_5x5_scalar(const uint8_t* luma, uint32_t* out_census, int stride_out, int pad_left) {
    // Fill output (including border/padding) with deterministic sentinel 0
    for (int y = 0; y < kH; ++y) {
        std::memset(out_census + y * stride_out, 0, static_cast<size_t>(stride_out) * sizeof(uint32_t));
    }
    for (int y = 2; y < kH - 2; ++y) {
        uint32_t* dst = out_census + y * stride_out + pad_left;
        const uint8_t* row_c = luma + y * kW;
        for (int x = 2; x < kW - 2; ++x) {
            const uint8_t c = row_c[x];
            uint32_t sig = 0;
            uint32_t bit = 0;
            for (int dy = -2; dy <= 2; ++dy) {
                const uint8_t* row_n = luma + (y + dy) * kW;
                for (int dx = -2; dx <= 2; ++dx) {
                    if (dx == 0 && dy == 0) {
                        continue;
                    }
                    if (row_n[x + dx] > c) {
                        sig |= (1u << bit);
                    }
                    ++bit;
                }
            }
            dst[x] = sig;
        }
    }
}

void compute_census_5x5_simd(const uint8_t* luma, uint32_t* out_census, int stride_out, int pad_left) {
    for (int y = 0; y < kH; ++y) {
        std::memset(out_census + y * stride_out, 0, static_cast<size_t>(stride_out) * sizeof(uint32_t));
    }

#if defined(__AVX2__) || defined(__aarch64__)
    // 24 neighbor offsets grouped into 3 bytes (8 bits each), listed high-bit-first
    // so shifting left and subtracting (-1) matches scalar bit order bit-for-bit.
    static constexpr int kDx0[8] = { 0, -1, -2,  2,  1,  0, -1, -2 };
    static constexpr int kDy0[8] = {-1, -1, -1, -2, -2, -2, -2, -2 };

    static constexpr int kDx1[8] = {-1, -2,  2,  1, -1, -2,  2,  1 };
    static constexpr int kDy1[8] = { 1,  1,  0,  0,  0,  0, -1, -1 };

    static constexpr int kDx2[8] = { 2,  1,  0, -1, -2,  2,  1,  0 };
    static constexpr int kDy2[8] = { 2,  2,  2,  2,  2,  1,  1,  1 };
#endif

#if defined(__AVX2__)
    const __m256i bias = _mm256_set1_epi8(static_cast<char>(-128));
    const __m256i zero = _mm256_setzero_si256();
    // 5 chunks of 32 pixels cover x in [2..157] with max read x+2 <= 159
    static constexpr int kStarts[5] = {2, 34, 66, 98, 126};

    for (int y = 2; y < kH - 2; ++y) {
        uint32_t* dst = out_census + y * stride_out + pad_left;
        const uint8_t* row_c = luma + y * kW;

        for (int s = 0; s < 5; ++s) {
            const int x = kStarts[s];
            const __m256i c_biased = _mm256_xor_si256(
                _mm256_loadu_si256(reinterpret_cast<const __m256i*>(row_c + x)), bias);

            __m256i acc0 = zero;
            __m256i acc1 = zero;
            __m256i acc2 = zero;

            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy0[k]) * kW + x + kDx0[k];
                const __m256i nb = _mm256_xor_si256(_mm256_loadu_si256(reinterpret_cast<const __m256i*>(rn)), bias);
                const __m256i cmp = _mm256_cmpgt_epi8(nb, c_biased);
                acc0 = _mm256_add_epi8(acc0, acc0);
                acc0 = _mm256_sub_epi8(acc0, cmp);
            }
            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy1[k]) * kW + x + kDx1[k];
                const __m256i nb = _mm256_xor_si256(_mm256_loadu_si256(reinterpret_cast<const __m256i*>(rn)), bias);
                const __m256i cmp = _mm256_cmpgt_epi8(nb, c_biased);
                acc1 = _mm256_add_epi8(acc1, acc1);
                acc1 = _mm256_sub_epi8(acc1, cmp);
            }
            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy2[k]) * kW + x + kDx2[k];
                const __m256i nb = _mm256_xor_si256(_mm256_loadu_si256(reinterpret_cast<const __m256i*>(rn)), bias);
                const __m256i cmp = _mm256_cmpgt_epi8(nb, c_biased);
                acc2 = _mm256_add_epi8(acc2, acc2);
                acc2 = _mm256_sub_epi8(acc2, cmp);
            }

            const __m256i p01_lo = _mm256_unpacklo_epi8(acc0, acc1);
            const __m256i p01_hi = _mm256_unpackhi_epi8(acc0, acc1);
            const __m256i p2z_lo = _mm256_unpacklo_epi8(acc2, zero);
            const __m256i p2z_hi = _mm256_unpackhi_epi8(acc2, zero);

            const __m256i q0 = _mm256_unpacklo_epi16(p01_lo, p2z_lo);
            const __m256i q1 = _mm256_unpackhi_epi16(p01_lo, p2z_lo);
            const __m256i q2 = _mm256_unpacklo_epi16(p01_hi, p2z_hi);
            const __m256i q3 = _mm256_unpackhi_epi16(p01_hi, p2z_hi);

            __m128i* out128 = reinterpret_cast<__m128i*>(dst + x);
            _mm_storeu_si128(out128 + 0, _mm256_castsi256_si128(q0));
            _mm_storeu_si128(out128 + 1, _mm256_castsi256_si128(q1));
            _mm_storeu_si128(out128 + 2, _mm256_castsi256_si128(q2));
            _mm_storeu_si128(out128 + 3, _mm256_castsi256_si128(q3));
            _mm_storeu_si128(out128 + 4, _mm256_extracti128_si256(q0, 1));
            _mm_storeu_si128(out128 + 5, _mm256_extracti128_si256(q1, 1));
            _mm_storeu_si128(out128 + 6, _mm256_extracti128_si256(q2, 1));
            _mm_storeu_si128(out128 + 7, _mm256_extracti128_si256(q3, 1));
        }
    }
#elif defined(__aarch64__)
    const uint8x16_t zero = vdupq_n_u8(0);
    // 10 chunks of 16 pixels cover x in [2..157] with max read x+2 <= 159
    static constexpr int kStarts[10] = {2, 18, 34, 50, 66, 82, 98, 114, 130, 142};

    for (int y = 2; y < kH - 2; ++y) {
        uint32_t* dst = out_census + y * stride_out + pad_left;
        const uint8_t* row_c = luma + y * kW;

        for (int s = 0; s < 10; ++s) {
            const int x = kStarts[s];
            const uint8x16_t c_vec = vld1q_u8(row_c + x);

            uint8x16_t acc0 = zero;
            uint8x16_t acc1 = zero;
            uint8x16_t acc2 = zero;

            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy0[k]) * kW + x + kDx0[k];
                const uint8x16_t cmp = vcgtq_u8(vld1q_u8(rn), c_vec);
                acc0 = vshlq_n_u8(acc0, 1);
                acc0 = vsubq_u8(acc0, cmp);
            }
            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy1[k]) * kW + x + kDx1[k];
                const uint8x16_t cmp = vcgtq_u8(vld1q_u8(rn), c_vec);
                acc1 = vshlq_n_u8(acc1, 1);
                acc1 = vsubq_u8(acc1, cmp);
            }
            for (int k = 0; k < 8; ++k) {
                const uint8_t* rn = luma + (y + kDy2[k]) * kW + x + kDx2[k];
                const uint8x16_t cmp = vcgtq_u8(vld1q_u8(rn), c_vec);
                acc2 = vshlq_n_u8(acc2, 1);
                acc2 = vsubq_u8(acc2, cmp);
            }

            const uint8x16x4_t packed = { {acc0, acc1, acc2, zero} };
            vst4q_u8(reinterpret_cast<uint8_t*>(dst + x), packed);
        }
    }
#else
    compute_census_5x5_scalar(luma, out_census, stride_out, pad_left);
#endif
}

void compute_row_hamming_scalar(
    const uint32_t* census_l_row,
    const uint32_t* census_r_row_padded,
    uint16_t* out_raw_row_cost
) {
    for (int x = 2; x < kW - 2; ++x) {
        const uint32_t cl = census_l_row[x];
        uint16_t* dst = out_raw_row_cost + x * kMaxDisp;
        for (int d = 0; d < kMaxDisp; ++d) {
            dst[d] = static_cast<uint16_t>(popcnt32(cl ^ census_r_row_padded[x - d]));
        }
    }
}

#if defined(__AVX2__)
static inline __m256i avx2_popcnt_epi32(__m256i v) {
    const __m256i lut = _mm256_setr_epi8(
        0, 1, 1, 2, 1, 2, 2, 3, 1, 2, 2, 3, 2, 3, 3, 4,
        0, 1, 1, 2, 1, 2, 2, 3, 1, 2, 2, 3, 2, 3, 3, 4
    );
    const __m256i low_mask = _mm256_set1_epi8(0x0F);
    const __m256i lo = _mm256_and_si256(v, low_mask);
    const __m256i hi = _mm256_and_si256(_mm256_srli_epi16(v, 4), low_mask);
    const __m256i cnt = _mm256_add_epi8(
        _mm256_shuffle_epi8(lut, lo),
        _mm256_shuffle_epi8(lut, hi)
    );
    const __m256i s16 = _mm256_maddubs_epi16(cnt, _mm256_set1_epi8(1));
    return _mm256_madd_epi16(s16, _mm256_set1_epi16(1));
}
#endif

void compute_row_hamming_simd(
    const uint32_t* census_l_row,
    const uint32_t* census_r_row_padded,
    uint16_t* out_raw_row_cost
) {
#if defined(__AVX2__)
    const __m256i rev_idx = _mm256_setr_epi32(7, 6, 5, 4, 3, 2, 1, 0);
    for (int x = 2; x < kW - 2; ++x) {
        const __m256i vL = _mm256_set1_epi32(static_cast<int32_t>(census_l_row[x]));
        const __m256i r0 = _mm256_permutevar8x32_epi32(
            _mm256_loadu_si256(reinterpret_cast<const __m256i*>(census_r_row_padded + x - 7)), rev_idx);
        const __m256i r1 = _mm256_permutevar8x32_epi32(
            _mm256_loadu_si256(reinterpret_cast<const __m256i*>(census_r_row_padded + x - 15)), rev_idx);

        const __m256i pop0 = avx2_popcnt_epi32(_mm256_xor_si256(vL, r0));
        const __m256i pop1 = avx2_popcnt_epi32(_mm256_xor_si256(vL, r1));
        const __m256i packed = _mm256_permute4x64_epi64(_mm256_packus_epi32(pop0, pop1), 0xD8);
        _mm256_storeu_si256(reinterpret_cast<__m256i*>(out_raw_row_cost + x * kMaxDisp), packed);
    }
#elif defined(__aarch64__)
    auto rev4 = [](uint32x4_t v) -> uint32x4_t {
        uint32x4_t r64 = vrev64q_u32(v);
        return vcombine_u32(vget_high_u32(r64), vget_low_u32(r64));
    };
    auto neon_pop4 = [](uint32x4_t xored) -> uint16x4_t {
        uint8x16_t cnt8 = vcntq_u8(vreinterpretq_u8_u32(xored));
        uint16x8_t cnt16 = vpaddlq_u8(cnt8);
        uint32x4_t cnt32 = vpaddlq_u16(cnt16);
        return vmovn_u32(cnt32);
    };
    for (int x = 2; x < kW - 2; ++x) {
        const uint32x4_t vL = vdupq_n_u32(census_l_row[x]);
        const uint32x4_t r0 = rev4(vld1q_u32(census_r_row_padded + x - 3));
        const uint32x4_t r1 = rev4(vld1q_u32(census_r_row_padded + x - 7));
        const uint32x4_t r2 = rev4(vld1q_u32(census_r_row_padded + x - 11));
        const uint32x4_t r3 = rev4(vld1q_u32(census_r_row_padded + x - 15));

        const uint16x8_t lo = vcombine_u16(neon_pop4(veorq_u32(vL, r0)), neon_pop4(veorq_u32(vL, r1)));
        const uint16x8_t hi = vcombine_u16(neon_pop4(veorq_u32(vL, r2)), neon_pop4(veorq_u32(vL, r3)));
        uint16_t* dst = out_raw_row_cost + x * kMaxDisp;
        vst1q_u16(dst + 0, lo);
        vst1q_u16(dst + 8, hi);
    }
#else
    compute_row_hamming_scalar(census_l_row, census_r_row_padded, out_raw_row_cost);
#endif
}

static inline void compute_screen_geometry(
    const ArcScreenConfig& cfg,
    float& out_d_scr,
    float& out_w_m,
    float& out_r_scr,
    float& out_d_min,
    float& out_d_max
) {
    constexpr float kPi = 3.14159265358979323846f;
    const float aspect_ratio = cfg.aspect / (16.0f / 9.0f);
    const float s_eff = std::clamp(cfg.scale, ARC_SAFE_SCALE_MIN, ARC_SAFE_SCALE_MAX) *
                        std::min(1.0f, aspect_ratio > 0.0f ? aspect_ratio : 1.0f);
    out_w_m = cfg.base_width_m * s_eff;
    const float half_rad = cfg.half_angle_deg * (kPi / 180.0f);
    const float sin_half = std::sin(half_rad);
    out_r_scr = (sin_half > 1e-5f) ? (out_w_m / (2.0f * sin_half)) : 9.50703f;
    out_d_scr = (cfg.screen_z_m < 0.0f) ? (-cfg.screen_z_m) : std::fabs(cfg.screen_z_m);
    if (out_d_scr < 0.5f) {
        out_d_scr = 4.8f;
    }
    out_d_min = std::max(0.2f, cfg.min_safe_dist_m);
    out_d_max = std::max(out_d_min, out_d_scr - cfg.base_clearance_m);
}

static inline bool is_gate2_masked(int x, int y) {
    // Bottom 14% subtitle (y >= 77) + 2px pad => y >= 75
    // Top 4 corners 8%x10% logo (y < 9 && (x < 13 || x >= 147)) + 2px pad => y < 11 && (x < 15 || x >= 145)
    return (y >= 75) || (y < 11 && (x < 15 || x >= 145));
}

static void fill_envelope_from_v(
    ArcDisparityContext* ctx,
    const float d_quad_px[ARC_QUADRANTS],
    const float tex_ratio_quad[ARC_QUADRANTS],
    uint32_t valid_fg_pixels,
    uint8_t adversarial_suppressed,
    uint8_t scene_cut_detected,
    float diopter_rate_dps,
    ArcDisparityEnvelope* out_env
) {
    float d_scr = 0.0f, w_m = 0.0f, r_scr = 0.0f, d_min = 0.0f, d_max = 0.0f;
    compute_screen_geometry(ctx->cfg, d_scr, w_m, r_scr, d_min, d_max);

    float d_min_px_global = 0.0f;
    float v_max_global = -1.0f;
    int q_near = 0;

    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        const float v = ctx->v_cur[q];
        const float dist = 1.0f / std::max(1e-4f, v);
        out_env->d_quad_px[q] = d_quad_px[q];
        out_env->z_quad_m[q] = -dist;
        out_env->r_quad_m[q] = r_scr - (d_scr - dist);
        out_env->tex_ratio_quad[q] = tex_ratio_quad[q];

        if (d_quad_px[q] > d_min_px_global) {
            d_min_px_global = d_quad_px[q];
        }
        if (v > v_max_global) {
            v_max_global = v;
            q_near = q;
        }
    }

    out_env->d_min_px = d_min_px_global;
    out_env->z_safe_m = out_env->z_quad_m[q_near];
    out_env->r_safe_global_m = out_env->r_quad_m[q_near];
    out_env->diopter_rate_dps = diopter_rate_dps;
    out_env->valid_fg_pixels = valid_fg_pixels;
    out_env->adversarial_suppressed = adversarial_suppressed;
    out_env->scene_cut_detected = scene_cut_detected;
    out_env->reserved[0] = 0;
    out_env->reserved[1] = 0;
}

} // namespace arc_disparity_internal

extern "C" {

ArcDisparityContext* arc_disparity_create(const ArcScreenConfig* cfg) {
    auto* ctx = new (std::nothrow) ArcDisparityContext();
    if (!ctx) {
        return nullptr;
    }
    if (cfg) {
        ctx->cfg = *cfg;
    } else {
        arc_default_screen_config(&ctx->cfg);
    }
    arc_disparity_reset(ctx);
    return ctx;
}

void arc_disparity_destroy(ArcDisparityContext* ctx) {
    delete ctx;
}

void arc_disparity_reset(ArcDisparityContext* ctx) {
    if (!ctx) {
        return;
    }
    float d_scr = 0.0f, w_m = 0.0f, r_scr = 0.0f, d_min = 0.0f, d_max = 0.0f;
    arc_disparity_internal::compute_screen_geometry(ctx->cfg, d_scr, w_m, r_scr, d_min, d_max);
    const float v_base = 1.0f / d_max;
    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        ctx->v_cur[q] = v_base;
    }
    ctx->has_prev_frame = false;
    ctx->prev_luma.fill(0);
    ctx->disp_map.fill(-1.0f);
}

void arc_disparity_set_config(ArcDisparityContext* ctx, const ArcScreenConfig* cfg) {
    if (!ctx || !cfg) {
        return;
    }
    ctx->cfg = *cfg;
    float d_scr = 0.0f, w_m = 0.0f, r_scr = 0.0f, d_min = 0.0f, d_max = 0.0f;
    arc_disparity_internal::compute_screen_geometry(ctx->cfg, d_scr, w_m, r_scr, d_min, d_max);
    const float v_base = 1.0f / d_max;
    const float v_max = 1.0f / d_min;
    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        ctx->v_cur[q] = std::clamp(ctx->v_cur[q], v_base, v_max);
    }
}

void arc_disparity_get_map(const ArcDisparityContext* ctx, float* out_disp_160x90) {
    if (!ctx || !out_disp_160x90) {
        return;
    }
    std::memcpy(out_disp_160x90, ctx->disp_map.data(), ARC_ANALYZE_PIXELS * sizeof(float));
}

void arc_disparity_step(
    ArcDisparityContext* ctx,
    const uint8_t* luma_left_160x90,
    const uint8_t* luma_right_160x90,
    ArcStereoLayout layout,
    float dt_sec,
    ArcDisparityEnvelope* out_env
) {
    if (!ctx || !out_env) {
        return;
    }

    using namespace arc_disparity_internal;

    float d_scr = 0.0f, w_m = 0.0f, r_scr = 0.0f, d_min = 0.0f, d_max = 0.0f;
    compute_screen_geometry(ctx->cfg, d_scr, w_m, r_scr, d_min, d_max);
    const float v_base = 1.0f / d_max;
    const float v_max = 1.0f / d_min;
    const float dt = (dt_sec > 1e-4f && dt_sec < 0.5f) ? dt_sec : (1.0f / 90.0f);

    if (!luma_left_160x90) {
        ctx->disp_map.fill(-1.0f);
        const float zeros[ARC_QUADRANTS] = {0.0f, 0.0f, 0.0f, 0.0f};
        fill_envelope_from_v(ctx, zeros, zeros, 0, 1, 0, 0.0f, out_env);
        return;
    }

    // 1. Precompute Gate 2 exclusion mask & hard cut detection over unmasked pixels
    uint64_t sad_sum = 0;
    uint32_t sad_cnt = 0;
    for (int y = 0; y < kH; ++y) {
        const uint8_t* cur_row = luma_left_160x90 + y * kW;
        const uint8_t* prev_row = ctx->prev_luma.data() + y * kW;
        uint8_t* mask_row = ctx->masked.data() + y * kW;
        for (int x = 0; x < kW; ++x) {
            const bool excl = is_gate2_masked(x, y);
            mask_row[x] = excl ? 1u : 0u;
            if (!excl) {
                if (ctx->has_prev_frame) {
                    const int diff = static_cast<int>(cur_row[x]) - static_cast<int>(prev_row[x]);
                    sad_sum += static_cast<uint64_t>(diff < 0 ? -diff : diff);
                }
                ++sad_cnt;
            }
        }
    }
    const float mean_abs_diff = (ctx->has_prev_frame && sad_cnt > 0)
                                    ? (static_cast<float>(sad_sum) / static_cast<float>(sad_cnt))
                                    : 0.0f;
    const uint8_t scene_cut_detected = (mean_abs_diff > 25.0f) ? 1u : 0u;
    std::memcpy(ctx->prev_luma.data(), luma_left_160x90, ARC_ANALYZE_PIXELS);

    // Handle MONO or missing right eye safely
    if (layout == ARC_STEREO_MONO || !luma_right_160x90) {
        ctx->disp_map.fill(0.0f);
        for (int y = 0; y < kH; ++y) {
            for (int x = 0; x < kW; ++x) {
                if (ctx->masked[y * kW + x]) {
                    ctx->disp_map[y * kW + x] = -1.0f;
                }
            }
        }
        float max_rate = 0.0f;
        for (int q = 0; q < ARC_QUADRANTS; ++q) {
            if (!ctx->has_prev_frame) {
                ctx->v_cur[q] = v_base;
            } else {
                const float tau_far = 0.700f;
                const float alpha = 1.0f - std::exp(-dt / tau_far);
                const float v_exp = ctx->v_cur[q] + alpha * (v_base - ctx->v_cur[q]);
                const float max_slew = 0.30f * dt;
                const float dv = std::clamp(v_exp - ctx->v_cur[q], -max_slew, max_slew);
                const float v_next = std::clamp(ctx->v_cur[q] + dv, v_base, v_max);
                max_rate = std::max(max_rate, std::fabs(v_next - ctx->v_cur[q]) / dt);
                ctx->v_cur[q] = v_next;
            }
        }
        ctx->has_prev_frame = true;
        const float zeros[ARC_QUADRANTS] = {0.0f, 0.0f, 0.0f, 0.0f};
        fill_envelope_from_v(ctx, zeros, zeros, 0, 1, scene_cut_detected, max_rate, out_env);
        return;
    }

    // 2. Gate 1: Horizontal Sobel |G_x| & 3x3 local variance + dark-scene rejection
    ctx->gate1_ok.fill(0);
    for (int y = 2; y < 75; ++y) { // rows >= 75 are masked by Gate 2
        const uint8_t* r0 = luma_left_160x90 + (y - 1) * kW;
        const uint8_t* r1 = luma_left_160x90 + y * kW;
        const uint8_t* r2 = luma_left_160x90 + (y + 1) * kW;
        uint8_t* g1_row = ctx->gate1_ok.data() + y * kW;
        const uint8_t* m_row = ctx->masked.data() + y * kW;

        for (int x = 2; x < kW - 2; ++x) {
            if (m_row[x]) {
                continue;
            }
            const int gx = (-static_cast<int>(r0[x - 1]) + static_cast<int>(r0[x + 1])) +
                           2 * (-static_cast<int>(r1[x - 1]) + static_cast<int>(r1[x + 1])) +
                           (-static_cast<int>(r2[x - 1]) + static_cast<int>(r2[x + 1]));
            const int abs_gx = gx < 0 ? -gx : gx;
            if (abs_gx < 28) {
                continue;
            }
            int sum = 0;
            int sum_sq = 0;
            int max_l = 0;
            for (int dx = -1; dx <= 1; ++dx) {
                const int v0 = r0[x + dx];
                const int v1 = r1[x + dx];
                const int v2 = r2[x + dx];
                sum += v0 + v1 + v2;
                sum_sq += v0 * v0 + v1 * v1 + v2 * v2;
                max_l = std::max(max_l, std::max(v0, std::max(v1, v2)));
            }
            const int var81 = 9 * sum_sq - sum * sum; // 81 * Var(I)
            bool pass = (var81 >= 1296); // std >= 4.0
            if (max_l < 26) {
                // Dark macroblock noise rejection (e.g. s19 luma 4..22)
                pass = pass && (abs_gx >= 90) && (var81 >= 2025);
            }
            g1_row[x] = pass ? 1u : 0u;
        }
    }

    // 3. 5x5 Census Transform (SIMD) on Left and Right 160x90 luma
    compute_census_5x5_simd(luma_left_160x90, ctx->census_l.data(), kW, 0);
    compute_census_5x5_simd(
        luma_right_160x90,
        ctx->census_r_padded.data(),
        ArcDisparityContext::kCensusStrideR,
        ArcDisparityContext::kCensusPadLeft
    );

    // 4. Rolling 3x3 mask-aware Census Hamming cost aggregation + L/R matching + LRC
    ctx->disp_map.fill(-1.0f);

    uint32_t total_unmasked[ARC_QUADRANTS] = {0, 0, 0, 0};
    uint32_t textured_unmasked[ARC_QUADRANTS] = {0, 0, 0, 0};
    uint32_t fg_count[ARC_QUADRANTS] = {0, 0, 0, 0};
    uint32_t valid_fg_pixels = 0;

    for (int y = 0; y < kH; ++y) {
        for (int x = 0; x < kW; ++x) {
            if (!ctx->masked[y * kW + x]) {
                const int q = x / ArcDisparityContext::kQuadW;
                total_unmasked[q]++;
            }
        }
    }

    std::array<std::array<uint8_t, kW>, 3> row_h_cnt{};
    auto compute_row_h = [&](int ry) {
        const int slot = ry % 3;
        row_h_cnt[slot].fill(0);
        uint16_t* dst_h = ctx->row_h_cost.data() + slot * kW * kMaxDisp;
        if (ry < 2 || ry >= 75) {
            std::memset(dst_h, 0, static_cast<size_t>(kW * kMaxDisp) * sizeof(uint16_t));
            return;
        }
        const uint32_t* cl_row = ctx->census_l.data() + ry * kW;
        const uint32_t* cr_row = ctx->census_r_padded.data() +
                                 ry * ArcDisparityContext::kCensusStrideR +
                                 ArcDisparityContext::kCensusPadLeft;
        compute_row_hamming_simd(cl_row, cr_row, ctx->raw_row_cost.data());

        const uint8_t* m_row = ctx->masked.data() + ry * kW;
        std::array<uint8_t, kW> valid_col{};
        std::memset(ctx->raw_row_cost.data() + 0 * kMaxDisp, 0, 2 * kMaxDisp * sizeof(uint16_t));
        std::memset(ctx->raw_row_cost.data() + (kW - 2) * kMaxDisp, 0, 2 * kMaxDisp * sizeof(uint16_t));
        for (int x = 2; x < kW - 2; ++x) {
            if (m_row[x]) {
                std::memset(ctx->raw_row_cost.data() + x * kMaxDisp, 0, kMaxDisp * sizeof(uint16_t));
            } else {
                valid_col[x] = 1u;
            }
        }
        for (int x = 2; x < kW - 2; ++x) {
            row_h_cnt[slot][x] = static_cast<uint8_t>(valid_col[x - 1] + valid_col[x] + valid_col[x + 1]);
            const uint16_t* r_prev = ctx->raw_row_cost.data() + (x - 1) * kMaxDisp;
            const uint16_t* r_cur  = ctx->raw_row_cost.data() + x * kMaxDisp;
            const uint16_t* r_next = ctx->raw_row_cost.data() + (x + 1) * kMaxDisp;
            uint16_t* out_x = dst_h + x * kMaxDisp;
#if defined(__AVX2__)
            const __m256i v0 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(r_prev));
            const __m256i v1 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(r_cur));
            const __m256i v2 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(r_next));
            _mm256_storeu_si256(reinterpret_cast<__m256i*>(out_x), _mm256_add_epi16(_mm256_add_epi16(v0, v1), v2));
#elif defined(__aarch64__)
            const uint16x8_t a0 = vaddq_u16(vaddq_u16(vld1q_u16(r_prev), vld1q_u16(r_cur)), vld1q_u16(r_next));
            const uint16x8_t a1 = vaddq_u16(vaddq_u16(vld1q_u16(r_prev + 8), vld1q_u16(r_cur + 8)), vld1q_u16(r_next + 8));
            vst1q_u16(out_x, a0);
            vst1q_u16(out_x + 8, a1);
#else
            for (int d = 0; d < kMaxDisp; ++d) {
                out_x[d] = static_cast<uint16_t>(r_prev[d] + r_cur[d] + r_next[d]);
            }
#endif
        }
    };

    // Prime rows 1 and 2
    compute_row_h(1);
    compute_row_h(2);

    for (int y = 2; y < 75; ++y) {
        compute_row_h(y + 1);

        const uint8_t* m_row = ctx->masked.data() + y * kW;
        const uint8_t* g1_row = ctx->gate1_ok.data() + y * kW;

        const int s0 = (y - 1) % 3;
        const int s1 = y % 3;
        const int s2 = (y + 1) % 3;

        const uint16_t* h0 = ctx->row_h_cost.data() + s0 * kW * kMaxDisp;
        const uint16_t* h1 = ctx->row_h_cost.data() + s1 * kW * kMaxDisp;
        const uint16_t* h2 = ctx->row_h_cost.data() + s2 * kW * kMaxDisp;

        for (int x = 2; x < kW - 2; ++x) {
            uint16_t* agg_x = ctx->agg_row_cost.data() + x * kMaxDisp;
            if (m_row[x]) {
                for (int d = 0; d < kMaxDisp; ++d) {
                    agg_x[d] = 0x7FFFu;
                }
                continue;
            }
            const int cnt = static_cast<int>(row_h_cnt[s0][x]) +
                            static_cast<int>(row_h_cnt[s1][x]) +
                            static_cast<int>(row_h_cnt[s2][x]);
            if (cnt <= 0) {
                for (int d = 0; d < kMaxDisp; ++d) {
                    agg_x[d] = 0x7FFFu;
                }
                continue;
            }
            const uint16_t* p0 = h0 + x * kMaxDisp;
            const uint16_t* p1 = h1 + x * kMaxDisp;
            const uint16_t* p2 = h2 + x * kMaxDisp;
            if (cnt == 9) {
#if defined(__AVX2__)
                const __m256i v0 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(p0));
                const __m256i v1 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(p1));
                const __m256i v2 = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(p2));
                _mm256_storeu_si256(reinterpret_cast<__m256i*>(agg_x), _mm256_add_epi16(_mm256_add_epi16(v0, v1), v2));
#elif defined(__aarch64__)
                const uint16x8_t a0 = vaddq_u16(vaddq_u16(vld1q_u16(p0), vld1q_u16(p1)), vld1q_u16(p2));
                const uint16x8_t a1 = vaddq_u16(vaddq_u16(vld1q_u16(p0 + 8), vld1q_u16(p1 + 8)), vld1q_u16(p2 + 8));
                vst1q_u16(agg_x, a0);
                vst1q_u16(agg_x + 8, a1);
#else
                for (int d = 0; d < kMaxDisp; ++d) {
                    agg_x[d] = static_cast<uint16_t>(p0[d] + p1[d] + p2[d]);
                }
#endif
            } else {
                for (int d = 0; d < kMaxDisp; ++d) {
                    const uint32_t s = static_cast<uint32_t>(p0[d] + p1[d] + p2[d]);
                    agg_x[d] = static_cast<uint16_t>((s * 9u + static_cast<uint32_t>(cnt / 2)) / static_cast<uint32_t>(cnt));
                }
            }
        }

        // Left-to-right argmin + uniqueness + parabolic subpixel refinement
        for (int x = 2; x < kW - 2; ++x) {
            if (m_row[x]) {
                ctx->d_l_valid[x] = 0;
                continue;
            }
            const int d_max = std::min(kMaxDisp - 1, x - 2);
            const uint16_t* agg_x = ctx->agg_row_cost.data() + x * kMaxDisp;

            int d_best = 0;
            uint16_t c_best = agg_x[0];
#if defined(__AVX2__)
            if (d_max == 15) {
                const __m128i lo = _mm_loadu_si128(reinterpret_cast<const __m128i*>(agg_x));
                const __m128i hi = _mm_loadu_si128(reinterpret_cast<const __m128i*>(agg_x + 8));
                const __m128i m_lo = _mm_minpos_epu16(lo);
                const __m128i m_hi = _mm_minpos_epu16(hi);
                const uint32_t v_lo = static_cast<uint32_t>(_mm_cvtsi128_si32(m_lo));
                const uint32_t v_hi = static_cast<uint32_t>(_mm_cvtsi128_si32(m_hi));
                const uint16_t c_lo = static_cast<uint16_t>(v_lo & 0xFFFFu);
                const uint16_t c_hi = static_cast<uint16_t>(v_hi & 0xFFFFu);
                if (c_hi < c_lo) {
                    c_best = c_hi;
                    d_best = 8 + static_cast<int>((v_hi >> 16) & 7u);
                } else {
                    c_best = c_lo;
                    d_best = static_cast<int>((v_lo >> 16) & 7u);
                }
            } else
#endif
            {
                for (int d = 1; d <= d_max; ++d) {
                    if (agg_x[d] < c_best) {
                        c_best = agg_x[d];
                        d_best = d;
                    }
                }
            }

            if (c_best > 80) {
                ctx->d_l_valid[x] = 0;
                continue;
            }

            if (d_max >= 2) {
                uint16_t c_second = 0x7FFFu;
                for (int d = 0; d <= d_max; ++d) {
                    if (std::abs(d - d_best) >= 2 && agg_x[d] < c_second) {
                        c_second = agg_x[d];
                    }
                }
                if (c_second < static_cast<uint16_t>(c_best + 2)) {
                    ctx->d_l_valid[x] = 0;
                    continue;
                }
            }

            float d_sub = static_cast<float>(d_best);
            if (d_best > 0 && d_best < d_max) {
                const float c0 = static_cast<float>(agg_x[d_best - 1]);
                const float c1 = static_cast<float>(c_best);
                const float c2 = static_cast<float>(agg_x[d_best + 1]);
                const float denom = 2.0f * (c0 - 2.0f * c1 + c2);
                if (denom > 1e-6f) {
                    d_sub += std::clamp((c0 - c2) / denom, -0.5f, 0.5f);
                }
            } else if (d_best == 0 && d_max >= 2) {
                const float c0 = static_cast<float>(agg_x[0]);
                const float c1 = static_cast<float>(agg_x[1]);
                const float c2 = static_cast<float>(agg_x[2]);
                const float curv = c0 - 2.0f * c1 + c2;
                if (curv > 4.0f && c2 > c1) {
                    const float d_est = 0.5f - (c1 - c0) / curv;
                    d_sub = std::clamp(d_est, 0.0f, 0.5f);
                }
            }
            ctx->d_l_sub[x] = d_sub;
            ctx->d_l_int[x] = static_cast<uint8_t>(d_best);
            ctx->d_l_valid[x] = 1u;
        }

        // Right-to-left argmin reusing agg_row_cost[x_r + d][d] + parabolic subpixel refinement
        for (int xr = 2; xr < kW - 2; ++xr) {
            const int d_max_r = std::min(kMaxDisp - 1, (kW - 3) - xr);
            int d_best = 0;
            uint16_t c_best = ctx->agg_row_cost[(xr + 0) * kMaxDisp + 0];
            for (int d = 1; d <= d_max_r; ++d) {
                const uint16_t c = ctx->agg_row_cost[(xr + d) * kMaxDisp + d];
                if (c < c_best) {
                    c_best = c;
                    d_best = d;
                }
            }
            if (c_best > 80) {
                ctx->d_r_valid[xr] = 0;
                continue;
            }
            float d_sub = static_cast<float>(d_best);
            if (d_best > 0 && d_best < d_max_r) {
                const float c0 = static_cast<float>(ctx->agg_row_cost[(xr + d_best - 1) * kMaxDisp + (d_best - 1)]);
                const float c1 = static_cast<float>(c_best);
                const float c2 = static_cast<float>(ctx->agg_row_cost[(xr + d_best + 1) * kMaxDisp + (d_best + 1)]);
                const float denom = 2.0f * (c0 - 2.0f * c1 + c2);
                if (denom > 1e-6f) {
                    d_sub += std::clamp((c0 - c2) / denom, -0.5f, 0.5f);
                }
            } else if (d_best == 0 && d_max_r >= 2) {
                const float c0 = static_cast<float>(ctx->agg_row_cost[(xr + 0) * kMaxDisp + 0]);
                const float c1 = static_cast<float>(ctx->agg_row_cost[(xr + 1) * kMaxDisp + 1]);
                const float c2 = static_cast<float>(ctx->agg_row_cost[(xr + 2) * kMaxDisp + 2]);
                const float curv = c0 - 2.0f * c1 + c2;
                if (curv > 4.0f && c2 > c1) {
                    const float d_est = 0.5f - (c1 - c0) / curv;
                    d_sub = std::clamp(d_est, 0.0f, 0.5f);
                }
            }
            ctx->d_r_sub[xr] = d_sub;
            ctx->d_r_valid[xr] = 1u;
        }

        // Gate 1 + Gate 3 LRC + 3x3 unmasked Lucas-Kanade subpixel refinement + quadrant cluster collection
        for (int x = 2; x < kW - 2; ++x) {
            if (m_row[x] || !g1_row[x] || !ctx->d_l_valid[x]) {
                continue;
            }
            float d_l = ctx->d_l_sub[x];
            const int x_match = x - static_cast<int>(std::lround(d_l));
            if (x_match < 2 || x_match >= kW - 2 || !ctx->d_r_valid[x_match]) {
                continue;
            }
            if (std::fabs(d_l - ctx->d_r_sub[x_match]) > 1.0f) {
                continue;
            }

            const int d_best = static_cast<int>(ctx->d_l_int[x]);
            float num = 0.0f;
            float den = 0.0f;
            for (int dy = -1; dy <= 1; ++dy) {
                const int yy = y + dy;
                const uint8_t* l_yy = luma_left_160x90 + yy * kW;
                const uint8_t* r_yy = luma_right_160x90 + yy * kW;
                const uint8_t* m_yy = ctx->masked.data() + yy * kW;
                for (int dx = -1; dx <= 1; ++dx) {
                    const int xx = x + dx;
                    if (m_yy[xx]) {
                        continue;
                    }
                    const int xr = std::clamp(xx - d_best, 1, kW - 2);
                    const float gx = 0.5f * (static_cast<float>(r_yy[xr + 1]) - static_cast<float>(r_yy[xr - 1]));
                    const float diff = static_cast<float>(l_yy[xx]) - static_cast<float>(r_yy[xr]);
                    num -= gx * diff;
                    den += gx * gx;
                }
            }
            if (den >= 900.0f) {
                const float min_delta = (d_best == 0) ? 0.0f : -0.5f;
                const float delta = std::clamp(num / den, min_delta, 0.5f);
                d_l = static_cast<float>(d_best) + delta;
            }

            ctx->disp_map[y * kW + x] = d_l;
            const int q = x / ArcDisparityContext::kQuadW;
            textured_unmasked[q]++;
            if (d_l > 0.06f) {
                ctx->quad_fg_vals[q][fg_count[q]++] = d_l;
                ++valid_fg_pixels;
            }
        }
    }

    // 5. Gate 3: 4% quadrant effective texture & foreground cluster gate + 95th percentile
    float d_quad_px[ARC_QUADRANTS] = {0.0f, 0.0f, 0.0f, 0.0f};
    float tex_ratio_quad[ARC_QUADRANTS] = {0.0f, 0.0f, 0.0f, 0.0f};
    uint8_t all_suppressed = 1u;

    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        const float denom = static_cast<float>(std::max<uint32_t>(1u, total_unmasked[q]));
        const float tex_ratio = static_cast<float>(textured_unmasked[q]) / denom;
        const float fg_ratio = static_cast<float>(fg_count[q]) / denom;
        tex_ratio_quad[q] = tex_ratio;

        if (tex_ratio < ARC_MIN_QUAD_TEX_RATIO || fg_ratio < ARC_MIN_QUAD_TEX_RATIO || fg_count[q] == 0) {
            d_quad_px[q] = 0.0f;
        } else {
            all_suppressed = 0u;
            const size_t n = fg_count[q];
            const size_t idx95 = static_cast<size_t>(0.95f * static_cast<float>(n - 1));
            auto* arr = ctx->quad_fg_vals[q].data();
            std::nth_element(arr, arr + idx95, arr + n);
            d_quad_px[q] = arr[idx95];
        }
    }

    // 6. Gate 4: Diopter conversion, asymmetric hysteresis, hard cut snap & slew clamp
    const float ipd = (ctx->cfg.ipd_m > 1e-4f) ? ctx->cfg.ipd_m : ARC_IPD_M;
    float max_diopter_rate = 0.0f;

    for (int q = 0; q < ARC_QUADRANTS; ++q) {
        const float dX_q = d_quad_px[q] * (w_m / static_cast<float>(kW));
        const float d_fg_q = d_scr / (1.0f + dX_q / ipd);
        const float d_target_q = std::clamp(d_fg_q - ctx->cfg.base_clearance_m, d_min, d_max);
        const float v_target_q = 1.0f / d_target_q;

        if (!ctx->has_prev_frame) {
            ctx->v_cur[q] = v_target_q;
        } else if (scene_cut_detected && v_target_q > ctx->v_cur[q]) {
            // Near-only safety snap on hard cut
            const float v_next = std::clamp(v_target_q, v_base, v_max);
            max_diopter_rate = std::max(max_diopter_rate, std::fabs(v_next - ctx->v_cur[q]) / dt);
            ctx->v_cur[q] = v_next;
        } else {
            constexpr float kTauNear = 0.015f; // <= 0.080 s
            constexpr float kTauFar = 0.700f;  // >= 0.600 s
            const float tau = (v_target_q > ctx->v_cur[q]) ? kTauNear : kTauFar;
            const float alpha = 1.0f - std::exp(-dt / tau);
            const float v_exp = ctx->v_cur[q] + alpha * (v_target_q - ctx->v_cur[q]);
            const float max_slew = 0.30f * dt; // <= 0.30 D/s inside <= 0.35 D/s gate
            const float dv = std::clamp(v_exp - ctx->v_cur[q], -max_slew, max_slew);
            const float v_next = std::clamp(ctx->v_cur[q] + dv, v_base, v_max);
            max_diopter_rate = std::max(max_diopter_rate, std::fabs(v_next - ctx->v_cur[q]) / dt);
            ctx->v_cur[q] = v_next;
        }
    }

    ctx->has_prev_frame = true;
    fill_envelope_from_v(
        ctx,
        d_quad_px,
        tex_ratio_quad,
        valid_fg_pixels,
        all_suppressed,
        scene_cut_detected,
        max_diopter_rate,
        out_env
    );
}

} // extern "C"
