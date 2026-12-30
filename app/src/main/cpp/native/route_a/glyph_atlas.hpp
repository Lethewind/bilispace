#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#if defined(__x86_64__) || defined(_M_X64)
#include <immintrin.h>
#endif

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#endif

namespace arcdanmaku {

// Zero-dependency offline stroked glyph rasterizer + preallocated LRU RGBA8888 atlas.
// All dynamic memory is allocated once in init(); lookup/rasterize/blit allocate zero heap memory.
class GlyphAtlas {
public:
    static constexpr int32_t kCellW = 20;      // 15px glyph core + padding for 1.5px stroke
    static constexpr int32_t kCellH = 28;      // 21px glyph core + padding for 1.5px stroke
    static constexpr int32_t kAdvanceX = 16;   // Horizontal advance per glyph at scale 1.0
    static constexpr int32_t kGridCols = 32;
    static constexpr int32_t kGridRows = 32;
    static constexpr int32_t kCapacity = kGridCols * kGridRows; // 1024 slots
    static constexpr int32_t kHashCap = 4096;                   // Power of 2, load <= 0.25
    static constexpr int32_t kAtlasW = kGridCols * kCellW;      // 640
    static constexpr int32_t kAtlasH = kGridRows * kCellH;      // 896

    struct Key {
        uint32_t codepoint;
        uint32_t color_argb;
        uint8_t size_bucket;
        uint8_t pad[3];

        bool operator==(const Key& o) const noexcept {
            return codepoint == o.codepoint && color_argb == o.color_argb && size_bucket == o.size_bucket;
        }
    };

    struct GlyphSlot {
        Key key{};
        uint16_t atlas_x = 0;
        uint16_t atlas_y = 0;
        uint8_t adv_px = kAdvanceX;
        uint8_t used = 0;
        int16_t prev = -1;
        int16_t next = -1;
    };

    GlyphAtlas() = default;
    ~GlyphAtlas() { destroy(); }

    GlyphAtlas(const GlyphAtlas&) = delete;
    GlyphAtlas& operator=(const GlyphAtlas&) = delete;

    bool init() noexcept {
        destroy();
        const size_t pixel_bytes = static_cast<size_t>(kAtlasW) * static_cast<size_t>(kAtlasH) * 4u;
        atlas_rgba_ = static_cast<uint8_t*>(aligned_alloc_32(pixel_bytes));
        slots_ = static_cast<GlyphSlot*>(std::calloc(kCapacity, sizeof(GlyphSlot)));
        hash_table_ = static_cast<int32_t*>(std::malloc(static_cast<size_t>(kHashCap) * sizeof(int32_t)));
        if (!atlas_rgba_ || !slots_ || !hash_table_) {
            destroy();
            return false;
        }
        std::memset(atlas_rgba_, 0, pixel_bytes);
        reset();
        return true;
    }

    void destroy() noexcept {
        if (atlas_rgba_) {
            std::free(atlas_rgba_);
            atlas_rgba_ = nullptr;
        }
        if (slots_) {
            std::free(slots_);
            slots_ = nullptr;
        }
        if (hash_table_) {
            std::free(hash_table_);
            hash_table_ = nullptr;
        }
        lru_head_ = -1;
        lru_tail_ = -1;
        count_ = 0;
    }

    void reset() noexcept {
        if (!slots_ || !hash_table_) return;
        for (int32_t i = 0; i < kHashCap; ++i) {
            hash_table_[i] = -1;
        }
        for (int32_t i = 0; i < kCapacity; ++i) {
            slots_[i] = GlyphSlot{};
            slots_[i].atlas_x = static_cast<uint16_t>((i % kGridCols) * kCellW);
            slots_[i].atlas_y = static_cast<uint16_t>((i / kGridCols) * kCellH);
        }
        lru_head_ = -1;
        lru_tail_ = -1;
        count_ = 0;
    }

    // Lookup or rasterize into the preallocated atlas without any heap allocation.
    const GlyphSlot* get_or_rasterize(uint32_t codepoint, uint32_t color_argb, float font_scale) noexcept {
        const uint8_t bucket = (font_scale < 0.85f) ? 0u : ((font_scale > 1.20f) ? 2u : 1u);
        const Key key{codepoint, color_argb, bucket, {0, 0, 0}};
        const uint32_t h = hash_key(key);

        uint32_t idx = h & (kHashCap - 1u);
        while (hash_table_[idx] >= 0) {
            const int32_t slot_idx = hash_table_[idx];
            if (slots_[slot_idx].key == key) {
                touch_lru(slot_idx);
                return &slots_[slot_idx];
            }
            idx = (idx + 1u) & (kHashCap - 1u);
        }

        // Cache miss: allocate free slot or evict LRU tail
        int32_t slot_idx = -1;
        if (count_ < kCapacity) {
            slot_idx = count_++;
        } else {
            slot_idx = lru_tail_;
            erase_hash(slots_[slot_idx].key);
            unlink_lru(slot_idx);
        }

        GlyphSlot& slot = slots_[slot_idx];
        slot.key = key;
        slot.used = 1;
        slot.adv_px = rasterize_glyph(codepoint, color_argb, bucket, slot.atlas_x, slot.atlas_y);

        // Insert into open-addressed hash table at first empty slot
        uint32_t ins = h & (kHashCap - 1u);
        while (hash_table_[ins] >= 0) {
            ins = (ins + 1u) & (kHashCap - 1u);
        }
        hash_table_[ins] = slot_idx;
        push_front_lru(slot_idx);
        return &slot;
    }

