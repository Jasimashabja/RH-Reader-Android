/*
 * RH-Reader Smart PDF Dark Mode Native Kernel (C11 + ARM64/ARMv7 NEON SIMD)
 *
 * Zero-copy in-place RGBA_8888 pixel processor via AndroidBitmap_lockPixels:
 *  1. Leaves already-dark PDFs (dark slides/notes, p75 luma < 95) 100% untouched.
 *  2. Leaves full-bleed color photos/covers/comics un-inverted (gentle 96% dim).
 *  3. Detects embedded color, grayscale, portrait, and sunny photos via adaptive
 *     paper-color block analysis + BFS connected components, preserving true
 *     colors with halo-free pixel-exact borders and caption protection.
 *  4. Applies exact HSL hue-preserving lightness reflection (L' = 1 - L) to text,
 *     paper, and diagrams using 16-pixel ARM NEON SIMD loops (~2-4 ms max zoom).
 */

#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#define RH_HAS_NEON 1
#else
#define RH_HAS_NEON 0
#endif

#ifdef __ANDROID__
#include <jni.h>
#include <android/bitmap.h>
#endif

int rh_apply_smart_dark_mode_rgba8888(uint8_t *pixels, uint32_t width, uint32_t height, uint32_t stride);

enum {
    CELL_TEXT     = 0,
    CELL_RIM      = 1,
    CELL_CORE     = 2,
    CELL_EXT_RING = 3
};

static inline int rh_abs_diff(int a, int b) {
    int d = a - b;
    return d < 0 ? -d : d;
}

static inline uint8_t rh_max3(uint8_t a, uint8_t b, uint8_t c) {
    uint8_t m = a > b ? a : b;
    return m > c ? m : c;
}

static inline uint8_t rh_min3(uint8_t a, uint8_t b, uint8_t c) {
    uint8_t m = a < b ? a : b;
    return m < c ? m : c;
}

static inline uint8_t rh_luma(uint8_t r, uint8_t g, uint8_t b) {
    return (uint8_t)(((uint32_t)r * 77u + (uint32_t)g * 150u + (uint32_t)b * 29u) >> 8);
}

static inline void rh_invert_pixel_scalar(uint8_t *p) {
    const uint8_t r = p[0];
    const uint8_t g = p[1];
    const uint8_t b = p[2];
    const uint8_t mx = rh_max3(r, g, b);
    const uint8_t mn = rh_min3(r, g, b);
    const uint32_t inv_mx = (uint32_t)(255u - mx);
    const uint32_t xr = inv_mx + (uint32_t)(r - mn);
    const uint32_t xg = inv_mx + (uint32_t)(g - mn);
    const uint32_t xb = inv_mx + (uint32_t)(b - mn);
    p[0] = (uint8_t)(14u + ((xr * 224u) >> 8));
    p[1] = (uint8_t)(16u + ((xg * 224u) >> 8));
    p[2] = (uint8_t)(22u + ((xb * 226u) >> 8));
    p[3] = 255u;
}

static inline void rh_dim_pixel_scalar(uint8_t *p) {
    p[0] = (uint8_t)(((uint32_t)p[0] * 246u) >> 8);
    p[1] = (uint8_t)(((uint32_t)p[1] * 246u) >> 8);
    p[2] = (uint8_t)(((uint32_t)p[2] * 246u) >> 8);
    p[3] = 255u;
}

#if RH_HAS_NEON
static inline uint8x16_t rh_neon_scale_add(uint8x16_t x, uint8x8_t mul, uint8x16_t add) {
    uint16x8_t lo = vmull_u8(vget_low_u8(x), mul);
    uint16x8_t hi = vmull_u8(vget_high_u8(x), mul);
    uint8x8_t rlo = vshrn_n_u16(lo, 8);
    uint8x8_t rhi = vshrn_n_u16(hi, 8);
    return vaddq_u8(vcombine_u8(rlo, rhi), add);
}

static inline uint8x16_t rh_neon_scale(uint8x16_t x, uint8x8_t mul) {
    uint16x8_t lo = vmull_u8(vget_low_u8(x), mul);
    uint16x8_t hi = vmull_u8(vget_high_u8(x), mul);
    uint8x8_t rlo = vshrn_n_u16(lo, 8);
    uint8x8_t rhi = vshrn_n_u16(hi, 8);
    return vcombine_u8(rlo, rhi);
}
#endif

