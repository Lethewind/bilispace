#pragma once

#include "arcdanmaku_abi.h"
#include <array>
#include <cstdint>

struct ArcDisparityContext {
    ArcScreenConfig cfg{};
    bool has_prev_frame = false;
    float v_cur[ARC_QUADRANTS]{};

    std::array<uint8_t, ARC_ANALYZE_PIXELS> prev_luma{};
    std::array<float, ARC_ANALYZE_PIXELS> disp_map{};

    // Preallocated scratch buffers (zero heap allocation in arc_disparity_step)
    std::array<uint32_t, ARC_ANALYZE_PIXELS> census_l{};
    // Padded left/right by 16 pixels per row so [x - 15 .. x] is always in-bounds
    static constexpr int kCensusStrideR = ARC_ANALYZE_W + 32;
    static constexpr int kCensusPadLeft = 16;
    std::array<uint32_t, ARC_ANALYZE_H * kCensusStrideR> census_r_padded{};

    std::array<uint8_t, ARC_ANALYZE_PIXELS> masked{};
    std::array<uint8_t, ARC_ANALYZE_PIXELS> gate1_ok{};

    // 3-row ring buffer for horizontal 3-tap summed costs (16 disparities x 160 cols)
    static constexpr int kMaxDisp = 16;
    std::array<uint16_t, 3 * ARC_ANALYZE_W * kMaxDisp> row_h_cost{};
    std::array<uint16_t, ARC_ANALYZE_W * kMaxDisp> raw_row_cost{};
    std::array<uint16_t, ARC_ANALYZE_W * kMaxDisp> agg_row_cost{};

    std::array<float, ARC_ANALYZE_W> d_l_sub{};
    std::array<uint8_t, ARC_ANALYZE_W> d_l_int{};
    std::array<uint8_t, ARC_ANALYZE_W> d_l_valid{};

    std::array<float, ARC_ANALYZE_W> d_r_sub{};
    std::array<uint8_t, ARC_ANALYZE_W> d_r_valid{};

    // Per-quadrant preallocated foreground disparity storage for O(N) 90th percentile
    static constexpr int kQuadW = ARC_ANALYZE_W / ARC_QUADRANTS; // 40
    static constexpr int kMaxQuadPixels = kQuadW * ARC_ANALYZE_H; // 3600
    std::array<std::array<float, kMaxQuadPixels>, ARC_QUADRANTS> quad_fg_vals{};
};

namespace arc_disparity_internal {

void compute_census_5x5_scalar(const uint8_t* luma, uint32_t* out_census, int stride_out, int pad_left);
void compute_census_5x5_simd(const uint8_t* luma, uint32_t* out_census, int stride_out, int pad_left);

void compute_row_hamming_scalar(
    const uint32_t* census_l_row,
    const uint32_t* census_r_row_padded,
    uint16_t* out_raw_row_cost
);

void compute_row_hamming_simd(
    const uint32_t* census_l_row,
    const uint32_t* census_r_row_padded,
    uint16_t* out_raw_row_cost
);

} // namespace arc_disparity_internal