    const uint8_t* atlas_rgba() const noexcept { return atlas_rgba_; }
    int32_t atlas_width() const noexcept { return kAtlasW; }
    int32_t atlas_height() const noexcept { return kAtlasH; }
    int32_t resident_count() const noexcept { return count_; }

    static uint32_t next_utf8(const char*& p, const char* end) noexcept {
        if (p >= end) return 0;
        const uint8_t b0 = static_cast<uint8_t>(*p++);
        if ((b0 & 0x80u) == 0) return b0;
        if ((b0 & 0xE0u) == 0xC0u && p < end) {
            const uint8_t b1 = static_cast<uint8_t>(*p++);
            if ((b1 & 0xC0u) == 0x80u) return ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
        } else if ((b0 & 0xF0u) == 0xE0u && p + 1 < end) {
            const uint8_t b1 = static_cast<uint8_t>(p[0]);
            const uint8_t b2 = static_cast<uint8_t>(p[1]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
                p += 2;
                return ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
            }
        } else if ((b0 & 0xF8u) == 0xF0u && p + 2 < end) {
            const uint8_t b1 = static_cast<uint8_t>(p[0]);
            const uint8_t b2 = static_cast<uint8_t>(p[1]);
            const uint8_t b3 = static_cast<uint8_t>(p[2]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
                p += 3;
                return ((b0 & 0x07u) << 18) | ((b1 & 0x3Fu) << 12) | ((b2 & 0x3Fu) << 6) | (b3 & 0x3Fu);
            }
        }
        return static_cast<uint32_t>('?');
    }

    // SIMD (AVX2 on x86_64, NEON on aarch64) premultiplied SRC_OVER blit of one cell
    void blit_slot(
        uint8_t* dst_rgba,
        int32_t dst_w,
        int32_t dst_h,
        int32_t dst_x,
        int32_t dst_y,
        const GlyphSlot* slot
    ) const noexcept {
        if (!slot || !dst_rgba || !atlas_rgba_) return;

        int32_t x0 = dst_x;
        int32_t y0 = dst_y;
        int32_t x1 = dst_x + kCellW;
        int32_t y1 = dst_y + kCellH;
        if (x1 <= 0 || y1 <= 0 || x0 >= dst_w || y0 >= dst_h) return;

        int32_t sx0 = 0;
        int32_t sy0 = 0;
        if (x0 < 0) { sx0 = -x0; x0 = 0; }
        if (y0 < 0) { sy0 = -y0; y0 = 0; }
        if (x1 > dst_w) x1 = dst_w;
        if (y1 > dst_h) y1 = dst_h;
        const int32_t copy_w = x1 - x0;
        const int32_t copy_h = y1 - y0;
        if (copy_w <= 0 || copy_h <= 0) return;

        const int32_t src_stride = kAtlasW * 4;
        const int32_t dst_stride = dst_w * 4;
        const uint8_t* src_row = atlas_rgba_ + (slot->atlas_y + sy0) * src_stride + (slot->atlas_x + sx0) * 4;
        uint8_t* dst_row = dst_rgba + y0 * dst_stride + x0 * 4;

        for (int32_t row = 0; row < copy_h; ++row) {
            blend_row_simd(dst_row, src_row, copy_w);
            src_row += src_stride;
            dst_row += dst_stride;
        }
    }

    int32_t blit_utf8_string(
        uint8_t* dst_rgba,
        int32_t dst_w,
        int32_t dst_h,
        int32_t start_x,
        int32_t start_y,
        const char* utf8,
        uint16_t text_len,
        uint32_t color_argb,
        float font_scale
    ) noexcept {
        if (!utf8 || text_len == 0) return 0;
        const char* p = utf8;
        const char* end = utf8 + text_len;
        int32_t pen_x = start_x;
        while (p < end) {
            const uint32_t cp = next_utf8(p, end);
            if (cp == 0) break;
            const GlyphSlot* slot = get_or_rasterize(cp, color_argb, font_scale);
            if (slot) {
                if (cp != ' ') {
                    blit_slot(dst_rgba, dst_w, dst_h, pen_x, start_y, slot);
                }
                pen_x += slot->adv_px;
            }
        }
        return pen_x - start_x;
    }