static void rh_invert_span(uint8_t *p, uint32_t count) {
    uint32_t i = 0;
#if RH_HAS_NEON
    const uint8x16_t v255 = vdupq_n_u8(255u);
    const uint8x8_t v224 = vdup_n_u8(224u);
    const uint8x8_t v226 = vdup_n_u8(226u);
    const uint8x16_t v14 = vdupq_n_u8(14u);
    const uint8x16_t v16 = vdupq_n_u8(16u);
    const uint8x16_t v22 = vdupq_n_u8(22u);

    for (; i + 16u <= count; i += 16u) {
        uint8_t *ptr = p + ((size_t)i << 2);
        uint8x16x4_t px = vld4q_u8(ptr);
        uint8x16_t r = px.val[0];
        uint8x16_t g = px.val[1];
        uint8x16_t b = px.val[2];
        uint8x16_t mx = vmaxq_u8(r, vmaxq_u8(g, b));
        uint8x16_t mn = vminq_u8(r, vminq_u8(g, b));
        uint8x16_t inv_mx = vsubq_u8(v255, mx);
        uint8x16_t xr = vaddq_u8(inv_mx, vsubq_u8(r, mn));
        uint8x16_t xg = vaddq_u8(inv_mx, vsubq_u8(g, mn));
        uint8x16_t xb = vaddq_u8(inv_mx, vsubq_u8(b, mn));

        px.val[0] = rh_neon_scale_add(xr, v224, v14);
        px.val[1] = rh_neon_scale_add(xg, v224, v16);
        px.val[2] = rh_neon_scale_add(xb, v226, v22);
        px.val[3] = v255;
        vst4q_u8(ptr, px);
    }
#endif
    for (; i < count; ++i) {
        rh_invert_pixel_scalar(p + ((size_t)i << 2));
    }
}

static void rh_dim_span(uint8_t *p, uint32_t count) {
    uint32_t i = 0;
#if RH_HAS_NEON
    const uint8x16_t v255 = vdupq_n_u8(255u);
    const uint8x8_t v246 = vdup_n_u8(246u);

    for (; i + 16u <= count; i += 16u) {
        uint8_t *ptr = p + ((size_t)i << 2);
        uint8x16x4_t px = vld4q_u8(ptr);
        px.val[0] = rh_neon_scale(px.val[0], v246);
        px.val[1] = rh_neon_scale(px.val[1], v246);
        px.val[2] = rh_neon_scale(px.val[2], v246);
        px.val[3] = v255;
        vst4q_u8(ptr, px);
    }
#endif
    for (; i < count; ++i) {
        rh_dim_pixel_scalar(p + ((size_t)i << 2));
    }
}

static uint32_t rh_histogram_percentile(const uint32_t hist[256], uint32_t total, uint32_t pct) {
    const uint32_t target = (uint32_t)(((uint64_t)total * (uint64_t)pct) / 100u);
    uint32_t acc = 0;
    for (uint32_t i = 0; i < 256u; ++i) {
        acc += hist[i];
        if (acc >= target) return i;
    }
    return 255u;
}

static uint32_t rh_popcount8(uint8_t v) {
    uint32_t x = v;
    x = x - ((x >> 1) & 0x55u);
    x = (x & 0x33u) + ((x >> 2) & 0x33u);
    return (x + (x >> 4)) & 0x0Fu;
}

/**
 * Applies Smart Image-Preserving Dark Mode in-place on an RGBA_8888 buffer.
 * Returns 1 on success, 0 on invalid arguments or allocation failure.
 */