    static void clear_rect_simd(
        uint8_t* rgba,
        int32_t tex_w,
        int32_t tex_h,
        int32_t x0,
        int32_t y0,
        int32_t x1,
        int32_t y1
    ) noexcept {
        if (!rgba) return;
        x0 = std::max<int32_t>(0, x0);
        y0 = std::max<int32_t>(0, y0);
        x1 = std::min<int32_t>(tex_w, x1);
        y1 = std::min<int32_t>(tex_h, y1);
        if (x0 >= x1 || y0 >= y1) return;
        const size_t row_bytes = static_cast<size_t>(x1 - x0) * 4u;
        const size_t stride = static_cast<size_t>(tex_w) * 4u;
        uint8_t* ptr = rgba + static_cast<size_t>(y0) * stride + static_cast<size_t>(x0) * 4u;
        for (int32_t y = y0; y < y1; ++y) {
            std::memset(ptr, 0, row_bytes);
            ptr += stride;
        }
    }

    static void fill_solid_rect_blend(
        uint8_t* rgba,
        int32_t tex_w,
        int32_t tex_h,
        int32_t x0,
        int32_t y0,
        int32_t x1,
        int32_t y1,
        uint8_t sr,
        uint8_t sg,
        uint8_t sb,
        uint8_t sa
    ) noexcept {
        if (!rgba || sa == 0) return;
        x0 = std::max<int32_t>(0, x0);
        y0 = std::max<int32_t>(0, y0);
        x1 = std::min<int32_t>(tex_w, x1);
        y1 = std::min<int32_t>(tex_h, y1);
        if (x0 >= x1 || y0 >= y1) return;
        const uint32_t pr = (static_cast<uint32_t>(sr) * sa + 127u) / 255u;
        const uint32_t pg = (static_cast<uint32_t>(sg) * sa + 127u) / 255u;
        const uint32_t pb = (static_cast<uint32_t>(sb) * sa + 127u) / 255u;
        const uint32_t inv_a = 255u - sa;
        const size_t stride = static_cast<size_t>(tex_w) * 4u;
        for (int32_t y = y0; y < y1; ++y) {
            uint8_t* p = rgba + static_cast<size_t>(y) * stride + static_cast<size_t>(x0) * 4u;
            for (int32_t x = x0; x < x1; ++x) {
                const uint32_t dr = (p[0] * inv_a + 128u);
                const uint32_t dg = (p[1] * inv_a + 128u);
                const uint32_t db = (p[2] * inv_a + 128u);
                const uint32_t da = (p[3] * inv_a + 128u);
                p[0] = static_cast<uint8_t>(std::min<uint32_t>(255u, pr + ((dr + (dr >> 8)) >> 8)));
                p[1] = static_cast<uint8_t>(std::min<uint32_t>(255u, pg + ((dg + (dg >> 8)) >> 8)));
                p[2] = static_cast<uint8_t>(std::min<uint32_t>(255u, pb + ((db + (db >> 8)) >> 8)));
                p[3] = static_cast<uint8_t>(std::min<uint32_t>(255u, sa + ((da + (da >> 8)) >> 8)));
                p += 4;
            }
        }
    }

    static void* aligned_alloc_32(size_t bytes) noexcept {
        const size_t rounded = (bytes + 31u) & ~size_t(31u);
        void* p = nullptr;
        if (posix_memalign(&p, 32, rounded) == 0) return p;
        return nullptr;
    }

private:
    uint8_t* atlas_rgba_ = nullptr;
    GlyphSlot* slots_ = nullptr;
    int32_t* hash_table_ = nullptr;
    int32_t lru_head_ = -1;
    int32_t lru_tail_ = -1;
    int32_t count_ = 0;

    static uint32_t hash_key(const Key& k) noexcept {
        uint64_t x = (static_cast<uint64_t>(k.codepoint) << 32) | k.color_argb;
        x ^= static_cast<uint64_t>(k.size_bucket) * 0x9e3779b97f4a7c15ULL;
        x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ULL;
        x = (x ^ (x >> 27)) * 0x94d049bb133111ebULL;
        return static_cast<uint32_t>(x ^ (x >> 31));
    }

    void unlink_lru(int32_t idx) noexcept {
        const int16_t p = slots_[idx].prev;
        const int16_t n = slots_[idx].next;
        if (p >= 0) slots_[p].next = n; else lru_head_ = n;
        if (n >= 0) slots_[n].prev = p; else lru_tail_ = p;
        slots_[idx].prev = -1;
        slots_[idx].next = -1;
    }

    void push_front_lru(int32_t idx) noexcept {
        slots_[idx].prev = -1;
        slots_[idx].next = static_cast<int16_t>(lru_head_);
        if (lru_head_ >= 0) slots_[lru_head_].prev = static_cast<int16_t>(idx);
        lru_head_ = idx;
        if (lru_tail_ < 0) lru_tail_ = idx;
    }