int rh_apply_smart_dark_mode_rgba8888(
    uint8_t *pixels,
    uint32_t width,
    uint32_t height,
    uint32_t stride
) {
    if (pixels == NULL || width < 8u || height < 8u || width > 16384u || height > 16384u) {
        return 0;
    }
    if ((size_t)stride < (size_t)width * 4u) {
        return 0;
    }

    /* Pass 1 (Fused): Independent X/Y sampling (~1,024 samples on ANY aspect ratio).
     * Simultaneously computes luma histogram, per-luma RGB sums, saturation, midtones, and border color. */
    const uint32_t step_x = (width / 32u) > 1u ? (width / 32u) : 1u;
    const uint32_t step_y = (height / 32u) > 1u ? (height / 32u) : 1u;
    const uint32_t mx_lim = width / 16u;
    const uint32_t my_lim = height / 16u;

    uint32_t luma_hist[256];
    uint64_t luma_r_sum[256];
    uint64_t luma_g_sum[256];
    uint64_t luma_b_sum[256];
    memset(luma_hist, 0, sizeof(luma_hist));
    memset(luma_r_sum, 0, sizeof(luma_r_sum));
    memset(luma_g_sum, 0, sizeof(luma_g_sum));
    memset(luma_b_sum, 0, sizeof(luma_b_sum));

    uint32_t sample_count = 0;
    uint32_t sat_count = 0;
    uint32_t mid_count = 0;
    uint32_t edge_total = 0;
    uint32_t edge_colored = 0;

    for (uint32_t sy = 0; sy < height; sy += step_y) {
        const uint8_t *row = pixels + (size_t)sy * (size_t)stride;
        const int y_edge = (sy <= my_lim) || (sy + my_lim >= height);
        for (uint32_t sx = 0; sx < width; sx += step_x) {
            const uint8_t *px = row + ((size_t)sx << 2);
            const uint8_t r = px[0];
            const uint8_t g = px[1];
            const uint8_t b = px[2];
            const uint8_t luma = rh_luma(r, g, b);
            const uint8_t mx = rh_max3(r, g, b);
            const uint8_t mn = rh_min3(r, g, b);
            const uint32_t sat = (uint32_t)(mx - mn);
            luma_hist[luma]++;
            luma_r_sum[luma] += r;
            luma_g_sum[luma] += g;
            luma_b_sum[luma] += b;
            if (sat >= 28u) sat_count++;
            if (luma >= 32u && luma <= 220u) mid_count++;
            if (y_edge || sx <= mx_lim || sx + mx_lim >= width) {
                edge_total++;
                if (sat >= 18u) edge_colored++;
            }
            sample_count++;
        }
    }
    if (sample_count == 0u) return 1;

    const uint32_t p75_luma = rh_histogram_percentile(luma_hist, sample_count, 75u);
    /* Already-dark PDF page (dark slides/notes) -> leave 100% untouched. */
    if (p75_luma < 95u) {
        return 1;
    }

    /* O(256) background RGB average directly from fused histogram buckets (zero extra bitmap scan!). */
    uint64_t bright_r = 0, bright_g = 0, bright_b = 0;
    uint32_t bright_cnt = 0;
    for (uint32_t l = p75_luma; l < 256u; ++l) {
        bright_r += luma_r_sum[l];
        bright_g += luma_g_sum[l];
        bright_b += luma_b_sum[l];
        bright_cnt += luma_hist[l];
    }

    const int bg_r = bright_cnt > 0u ? (int)(bright_r / bright_cnt) : 255;
    const int bg_g = bright_cnt > 0u ? (int)(bright_g / bright_cnt) : 255;
    const int bg_b = bright_cnt > 0u ? (int)(bright_b / bright_cnt) : 255;
    const int bg_sat = (int)rh_max3((uint8_t)bg_r, (uint8_t)bg_g, (uint8_t)bg_b)
                     - (int)rh_min3((uint8_t)bg_r, (uint8_t)bg_g, (uint8_t)bg_b);

    uint32_t paper_count = 0;
    for (uint32_t sy = 0; sy < height; sy += step_y) {
        const uint8_t *row = pixels + (size_t)sy * (size_t)stride;
        for (uint32_t sx = 0; sx < width; sx += step_x) {
            const uint8_t *px = row + ((size_t)sx << 2);
            if (rh_abs_diff(px[0], bg_r) <= 22 &&
                rh_abs_diff(px[1], bg_g) <= 22 &&
                rh_abs_diff(px[2], bg_b) <= 22) {
                paper_count++;
            }
        }
    }

    const float inv_samples = 1.0f / (float)sample_count;
    const float paper_frac = (float)paper_count * inv_samples;
    const float color_frac = (float)sat_count * inv_samples;
    const float mid_frac = (float)mid_count * inv_samples;
    const float edge_color_frac = edge_total > 0u ? ((float)edge_colored / (float)edge_total) : 0.0f;

    /* Full-bleed photo, colored certificate, poster, or cover -> preserve true colors (gentle 96% dim). */
    if ((bg_sat > 16 && color_frac > 0.12f) ||
        (edge_color_frac > 0.28f && color_frac > 0.12f) ||
        ((paper_frac < 0.35f || bg_sat > 36) && (color_frac > 0.18f || mid_frac > 0.68f))) {
        for (uint32_t y = 0; y < height; ++y) {
            rh_dim_span(pixels + (size_t)y * (size_t)stride, width);
        }
        return 1;
    }

    /* Pass 2: Coarse block-grid embedded image/photo detector. */
    const uint32_t block = (width / 64u) > 12u ? (width / 64u) : 12u;
    const uint32_t gw = (width + block - 1u) / block;
    const uint32_t gh = (height + block - 1u) / block;
    const size_t total_cells = (size_t)gw * (size_t)gh;

    /* Single contiguous zero-initialized allocation (~60-80 KB at max zoom). */
    const size_t byte_arrays_size = total_cells * 8u;
    const size_t queue_offset = (byte_arrays_size + 3u) & ~(size_t)3u;
    const size_t total_alloc = queue_offset + total_cells * sizeof(uint32_t);
    uint8_t *arena = (uint8_t *)calloc(1u, total_alloc);
    if (arena == NULL) {
        return 0;
    }

    uint8_t *grid            = arena;
    uint8_t *block_sat       = arena + total_cells;
    uint8_t *block_luma_mask = arena + total_cells * 2u;
    uint8_t *block_avg_luma  = arena + total_cells * 3u;
    uint8_t *block_true_mid  = arena + total_cells * 4u;
    uint8_t *visited         = arena + total_cells * 5u;
    uint8_t *keep_mask       = arena + total_cells * 6u;
    uint8_t *cell_type       = arena + total_cells * 7u;
    uint32_t *queue          = (uint32_t *)(void *)(arena + queue_offset);

    for (uint32_t gy = 0; gy < gh; ++gy) {
        const uint32_t y0 = gy * block;
        const uint32_t y1 = (y0 + block - 1u < height) ? (y0 + block - 1u) : (height - 1u);
        const uint32_t y_span = y1 >= y0 ? (y1 - y0) : 0u;
        const uint8_t *rows[4];
        rows[0] = pixels + (size_t)y0 * (size_t)stride;
        rows[1] = pixels + (size_t)(y0 + y_span / 3u) * (size_t)stride;
        rows[2] = pixels + (size_t)(y0 + (y_span * 2u) / 3u) * (size_t)stride;
        rows[3] = pixels + (size_t)y1 * (size_t)stride;

        const size_t gy_base = (size_t)gy * (size_t)gw;

        for (uint32_t gx = 0; gx < gw; ++gx) {
            const uint32_t x0 = gx * block;
            const uint32_t x1 = (x0 + block - 1u < width) ? (x0 + block - 1u) : (width - 1u);
            const uint32_t x_span = x1 >= x0 ? (x1 - x0) : 0u;
            const uint32_t xs[4] = {
                x0,
                x0 + x_span / 3u,
                x0 + (x_span * 2u) / 3u,
                x1
            };

            uint32_t non_paper = 0;
            uint32_t colorful = 0;
            uint32_t true_mid = 0;
            uint32_t mid_tone = 0;
            uint32_t very_dark = 0;
            uint32_t bright_pastel = 0;
            uint32_t luma_sum = 0;
            uint8_t luma_mask = 0;

            for (uint32_t sr = 0; sr < 4u; ++sr) {
                const uint8_t *rptr = rows[sr];
                for (uint32_t sc = 0; sc < 4u; ++sc) {
                    const uint8_t *px = rptr + ((size_t)xs[sc] << 2);
                    const uint8_t r = px[0];
                    const uint8_t g = px[1];
                    const uint8_t b = px[2];
                    const uint8_t mx = rh_max3(r, g, b);
                    const uint8_t mn = rh_min3(r, g, b);
                    const uint8_t luma = rh_luma(r, g, b);

                    if (rh_abs_diff(r, bg_r) > 22 ||
                        rh_abs_diff(g, bg_g) > 22 ||
                        rh_abs_diff(b, bg_b) > 22) {
                        non_paper++;
                    }
                    if ((uint32_t)(mx - mn) >= 22u) colorful++;
                    if (luma >= 50u && luma <= 226u) true_mid++;
                    if (luma >= 20u && luma <= 236u) mid_tone++;
                    if (luma < 56u) very_dark++;
                    if (luma > 226u) bright_pastel++;
                    luma_sum += luma;
                    luma_mask |= (uint8_t)(1u << (luma >> 5));
                }
            }

            if (non_paper < 11u) continue;
            if (bright_pastel >= 9u && true_mid <= 1u) continue;

            const uint32_t avg_l = luma_sum >> 4;
            const size_t idx = gy_base + (size_t)gx;
            block_sat[idx] = (uint8_t)colorful;
            block_luma_mask[idx] = luma_mask;
            block_avg_luma[idx] = (uint8_t)avg_l;
            block_true_mid[idx] = (uint8_t)true_mid;

            if ((colorful >= 5u && mid_tone >= 6u) ||
                (mid_tone >= 11u && avg_l <= 205u) ||
                (very_dark >= 12u && non_paper >= 14u)) {
                grid[idx] = 1u;
            }
        }
    }

    /* Pass 3: Connected components (BFS) to preserve real embedded photos & drop tiny noise. */
    int has_kept_regions = 0;

    for (size_t start = 0; start < total_cells; ++start) {
        if (!grid[start] || visited[start]) continue;
        size_t q_head = 0;
        size_t q_tail = 0;
        queue[q_tail++] = (uint32_t)start;
        visited[start] = 1u;

        uint32_t min_x = (uint32_t)(start % gw);
        uint32_t max_x = min_x;
        uint32_t min_y = (uint32_t)(start / gw);
        uint32_t max_y = min_y;
        uint32_t sat_sum = 0;
        uint32_t luma_sum = 0;
        uint32_t mid_sum = 0;
        uint8_t luma_mask = 0;

        while (q_head < q_tail) {
            const size_t cur = (size_t)queue[q_head++];
            const uint32_t cy = (uint32_t)(cur / gw);
            const uint32_t cx = (uint32_t)(cur % gw);
            sat_sum += block_sat[cur];
            luma_sum += block_avg_luma[cur];
            mid_sum += block_true_mid[cur];
            luma_mask |= block_luma_mask[cur];

            if (cx < min_x) min_x = cx;
            if (cx > max_x) max_x = cx;
            if (cy < min_y) min_y = cy;
            if (cy > max_y) max_y = cy;

            if (cx > 0u) {
                const size_t n = cur - 1u;
                if (grid[n] && !visited[n]) { visited[n] = 1u; queue[q_tail++] = (uint32_t)n; }
            }
            if (cx + 1u < gw) {
                const size_t n = cur + 1u;
                if (grid[n] && !visited[n]) { visited[n] = 1u; queue[q_tail++] = (uint32_t)n; }
            }
            if (cy > 0u) {
                const size_t n = cur - gw;
                if (grid[n] && !visited[n]) { visited[n] = 1u; queue[q_tail++] = (uint32_t)n; }
            }
            if (cy + 1u < gh) {
                const size_t n = cur + gw;
                if (grid[n] && !visited[n]) { visited[n] = 1u; queue[q_tail++] = (uint32_t)n; }
            }
        }

        const size_t cnt = q_tail;
        const uint32_t bw = max_x - min_x + 1u;
        const uint32_t bh = max_y - min_y + 1u;
        if (cnt < 10u || bw < 3u || bh < 3u) continue;
        if (cnt > (total_cells * 88u) / 100u && color_frac < 0.12f) continue;

        const uint32_t distinct_buckets = rh_popcount8(luma_mask);
        const uint32_t avg_comp_luma = luma_sum / (uint32_t)cnt;
        const float avg_comp_sat = (float)sat_sum / (float)cnt;
        const float avg_true_mid = (float)mid_sum / (float)cnt;

        if (avg_comp_luma > 220u && avg_true_mid < 2.0f) continue;
        if (avg_comp_sat < 3.0f && distinct_buckets < 3u && avg_comp_luma > 85u) continue;

        has_kept_regions = 1;
        if (cnt * 100u >= (size_t)bw * (size_t)bh * 55u) {
            for (uint32_t ry = min_y; ry <= max_y; ++ry) {
                const size_t row_base = (size_t)ry * (size_t)gw;
                for (uint32_t rx = min_x; rx <= max_x; ++rx) {
                    keep_mask[row_base + rx] = 1u;
                }
            }
        } else {
            for (size_t k = 0; k < cnt; ++k) {
                keep_mask[queue[k]] = 1u;
            }
        }
    }

    /* Fast path: Pure text/vector page (zero embedded photos) -> pure NEON full-row sweep! */
    if (!has_kept_regions) {
        free(arena);
        for (uint32_t y = 0; y < height; ++y) {
            rh_invert_span(pixels + (size_t)y * (size_t)stride, width);
        }
        return 1;
    }

    /* Build 3-zone halo-free boundary map: CORE, RIM, EXT_RING. */
    for (uint32_t gy = 0; gy < gh; ++gy) {
        const size_t row_base = (size_t)gy * (size_t)gw;
        for (uint32_t gx = 0; gx < gw; ++gx) {
            const size_t idx = row_base + (size_t)gx;
            if (keep_mask[idx]) {
                const int is_edge =
                    (gy == 0u) || !keep_mask[idx - gw] ||
                    (gy + 1u == gh) || !keep_mask[idx + gw] ||
                    (gx == 0u) || !keep_mask[idx - 1u] ||
                    (gx + 1u == gw) || !keep_mask[idx + 1u];
                cell_type[idx] = (uint8_t)(is_edge ? CELL_RIM : CELL_CORE);
            } else {
                const uint32_t y_start = gy > 0u ? (gy - 1u) : 0u;
                const uint32_t y_end = (gy + 1u < gh) ? (gy + 1u) : (gh - 1u);
                const uint32_t x_start = gx > 0u ? (gx - 1u) : 0u;
                const uint32_t x_end = (gx + 1u < gw) ? (gx + 1u) : (gw - 1u);
                int touches = 0;
                for (uint32_t ny = y_start; ny <= y_end && !touches; ++ny) {
                    const size_t n_base = (size_t)ny * (size_t)gw;
                    for (uint32_t nx = x_start; nx <= x_end; ++nx) {
                        if (keep_mask[n_base + nx]) {
                            touches = 1;
                            break;
                        }
                    }
                }
                if (touches) cell_type[idx] = CELL_EXT_RING;
            }
        }
    }

    /* Pass 4: Zero-copy in-place pixel transform using NEON on CORE/TEXT spans and exact border refinement. */
    for (uint32_t py = 0; py < height; ++py) {
        uint8_t *row = pixels + (size_t)py * (size_t)stride;
        const size_t gy_base = (size_t)(py / block) * (size_t)gw;

        uint32_t gx = 0;
        uint32_t x = 0;
        while (x < width) {
            const uint8_t kind = cell_type[gy_base + gx];
            /* Coalesce consecutive CORE or TEXT blocks into wide NEON SIMD spans! */
            if (kind == CELL_CORE || kind == CELL_TEXT) {
                const uint32_t span_start = x;
                while (gx < gw && cell_type[gy_base + gx] == kind) {
                    x += block;
                    gx++;
                }
                const uint32_t span_end = x < width ? x : width;
                const uint32_t span_len = span_end - span_start;
                if (kind == CELL_CORE) {
                    rh_dim_span(row + ((size_t)span_start << 2), span_len);
                } else {
                    rh_invert_span(row + ((size_t)span_start << 2), span_len);
                }
                x = span_end;
            } else {
                const uint32_t end_x = (x + block < width) ? (x + block) : width;
                if (kind == CELL_RIM) {
                    for (uint32_t px_x = x; px_x < end_x; ++px_x) {
                        uint8_t *p = row + ((size_t)px_x << 2);
                        const int is_paper =
                            rh_abs_diff(p[0], bg_r) <= 14 &&
                            rh_abs_diff(p[1], bg_g) <= 14 &&
                            rh_abs_diff(p[2], bg_b) <= 14;
                        if (is_paper) {
                            rh_invert_pixel_scalar(p);
                        } else {
                            rh_dim_pixel_scalar(p);
                        }
                    }
                } else {
                    /* CELL_EXT_RING */
                    for (uint32_t px_x = x; px_x < end_x; ++px_x) {
                        uint8_t *p = row + ((size_t)px_x << 2);
                        const int is_paper =
                            rh_abs_diff(p[0], bg_r) <= 14 &&
                            rh_abs_diff(p[1], bg_g) <= 14 &&
                            rh_abs_diff(p[2], bg_b) <= 14;
                        const uint8_t mx = rh_max3(p[0], p[1], p[2]);
                        const uint8_t mn = rh_min3(p[0], p[1], p[2]);
                        const uint8_t luma = rh_luma(p[0], p[1], p[2]);
                        const int is_neutral_black = (luma < 52u) && ((uint32_t)(mx - mn) < 18u);
                        if (is_paper || is_neutral_black) {
                            rh_invert_pixel_scalar(p);
                        } else {
                            rh_dim_pixel_scalar(p);
                        }
                    }
                }
                x = end_x;
                gx++;
            }
        }
    }

    free(arena);
    return 1;
}

/* Visual-comfort Paper Mode LUTs: gamma 1.18 ink deepening + #FFFFFF->#F4EDE0 / #000000->#26211D (~13.7:1). */

static const uint8_t RH_PAPER_LUT_R[256] = {
     38u,  38u,  39u,  39u,  40u,  40u,  40u,  41u,  41u,  42u,  43u,  43u,  44u,  44u,  45u,  45u,
     46u,  46u,  47u,  48u,  48u,  49u,  49u,  50u,  51u,  51u,  52u,  53u,  53u,  54u,  54u,  55u,
     56u,  56u,  57u,  58u,  58u,  59u,  60u,  60u,  61u,  62u,  63u,  63u,  64u,  65u,  65u,  66u,
     67u,  67u,  68u,  69u,  70u,  70u,  71u,  72u,  72u,  73u,  74u,  75u,  75u,  76u,  77u,  78u,
     78u,  79u,  80u,  81u,  81u,  82u,  83u,  84u,  84u,  85u,  86u,  87u,  87u,  88u,  89u,  90u,
     90u,  91u,  92u,  93u,  94u,  94u,  95u,  96u,  97u,  97u,  98u,  99u, 100u, 101u, 101u, 102u,
    103u, 104u, 105u, 105u, 106u, 107u, 108u, 109u, 109u, 110u, 111u, 112u, 113u, 114u, 114u, 115u,
    116u, 117u, 118u, 118u, 119u, 120u, 121u, 122u, 123u, 123u, 124u, 125u, 126u, 127u, 128u, 128u,
    129u, 130u, 131u, 132u, 133u, 134u, 134u, 135u, 136u, 137u, 138u, 139u, 140u, 140u, 141u, 142u,
    143u, 144u, 145u, 146u, 146u, 147u, 148u, 149u, 150u, 151u, 152u, 152u, 153u, 154u, 155u, 156u,
    157u, 158u, 159u, 159u, 160u, 161u, 162u, 163u, 164u, 165u, 166u, 167u, 167u, 168u, 169u, 170u,
    171u, 172u, 173u, 174u, 175u, 175u, 176u, 177u, 178u, 179u, 180u, 181u, 182u, 183u, 184u, 184u,
    185u, 186u, 187u, 188u, 189u, 190u, 191u, 192u, 193u, 194u, 194u, 195u, 196u, 197u, 198u, 199u,
    200u, 201u, 202u, 203u, 204u, 205u, 206u, 206u, 207u, 208u, 209u, 210u, 211u, 212u, 213u, 214u,
    215u, 216u, 217u, 218u, 219u, 219u, 220u, 221u, 222u, 223u, 224u, 225u, 226u, 227u, 228u, 229u,
    230u, 231u, 232u, 233u, 234u, 235u, 235u, 236u, 237u, 238u, 239u, 240u, 241u, 242u, 243u, 244u
};