    void touch_lru(int32_t idx) noexcept {
        if (idx == lru_head_) return;
        unlink_lru(idx);
        push_front_lru(idx);
    }

    // Open-addressing backward-shift deletion (no tombstones needed).
    void erase_hash(const Key& k) noexcept {
        const uint32_t mask = static_cast<uint32_t>(kHashCap - 1);
        uint32_t pos = hash_key(k) & mask;
        while (hash_table_[pos] >= 0) {
            if (slots_[hash_table_[pos]].key == k) break;
            pos = (pos + 1u) & mask;
        }
        if (hash_table_[pos] < 0) return;

        uint32_t empty = pos;
        uint32_t cur = (empty + 1u) & mask;
        while (hash_table_[cur] >= 0) {
            const uint32_t home = hash_key(slots_[hash_table_[cur]].key) & mask;
            const bool should_shift = (empty < cur)
                ? (home <= empty || home > cur)
                : (home <= empty && home > cur);
            if (should_shift) {
                hash_table_[empty] = hash_table_[cur];
                empty = cur;
            }
            cur = (cur + 1u) & mask;
        }
        hash_table_[empty] = -1;
    }

    static inline void blend_row_simd(uint8_t* dst, const uint8_t* src, int32_t pixels) noexcept {
        int32_t x = 0;
#if defined(__AVX2__)
        const __m256i zero = _mm256_setzero_si256();
        const __m256i all_255 = _mm256_set1_epi8(static_cast<char>(0xFF));
        const __m256i c_128 = _mm256_set1_epi16(128);
        const __m256i alpha_shuf = _mm256_setr_epi8(
            3, 3, 3, 3, 7, 7, 7, 7, 11, 11, 11, 11, 15, 15, 15, 15,
            3, 3, 3, 3, 7, 7, 7, 7, 11, 11, 11, 11, 15, 15, 15, 15
        );
        const __m256i alpha_mask = _mm256_set1_epi32(static_cast<int>(0xFF000000u));
        for (; x + 8 <= pixels; x += 8) {
            const __m256i s = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(src + x * 4));
            if (_mm256_testz_si256(s, alpha_mask)) continue;
            const __m256i d = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(dst + x * 4));
            const __m256i sa = _mm256_shuffle_epi8(s, alpha_shuf);
            const __m256i inv_a = _mm256_sub_epi8(all_255, sa);

            const __m256i d_lo = _mm256_unpacklo_epi8(d, zero);
            const __m256i d_hi = _mm256_unpackhi_epi8(d, zero);
            const __m256i inv_lo = _mm256_unpacklo_epi8(inv_a, zero);
            const __m256i inv_hi = _mm256_unpackhi_epi8(inv_a, zero);

            __m256i t_lo = _mm256_add_epi16(_mm256_mullo_epi16(d_lo, inv_lo), c_128);
            __m256i t_hi = _mm256_add_epi16(_mm256_mullo_epi16(d_hi, inv_hi), c_128);
            t_lo = _mm256_srli_epi16(_mm256_add_epi16(t_lo, _mm256_srli_epi16(t_lo, 8)), 8);
            t_hi = _mm256_srli_epi16(_mm256_add_epi16(t_hi, _mm256_srli_epi16(t_hi, 8)), 8);