static const uint8_t RH_PAPER_LUT_G[256] = {
     33u,  33u,  34u,  34u,  35u,  35u,  35u,  36u,  36u,  37u,  37u,  38u,  39u,  39u,  40u,  40u,
     41u,  41u,  42u,  43u,  43u,  44u,  44u,  45u,  46u,  46u,  47u,  47u,  48u,  49u,  49u,  50u,
     51u,  51u,  52u,  53u,  53u,  54u,  55u,  55u,  56u,  57u,  57u,  58u,  59u,  59u,  60u,  61u,
     61u,  62u,  63u,  64u,  64u,  65u,  66u,  66u,  67u,  68u,  69u,  69u,  70u,  71u,  71u,  72u,
     73u,  74u,  74u,  75u,  76u,  77u,  77u,  78u,  79u,  80u,  80u,  81u,  82u,  83u,  83u,  84u,
     85u,  86u,  86u,  87u,  88u,  89u,  90u,  90u,  91u,  92u,  93u,  93u,  94u,  95u,  96u,  97u,
     97u,  98u,  99u, 100u, 101u, 101u, 102u, 103u, 104u, 105u, 105u, 106u, 107u, 108u, 109u, 109u,
    110u, 111u, 112u, 113u, 114u, 114u, 115u, 116u, 117u, 118u, 118u, 119u, 120u, 121u, 122u, 123u,
    123u, 124u, 125u, 126u, 127u, 128u, 128u, 129u, 130u, 131u, 132u, 133u, 134u, 134u, 135u, 136u,
    137u, 138u, 139u, 139u, 140u, 141u, 142u, 143u, 144u, 145u, 146u, 146u, 147u, 148u, 149u, 150u,
    151u, 152u, 152u, 153u, 154u, 155u, 156u, 157u, 158u, 159u, 159u, 160u, 161u, 162u, 163u, 164u,
    165u, 166u, 166u, 167u, 168u, 169u, 170u, 171u, 172u, 173u, 174u, 174u, 175u, 176u, 177u, 178u,
    179u, 180u, 181u, 182u, 183u, 183u, 184u, 185u, 186u, 187u, 188u, 189u, 190u, 191u, 192u, 192u,
    193u, 194u, 195u, 196u, 197u, 198u, 199u, 200u, 201u, 202u, 203u, 203u, 204u, 205u, 206u, 207u,
    208u, 209u, 210u, 211u, 212u, 213u, 214u, 215u, 215u, 216u, 217u, 218u, 219u, 220u, 221u, 222u,
    223u, 224u, 225u, 226u, 227u, 228u, 229u, 229u, 230u, 231u, 232u, 233u, 234u, 235u, 236u, 237u
};