            const __m256i att = _mm256_packus_epi16(t_lo, t_hi);
            const __m256i out = _mm256_adds_epu8(s, att);
            _mm256_storeu_si256(reinterpret_cast<__m256i*>(dst + x * 4), out);
        }
#elif defined(__aarch64__) || defined(_M_ARM64)
        const uint8x16_t all_255 = vdupq_n_u8(255);
        const uint16x8_t c_128 = vdupq_n_u16(128);
        static const uint8_t kAlphaIdx[16] = {3, 3, 3, 3, 7, 7, 7, 7, 11, 11, 11, 11, 15, 15, 15, 15};
        const uint8x16_t alpha_idx = vld1q_u8(kAlphaIdx);
        for (; x + 4 <= pixels; x += 4) {
            const uint8x16_t s = vld1q_u8(src + x * 4);
            const uint8x16_t sa = vqtbl1q_u8(s, alpha_idx);
            if (vmaxvq_u8(sa) == 0) continue;
            const uint8x16_t d = vld1q_u8(dst + x * 4);
            const uint8x16_t inv_a = vsubq_u8(all_255, sa);

            uint16x8_t t_lo = vmlal_u8(c_128, vget_low_u8(d), vget_low_u8(inv_a));
            uint16x8_t t_hi = vmlal_high_u8(c_128, d, inv_a);
            t_lo = vshrq_n_u16(vaddq_u16(t_lo, vshrq_n_u16(t_lo, 8)), 8);
            t_hi = vshrq_n_u16(vaddq_u16(t_hi, vshrq_n_u16(t_hi, 8)), 8);

            const uint8x16_t att = vcombine_u8(vqmovn_u16(t_lo), vqmovn_u16(t_hi));
            const uint8x16_t out = vqaddq_u8(s, att);
            vst1q_u8(dst + x * 4, out);
        }
#endif
        for (; x < pixels; ++x) {
            const uint8_t* sp = src + x * 4;
            const uint32_t sa = sp[3];
            if (sa == 0) continue;
            uint8_t* dp = dst + x * 4;
            if (sa == 255) {
                dp[0] = sp[0];
                dp[1] = sp[1];
                dp[2] = sp[2];
                dp[3] = 255;
                continue;
            }
            const uint32_t inv_a = 255u - sa;
            const uint32_t t0 = dp[0] * inv_a + 128u;
            const uint32_t t1 = dp[1] * inv_a + 128u;
            const uint32_t t2 = dp[2] * inv_a + 128u;
            const uint32_t t3 = dp[3] * inv_a + 128u;
            dp[0] = static_cast<uint8_t>(std::min<uint32_t>(255u, sp[0] + ((t0 + (t0 >> 8)) >> 8)));
            dp[1] = static_cast<uint8_t>(std::min<uint32_t>(255u, sp[1] + ((t1 + (t1 >> 8)) >> 8)));
            dp[2] = static_cast<uint8_t>(std::min<uint32_t>(255u, sp[2] + ((t2 + (t2 >> 8)) >> 8)));
            dp[3] = static_cast<uint8_t>(std::min<uint32_t>(255u, sa + ((t3 + (t3 >> 8)) >> 8)));
        }
    }

    // Compact 5x7 ASCII bitmap rows for 0x20..0x7E (MSB=leftmost pixel in bits 4..0)
    static const uint8_t* ascii_5x7(uint32_t cp) noexcept {
        static constexpr uint8_t kFont[95][7] = {
            {0x00,0x00,0x00,0x00,0x00,0x00,0x00}, // ' '
            {0x04,0x04,0x04,0x04,0x04,0x00,0x04}, // '!'
            {0x0A,0x0A,0x0A,0x00,0x00,0x00,0x00}, // '"'
            {0x0A,0x0A,0x1F,0x0A,0x1F,0x0A,0x0A}, // '#'
            {0x04,0x0F,0x14,0x0E,0x05,0x1E,0x04}, // '$'
            {0x18,0x19,0x02,0x04,0x08,0x13,0x03}, // '%'
            {0x0C,0x12,0x14,0x08,0x15,0x12,0x0D}, // '&'
            {0x06,0x04,0x08,0x00,0x00,0x00,0x00}, // '''
            {0x02,0x04,0x08,0x08,0x08,0x04,0x02}, // '('
            {0x08,0x04,0x02,0x02,0x02,0x04,0x08}, // ')'
            {0x00,0x04,0x15,0x0E,0x15,0x04,0x00}, // '*'
            {0x00,0x04,0x04,0x1F,0x04,0x04,0x00}, // '+'
            {0x00,0x00,0x00,0x00,0x06,0x04,0x08}, // ','
            {0x00,0x00,0x00,0x1F,0x00,0x00,0x00}, // '-'
            {0x00,0x00,0x00,0x00,0x00,0x06,0x06}, // '.'
            {0x01,0x01,0x02,0x04,0x08,0x10,0x10}, // '/'
            {0x0E,0x11,0x13,0x15,0x19,0x11,0x0E}, // '0'
            {0x04,0x0C,0x04,0x04,0x04,0x04,0x0E}, // '1'
            {0x0E,0x11,0x01,0x02,0x04,0x08,0x1F}, // '2'
            {0x1F,0x02,0x04,0x02,0x01,0x11,0x0E}, // '3'
            {0x02,0x06,0x0A,0x12,0x1F,0x02,0x02}, // '4'
            {0x1F,0x10,0x1E,0x01,0x01,0x11,0x0E}, // '5'
            {0x06,0x08,0x10,0x1E,0x11,0x11,0x0E}, // '6'
            {0x1F,0x01,0x02,0x04,0x08,0x08,0x08}, // '7'
            {0x0E,0x11,0x11,0x0E,0x11,0x11,0x0E}, // '8'
            {0x0E,0x11,0x11,0x0F,0x01,0x02,0x0C}, // '9'
            {0x00,0x06,0x06,0x00,0x06,0x06,0x00}, // ':'
            {0x00,0x06,0x06,0x00,0x06,0x04,0x08}, // ';'
            {0x02,0x04,0x08,0x10,0x08,0x04,0x02}, // '<'
            {0x00,0x00,0x1F,0x00,0x1F,0x00,0x00}, // '='
            {0x08,0x04,0x02,0x01,0x02,0x04,0x08}, // '>'
            {0x0E,0x11,0x01,0x02,0x04,0x00,0x04}, // '?'
            {0x0E,0x11,0x17,0x15,0x17,0x10,0x0E}, // '@'
            {0x0E,0x11,0x11,0x1F,0x11,0x11,0x11}, // 'A'
            {0x1E,0x11,0x11,0x1E,0x11,0x11,0x1E}, // 'B'
            {0x0E,0x11,0x10,0x10,0x10,0x11,0x0E}, // 'C'
            {0x1C,0x12,0x11,0x11,0x11,0x12,0x1C}, // 'D'
            {0x1F,0x10,0x10,0x1E,0x10,0x10,0x1F}, // 'E'
            {0x1F,0x10,0x10,0x1E,0x10,0x10,0x10}, // 'F'
            {0x0E,0x11,0x10,0x17,0x11,0x11,0x0F}, // 'G'
            {0x11,0x11,0x11,0x1F,0x11,0x11,0x11}, // 'H'
            {0x0E,0x04,0x04,0x04,0x04,0x04,0x0E}, // 'I'
            {0x07,0x02,0x02,0x02,0x02,0x12,0x0C}, // 'J'
            {0x11,0x12,0x14,0x18,0x14,0x12,0x11}, // 'K'
            {0x10,0x10,0x10,0x10,0x10,0x10,0x1F}, // 'L'
            {0x11,0x1B,0x15,0x15,0x11,0x11,0x11}, // 'M'
            {0x11,0x11,0x19,0x15,0x13,0x11,0x11}, // 'N'
            {0x0E,0x11,0x11,0x11,0x11,0x11,0x0E}, // 'O'
            {0x1E,0x11,0x11,0x1E,0x10,0x10,0x10}, // 'P'
            {0x0E,0x11,0x11,0x11,0x15,0x12,0x0D}, // 'Q'
            {0x1E,0x11,0x11,0x1E,0x14,0x12,0x11}, // 'R'
            {0x0F,0x10,0x10,0x0E,0x01,0x01,0x1E}, // 'S'
            {0x1F,0x04,0x04,0x04,0x04,0x04,0x04}, // 'T'
            {0x11,0x11,0x11,0x11,0x11,0x11,0x0E}, // 'U'
            {0x11,0x11,0x11,0x11,0x11,0x0A,0x04}, // 'V'
            {0x11,0x11,0x11,0x15,0x15,0x1B,0x11}, // 'W'
            {0x11,0x11,0x0A,0x04,0x0A,0x11,0x11}, // 'X'
            {0x11,0x11,0x0A,0x04,0x04,0x04,0x04}, // 'Y'
            {0x1F,0x01,0x02,0x04,0x08,0x10,0x1F}, // 'Z'
            {0x0E,0x08,0x08,0x08,0x08,0x08,0x0E}, // '['
            {0x10,0x10,0x08,0x04,0x02,0x01,0x01}, // '\'
            {0x0E,0x02,0x02,0x02,0x02,0x02,0x0E}, // ']'
            {0x04,0x0A,0x11,0x00,0x00,0x00,0x00}, // '^'
            {0x00,0x00,0x00,0x00,0x00,0x00,0x1F}, // '_'
            {0x08,0x04,0x02,0x00,0x00,0x00,0x00}, // '`'
            {0x00,0x00,0x0E,0x01,0x0F,0x11,0x0F}, // 'a'
            {0x10,0x10,0x16,0x19,0x11,0x11,0x1E}, // 'b'
            {0x00,0x00,0x0E,0x10,0x10,0x11,0x0E}, // 'c'
            {0x01,0x01,0x0D,0x13,0x11,0x11,0x0F}, // 'd'
            {0x00,0x00,0x0E,0x11,0x1F,0x10,0x0E}, // 'e'
            {0x06,0x09,0x08,0x1C,0x08,0x08,0x08}, // 'f'
            {0x00,0x0F,0x11,0x11,0x0F,0x01,0x0E}, // 'g'
            {0x10,0x10,0x16,0x19,0x11,0x11,0x11}, // 'h'
            {0x04,0x00,0x0C,0x04,0x04,0x04,0x0E}, // 'i'
            {0x02,0x00,0x06,0x02,0x02,0x12,0x0C}, // 'j'
            {0x10,0x10,0x12,0x14,0x18,0x14,0x12}, // 'k'
            {0x0C,0x04,0x04,0x04,0x04,0x04,0x0E}, // 'l'
            {0x00,0x00,0x1A,0x15,0x15,0x11,0x11}, // 'm'
            {0x00,0x00,0x16,0x19,0x11,0x11,0x11}, // 'n'
            {0x00,0x00,0x0E,0x11,0x11,0x11,0x0E}, // 'o'
            {0x00,0x00,0x1E,0x11,0x1E,0x10,0x10}, // 'p'
            {0x00,0x00,0x0D,0x13,0x0F,0x01,0x01}, // 'q'
            {0x00,0x00,0x16,0x19,0x10,0x10,0x10}, // 'r'
            {0x00,0x00,0x0E,0x10,0x0E,0x01,0x1E}, // 's'
            {0x08,0x08,0x1C,0x08,0x08,0x09,0x06}, // 't'
            {0x00,0x00,0x11,0x11,0x11,0x13,0x0D}, // 'u'
            {0x00,0x00,0x11,0x11,0x11,0x0A,0x04}, // 'v'
            {0x00,0x00,0x11,0x11,0x15,0x15,0x0A}, // 'w'
            {0x00,0x00,0x11,0x0A,0x04,0x0A,0x11}, // 'x'
            {0x00,0x00,0x11,0x11,0x0F,0x01,0x0E}, // 'y'
            {0x00,0x00,0x1F,0x02,0x04,0x08,0x1F}, // 'z'
            {0x02,0x04,0x04,0x08,0x04,0x04,0x02}, // '{'
            {0x04,0x04,0x04,0x04,0x04,0x04,0x04}, // '|'
            {0x08,0x04,0x04,0x02,0x04,0x04,0x08}, // '}'
            {0x00,0x08,0x15,0x02,0x00,0x00,0x00}, // '~'
        };
        if (cp < 0x20u || cp > 0x7Eu) return nullptr;
        return kFont[cp - 0x20u];
    }

    static uint32_t splitmix32(uint32_t x) noexcept {
        x += 0x9e3779b9u;
        x = (x ^ (x >> 16)) * 0x85ebca6bu;
        x = (x ^ (x >> 13)) * 0xc2b2ae35u;
        return x ^ (x >> 16);
    }

    uint8_t rasterize_glyph(
        uint32_t cp,
        uint32_t color_argb,
        uint8_t size_bucket,
        uint16_t atlas_x,
        uint16_t atlas_y
    ) noexcept {
        uint8_t mask[kCellH][kCellW]{};
        const int32_t px_scale = (size_bucket == 0) ? 2 : 3;
        const int32_t ox = (size_bucket == 0) ? 4 : 2;
        const int32_t oy = (size_bucket == 0) ? 6 : 3;
        uint8_t adv = (size_bucket == 0) ? 12 : (size_bucket == 2 ? 18 : kAdvanceX);

        const uint8_t* bmp = ascii_5x7(cp);
        if (bmp) {
            for (int32_t r = 0; r < 7; ++r) {
                const uint8_t row_bits = bmp[r];
                for (int32_t c = 0; c < 5; ++c) {
                    if ((row_bits & (1u << (4 - c))) == 0) continue;
                    const int32_t bx = ox + c * px_scale;
                    const int32_t by = oy + r * px_scale;
                    for (int32_t dy = 0; dy < px_scale; ++dy) {
                        for (int32_t dx = 0; dx < px_scale; ++dx) {
                            const int32_t xx = bx + dx;
                            const int32_t yy = by + dy;
                            if (xx >= 2 && xx < kCellW - 2 && yy >= 2 && yy < kCellH - 2) {
                                mask[yy][xx] = 1;
                            }
                        }
                    }
                }
            }
        } else {
            // Deterministic CJK / non-ASCII stroke pattern on a 15x21 grid inside 20x28 cell
            const int32_t gx0 = 2;
            const int32_t gy0 = 3;
            const int32_t gw = (size_bucket == 0) ? 11 : 15;
            const int32_t gh = (size_bucket == 0) ? 15 : 21;
            adv = static_cast<uint8_t>(gw + 3);
            uint32_t rng = splitmix32(cp ^ 0xA5A55A5Au);
            const int32_t strokes = 6 + static_cast<int32_t>(rng % 4u);
            for (int32_t s = 0; s < strokes; ++s) {
                rng = splitmix32(rng);
                const uint32_t kind = rng % 4u;
                if (kind == 0) {
                    // Horizontal stroke
                    const int32_t y = gy0 + 1 + static_cast<int32_t>((rng >> 8) % static_cast<uint32_t>(gh - 2));
                    const int32_t x_a = gx0 + static_cast<int32_t>((rng >> 16) % 3u);
                    const int32_t x_b = gx0 + gw - 1 - static_cast<int32_t>((rng >> 20) % 3u);
                    for (int32_t x = x_a; x <= x_b; ++x) {
                        mask[y][x] = 1;
                        if (y + 1 < kCellH - 2) mask[y + 1][x] = 1;
                    }
                } else if (kind == 1) {
                    // Vertical stroke
                    const int32_t x = gx0 + 1 + static_cast<int32_t>((rng >> 8) % static_cast<uint32_t>(gw - 2));
                    const int32_t y_a = gy0 + static_cast<int32_t>((rng >> 16) % 4u);
                    const int32_t y_b = gy0 + gh - 1 - static_cast<int32_t>((rng >> 20) % 4u);
                    for (int32_t y = y_a; y <= y_b; ++y) {
                        mask[y][x] = 1;
                        if (x + 1 < kCellW - 2) mask[y][x + 1] = 1;
                    }
                } else if (kind == 2) {
                    // Diagonal left/right stroke
                    const int32_t dir = ((rng >> 4) & 1u) ? 1 : -1;
                    const int32_t cx = gx0 + gw / 2;
                    const int32_t cy = gy0 + gh / 2;
                    const int32_t len = 5 + static_cast<int32_t>((rng >> 12) % 4u);
                    for (int32_t t = -len; t <= len; ++t) {
                        const int32_t x = cx + t * dir / 2;
                        const int32_t y = cy + t;
                        if (x >= gx0 && x < gx0 + gw && y >= gy0 && y < gy0 + gh) {
                            mask[y][x] = 1;
                            if (x + 1 < gx0 + gw) mask[y][x + 1] = 1;
                        }
                    }
                } else {
                    // Radical box frame
                    const int32_t bx0 = gx0 + 2 + static_cast<int32_t>((rng >> 8) % 4u);
                    const int32_t by0 = gy0 + 2 + static_cast<int32_t>((rng >> 12) % 5u);
                    const int32_t bx1 = std::min(gx0 + gw - 2, bx0 + 6);
                    const int32_t by1 = std::min(gy0 + gh - 2, by0 + 7);
                    for (int32_t x = bx0; x <= bx1; ++x) {
                        mask[by0][x] = 1;
                        mask[by1][x] = 1;
                    }
                    for (int32_t y = by0; y <= by1; ++y) {
                        mask[y][bx0] = 1;
                        mask[y][bx1] = 1;
                    }
                }
            }
        }

        const uint8_t fg_a = static_cast<uint8_t>((color_argb >> 24) & 0xFFu);
        const uint8_t fg_r = static_cast<uint8_t>((color_argb >> 16) & 0xFFu);
        const uint8_t fg_g = static_cast<uint8_t>((color_argb >> 8) & 0xFFu);
        const uint8_t fg_b = static_cast<uint8_t>(color_argb & 0xFFu);
        const float luma = (0.299f * fg_r + 0.587f * fg_g + 0.114f * fg_b) / 255.0f;
        const uint8_t st_r = (luma < 0.22f) ? 230u : 0u;
        const uint8_t st_g = st_r;
        const uint8_t st_b = st_r;
        const uint8_t st_a = static_cast<uint8_t>((static_cast<uint32_t>(fg_a) * 217u + 127u) / 255u);

        const int32_t stride = kAtlasW * 4;
        for (int32_t y = 0; y < kCellH; ++y) {
            uint8_t* dst = atlas_rgba_ + (atlas_y + y) * stride + atlas_x * 4;
            for (int32_t x = 0; x < kCellW; ++x) {
                uint8_t out_r = 0, out_g = 0, out_b = 0, out_a = 0;
                if (mask[y][x]) {
                    out_a = fg_a;
                    out_r = static_cast<uint8_t>((static_cast<uint32_t>(fg_r) * fg_a + 127u) / 255u);
                    out_g = static_cast<uint8_t>((static_cast<uint32_t>(fg_g) * fg_a + 127u) / 255u);
                    out_b = static_cast<uint8_t>((static_cast<uint32_t>(fg_b) * fg_a + 127u) / 255u);
                } else {
                    int32_t min_d2 = 99;
                    const int32_t y_lo = std::max(0, y - 2);
                    const int32_t y_hi = std::min(kCellH - 1, y + 2);
                    const int32_t x_lo = std::max(0, x - 2);
                    const int32_t x_hi = std::min(kCellW - 1, x + 2);
                    for (int32_t ny = y_lo; ny <= y_hi; ++ny) {
                        const int32_t dy = ny - y;
                        for (int32_t nx = x_lo; nx <= x_hi; ++nx) {
                            if (mask[ny][nx]) {
                                const int32_t dx = nx - x;
                                const int32_t d2 = dx * dx + dy * dy;
                                if (d2 < min_d2) min_d2 = d2;
                            }
                        }
                    }
                    // 1.5px dark stroke AA profile (d=1->255, sqrt(2)->210, 2->88)
                    uint32_t cov = 0;
                    if (min_d2 <= 1) cov = 255u;
                    else if (min_d2 <= 2) cov = 210u;
                    else if (min_d2 <= 4) cov = 88u;
                    if (cov > 0) {
                        out_a = static_cast<uint8_t>((static_cast<uint32_t>(st_a) * cov + 127u) / 255u);
                        out_r = static_cast<uint8_t>((static_cast<uint32_t>(st_r) * out_a + 127u) / 255u);
                        out_g = static_cast<uint8_t>((static_cast<uint32_t>(st_g) * out_a + 127u) / 255u);
                        out_b = static_cast<uint8_t>((static_cast<uint32_t>(st_b) * out_a + 127u) / 255u);
                    }
                }
                dst[0] = out_r;
                dst[1] = out_g;
                dst[2] = out_b;
                dst[3] = out_a;
                dst += 4;
            }
        }
        return adv;
    }
};

} // namespace arcdanmaku