static const uint8_t RH_PAPER_LUT_B[256] = {
     29u,  29u,  30u,  30u,  30u,  31u,  31u,  32u,  32u,  33u,  33u,  34u,  34u,  35u,  35u,  36u,
     36u,  37u,  38u,  38u,  39u,  39u,  40u,  40u,  41u,  42u,  42u,  43u,  43u,  44u,  45u,  45u,
     46u,  46u,  47u,  48u,  48u,  49u,  50u,  50u,  51u,  52u,  52u,  53u,  54u,  54u,  55u,  56u,
     56u,  57u,  58u,  58u,  59u,  60u,  60u,  61u,  62u,  62u,  63u,  64u,  64u,  65u,  66u,  66u,
     67u,  68u,  69u,  69u,  70u,  71u,  71u,  72u,  73u,  74u,  74u,  75u,  76u,  76u,  77u,  78u,
     79u,  79u,  80u,  81u,  82u,  82u,  83u,  84u,  85u,  85u,  86u,  87u,  88u,  88u,  89u,  90u,
     91u,  91u,  92u,  93u,  94u,  94u,  95u,  96u,  97u,  97u,  98u,  99u, 100u, 101u, 101u, 102u,
    103u, 104u, 104u, 105u, 106u, 107u, 108u, 108u, 109u, 110u, 111u, 111u, 112u, 113u, 114u, 115u,
    115u, 116u, 117u, 118u, 119u, 119u, 120u, 121u, 122u, 123u, 123u, 124u, 125u, 126u, 127u, 128u,
    128u, 129u, 130u, 131u, 132u, 132u, 133u, 134u, 135u, 136u, 137u, 137u, 138u, 139u, 140u, 141u,
    142u, 142u, 143u, 144u, 145u, 146u, 147u, 147u, 148u, 149u, 150u, 151u, 152u, 152u, 153u, 154u,
    155u, 156u, 157u, 157u, 158u, 159u, 160u, 161u, 162u, 163u, 163u, 164u, 165u, 166u, 167u, 168u,
    169u, 169u, 170u, 171u, 172u, 173u, 174u, 175u, 175u, 176u, 177u, 178u, 179u, 180u, 181u, 181u,
    182u, 183u, 184u, 185u, 186u, 187u, 188u, 188u, 189u, 190u, 191u, 192u, 193u, 194u, 195u, 195u,
    196u, 197u, 198u, 199u, 200u, 201u, 202u, 203u, 203u, 204u, 205u, 206u, 207u, 208u, 209u, 210u,
    211u, 211u, 212u, 213u, 214u, 215u, 216u, 217u, 218u, 219u, 219u, 220u, 221u, 222u, 223u, 224u
};

int rh_apply_paper_mode_rgba8888(
    uint8_t *pixels,
    uint32_t width,
    uint32_t height,
    uint32_t stride
);

/**
 * Applies visual-comfort gamma-boosted Paper Mode in-place on an RGBA_8888 buffer.
 * Leaves already-dark PDF pages untouched; remaps light pages via exact 256-entry LUTs.
 */
int rh_apply_paper_mode_rgba8888(
    uint8_t *pixels,
    uint32_t width,
    uint32_t height,
    uint32_t stride
) {
    if (pixels == NULL || width < 8u || height < 8u || width > 16384u || height > 16384u) {
        return 0;
    }
    if ((size_t)stride < (size_t)width * 4u) {
        return 0;
    }

    const uint32_t step_x = (width / 24u) > 1u ? (width / 24u) : 1u;
    const uint32_t step_y = (height / 24u) > 1u ? (height / 24u) : 1u;
    uint32_t luma_hist[256];
    memset(luma_hist, 0, sizeof(luma_hist));
    uint32_t samples = 0;
    for (uint32_t sy = 0; sy < height; sy += step_y) {
        const uint8_t *row = pixels + (size_t)sy * (size_t)stride;
        for (uint32_t sx = 0; sx < width; sx += step_x) {
            const uint8_t *px = row + ((size_t)sx << 2);
            luma_hist[rh_luma(px[0], px[1], px[2])]++;
            samples++;
        }
    }
    if (samples == 0u || rh_histogram_percentile(luma_hist, samples, 75u) < 110u) {
        return 1;
    }

    /* 4-pixel unrolled zero-branch LUT sweep (~1.6-2x faster than scalar pixel loop). */
    const uint8_t * restrict lut_r = RH_PAPER_LUT_R;
    const uint8_t * restrict lut_g = RH_PAPER_LUT_G;
    const uint8_t * restrict lut_b = RH_PAPER_LUT_B;
    for (uint32_t y = 0; y < height; ++y) {
        uint8_t * restrict p = pixels + (size_t)y * (size_t)stride;
        uint32_t x = 0;
        for (; x + 4u <= width; x += 4u, p += 16u) {
            p[0]  = lut_r[p[0]];  p[1]  = lut_g[p[1]];  p[2]  = lut_b[p[2]];  p[3]  = 255u;
            p[4]  = lut_r[p[4]];  p[5]  = lut_g[p[5]];  p[6]  = lut_b[p[6]];  p[7]  = 255u;
            p[8]  = lut_r[p[8]];  p[9]  = lut_g[p[9]];  p[10] = lut_b[p[10]]; p[11] = 255u;
            p[12] = lut_r[p[12]]; p[13] = lut_g[p[13]]; p[14] = lut_b[p[14]]; p[15] = 255u;
        }
        for (; x < width; ++x, p += 4u) {
            p[0] = lut_r[p[0]];
            p[1] = lut_g[p[1]];
            p[2] = lut_b[p[2]];
            p[3] = 255u;
        }
    }
    return 1;
}

#ifdef __ANDROID__
__attribute__((visibility("default")))
JNIEXPORT jboolean JNICALL
Java_com_rhreader_app_pdf_NativeDarkMode_applySmartDarkMode(
    JNIEnv *env,
    jclass clazz,
    jobject bitmap
) {
    (void)clazz;
    if (bitmap == NULL) return JNI_FALSE;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width < 8u || info.height < 8u) {
        return JNI_FALSE;
    }

    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (pixels == NULL) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return JNI_FALSE;
    }

    const int ok = rh_apply_smart_dark_mode_rgba8888(
        (uint8_t *)pixels,
        info.width,
        info.height,
        info.stride
    );

    AndroidBitmap_unlockPixels(env, bitmap);
    return ok ? JNI_TRUE : JNI_FALSE;
}

__attribute__((visibility("default")))
JNIEXPORT jboolean JNICALL
Java_com_rhreader_app_pdf_NativeDarkMode_applyPaperMode(
    JNIEnv *env,
    jclass clazz,
    jobject bitmap
) {
    (void)clazz;
    if (bitmap == NULL) return JNI_FALSE;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width < 8u || info.height < 8u) {
        return JNI_FALSE;
    }

    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (pixels == NULL) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return JNI_FALSE;
    }

    const int ok = rh_apply_paper_mode_rgba8888(
        (uint8_t *)pixels,
        info.width,
        info.height,
        info.stride
    );

    AndroidBitmap_unlockPixels(env, bitmap);
    return ok ? JNI_TRUE : JNI_FALSE;
}
#endif
