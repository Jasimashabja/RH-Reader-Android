/*
 * RH-Reader Smart PDF Dark Mode & Visual-Comfort Paper Mode Native Kernel (C11 + ARM64/ARMv7 NEON SIMD)
 *
 * Zero-copy in-place RGBA_8888 pixel processor via AndroidBitmap_lockPixels:
 *  1. Leaves already-dark PDFs (dark slides/notes, p75 luma < 95) 100% untouched.
 *  2. Leaves full-bleed color photos/covers/comics un-inverted (gentle 96% dim).
 *  3. Detects embedded photos & figures via dual-tier adaptive block analysis:
 *       - High-precision photo seed BFS (rejects flat pastel/gray text & code boxes).
 *       - Contiguous off-paper backdrop growth (preserves subtle studio walls & overlays inside photos).
 *       - Solid rectangle reconstruction + enclosed hole fill + pixel-exact straight edge snapping.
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
    CELL_EXT_RING = 3,
    MAX_PHOTO_RECTS = 32
};

typedef struct {
    uint32_t x0;
    uint32_t y0;
    uint32_t x1;
    uint32_t y1;
} RhRect;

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

static inline void rh_dim_pixel_mul(uint8_t *p, uint32_t mul) {
    p[0] = (uint8_t)(((uint32_t)p[0] * mul) >> 8);
    p[1] = (uint8_t)(((uint32_t)p[1] * mul) >> 8);
    p[2] = (uint8_t)(((uint32_t)p[2] * mul) >> 8);
    p[3] = 255u;
}

static inline void rh_dim_pixel_scalar(uint8_t *p) {
    rh_dim_pixel_mul(p, 246u);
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

static void rh_dim_span_mul(uint8_t *p, uint32_t count, uint8_t mul) {
    uint32_t i = 0;
#if RH_HAS_NEON
    const uint8x16_t v255 = vdupq_n_u8(255u);
    const uint8x8_t vmul = vdup_n_u8(mul);

    for (; i + 16u <= count; i += 16u) {
        uint8_t *ptr = p + ((size_t)i << 2);
        uint8x16x4_t px = vld4q_u8(ptr);
        px.val[0] = rh_neon_scale(px.val[0], vmul);
        px.val[1] = rh_neon_scale(px.val[1], vmul);
        px.val[2] = rh_neon_scale(px.val[2], vmul);
        px.val[3] = v255;
        vst4q_u8(ptr, px);
    }
#endif
    for (; i < count; ++i) {
        rh_dim_pixel_mul(p + ((size_t)i << 2), (uint32_t)mul);
    }
}

static void rh_dim_span(uint8_t *p, uint32_t count) {
    rh_dim_span_mul(p, count, 246u);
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

static uint32_t rh_count_row_nonpaper(
    const uint8_t *pixels,
    uint32_t stride,
    uint32_t y,
    uint32_t x0,
    uint32_t x1,
    int bg_r,
    int bg_g,
    int bg_b,
    uint32_t samples
) {
    const uint8_t *row = pixels + (size_t)y * (size_t)stride;
    const uint32_t span = x1 > x0 ? (x1 - x0) : 0u;
    uint32_t hits = 0u;
    for (uint32_t i = 0u; i < samples; ++i) {
        const uint32_t x = x0 + (samples > 1u ? (span * i) / (samples - 1u) : 0u);
        const uint8_t *px = row + ((size_t)x << 2);
        if (rh_abs_diff(px[0], bg_r) >= 7 ||
            rh_abs_diff(px[1], bg_g) >= 7 ||
            rh_abs_diff(px[2], bg_b) >= 7) {
            hits++;
        }
    }
    return hits;
}

static uint32_t rh_count_col_nonpaper(
    const uint8_t *pixels,
    uint32_t stride,
    uint32_t x,
    uint32_t y0,
    uint32_t y1,
    int bg_r,
    int bg_g,
    int bg_b,
    uint32_t samples
) {
    const uint32_t span = y1 > y0 ? (y1 - y0) : 0u;
    const size_t x_off = (size_t)x << 2;
    uint32_t hits = 0u;
    for (uint32_t i = 0u; i < samples; ++i) {
        const uint32_t y = y0 + (samples > 1u ? (span * i) / (samples - 1u) : 0u);
        const uint8_t *px = pixels + (size_t)y * (size_t)stride + x_off;
        if (rh_abs_diff(px[0], bg_r) >= 7 ||
            rh_abs_diff(px[1], bg_g) >= 7 ||
            rh_abs_diff(px[2], bg_b) >= 7) {
            hits++;
        }
    }
    return hits;
}

/**
 * Snaps a coarse grid photo rectangle to exact 1-pixel straight boundaries:
 * - Expands outward (up to `block` px) while continuous with the photo (stops dead at pure paper gap).
 * - Trims inward (up to `block` px) across any outer pure-paper margin so zero white halo remains.
 */
static RhRect rh_snap_photo_rect(
    const uint8_t *pixels,
    uint32_t width,
    uint32_t height,
    uint32_t stride,
    uint32_t block,
    int bg_r,
    int bg_g,
    int bg_b,
    uint32_t min_x,
    uint32_t min_y,
    uint32_t max_x,
    uint32_t max_y
) {
    uint32_t px0 = min_x * block;
    uint32_t py0 = min_y * block;
    uint32_t px1 = (max_x + 1u) * block - 1u;
    uint32_t py1 = (max_y + 1u) * block - 1u;
    if (px1 >= width) px1 = width - 1u;
    if (py1 >= height) py1 = height - 1u;

    /* Snap Top edge (py0) */
    if (rh_count_row_nonpaper(pixels, stride, py0, px0, px1, bg_r, bg_g, bg_b, 32u) >= 4u) {
        uint32_t steps = 0u;
        while (py0 > 0u && steps < block &&
               rh_count_row_nonpaper(pixels, stride, py0 - 1u, px0, px1, bg_r, bg_g, bg_b, 32u) >= 4u) {
            py0--;
            steps++;
        }
    } else {
        uint32_t steps = 0u;
        while (py0 < py1 && steps < block &&
               rh_count_row_nonpaper(pixels, stride, py0, px0, px1, bg_r, bg_g, bg_b, 48u) < 2u) {
            py0++;
            steps++;
        }
    }

    /* Snap Bottom edge (py1) */
    if (rh_count_row_nonpaper(pixels, stride, py1, px0, px1, bg_r, bg_g, bg_b, 32u) >= 4u) {
        uint32_t steps = 0u;
        while (py1 + 1u < height && steps < block &&
               rh_count_row_nonpaper(pixels, stride, py1 + 1u, px0, px1, bg_r, bg_g, bg_b, 32u) >= 4u) {
            py1++;
            steps++;
        }
    } else {
        uint32_t steps = 0u;
        while (py1 > py0 && steps < block &&
               rh_count_row_nonpaper(pixels, stride, py1, px0, px1, bg_r, bg_g, bg_b, 48u) < 2u) {
            py1--;
            steps++;
        }
    }

    /* Snap Left edge (px0) */
    if (rh_count_col_nonpaper(pixels, stride, px0, py0, py1, bg_r, bg_g, bg_b, 32u) >= 4u) {
        uint32_t steps = 0u;
        while (px0 > 0u && steps < block &&
               rh_count_col_nonpaper(pixels, stride, px0 - 1u, py0, py1, bg_r, bg_g, bg_b, 32u) >= 4u) {
            px0--;
            steps++;
        }
    } else {
        uint32_t steps = 0u;
        while (px0 < px1 && steps < block &&
               rh_count_col_nonpaper(pixels, stride, px0, py0, py1, bg_r, bg_g, bg_b, 48u) < 2u) {
            px0++;
            steps++;
        }
    }

    /* Snap Right edge (px1) */
    if (rh_count_col_nonpaper(pixels, stride, px1, py0, py1, bg_r, bg_g, bg_b, 32u) >= 4u) {
        uint32_t steps = 0u;
        while (px1 + 1u < width && steps < block &&
               rh_count_col_nonpaper(pixels, stride, px1 + 1u, py0, py1, bg_r, bg_g, bg_b, 32u) >= 4u) {
            px1++;
            steps++;
        }
    } else {
        uint32_t steps = 0u;
        while (px1 > px0 && steps < block &&
               rh_count_col_nonpaper(pixels, stride, px1, py0, py1, bg_r, bg_g, bg_b, 48u) < 2u) {
            px1--;
            steps++;
        }
    }

    RhRect r;
    r.x0 = px0;
    r.y0 = py0;
    r.x1 = px1;
    r.y1 = py1;
    return r;
}


/**
 * Computes adaptive night-comfort dim factor for a preserved photo rectangle:
 * - Bright/white-backdrop photos (avg luma > 165) use 232/256 (~90.6%) to reduce OLED glare.
 * - Normal/dark photos keep crisp 246/256 (~96%) for vivid color fidelity.
 */
static uint8_t rh_rect_dim_factor(
    const uint8_t *pixels,
    uint32_t stride,
    RhRect r
) {
    const uint32_t w = r.x1 >= r.x0 ? (r.x1 - r.x0 + 1u) : 1u;
    const uint32_t h = r.y1 >= r.y0 ? (r.y1 - r.y0 + 1u) : 1u;
    uint32_t luma_sum = 0u;
    uint32_t count = 0u;
    for (uint32_t sy = 0u; sy < 8u; ++sy) {
        const uint32_t y = r.y0 + (h > 1u ? ((h - 1u) * sy) / 7u : 0u);
        const uint8_t *row = pixels + (size_t)y * (size_t)stride;
        for (uint32_t sx = 0u; sx < 8u; ++sx) {
            const uint32_t x = r.x0 + (w > 1u ? ((w - 1u) * sx) / 7u : 0u);
            const uint8_t *px = row + ((size_t)x << 2);
            luma_sum += rh_luma(px[0], px[1], px[2]);
            count++;
        }
    }
    const uint32_t avg = count > 0u ? (luma_sum / count) : 128u;
    return avg > 165u ? 232u : 246u;
}

/**
 * Cleans tiny pure-paper corner triangles on rounded-corner photos/cards without touching rectangular photos.
 * Only activates on a corner when the outermost corner pixel itself is pure page paper (diff <= 10).
 */
static void rh_clean_rect_corners(
    uint8_t *pixels,
    uint32_t stride,
    RhRect r,
    int bg_r,
    int bg_g,
    int bg_b,
    uint8_t dim_mul
) {
    const uint32_t w = r.x1 >= r.x0 ? (r.x1 - r.x0 + 1u) : 0u;
    const uint32_t h = r.y1 >= r.y0 ? (r.y1 - r.y0 + 1u) : 0u;
    if (w < 24u || h < 24u) return;
    uint32_t max_r = w < h ? (w / 8u) : (h / 8u);
    if (max_r > 10u) max_r = 10u;
    const int exp_r = (bg_r * (int)dim_mul) >> 8;
    const int exp_g = (bg_g * (int)dim_mul) >> 8;
    const int exp_b = (bg_b * (int)dim_mul) >> 8;

    for (int corner = 0; corner < 4; ++corner) {
        const uint32_t cx0 = (corner & 1) ? r.x1 : r.x0;
        const uint32_t cy0 = (corner & 2) ? r.y1 : r.y0;
        const uint8_t *cp = pixels + (size_t)cy0 * (size_t)stride + ((size_t)cx0 << 2);
        if (rh_abs_diff(cp[0], exp_r) > 10 ||
            rh_abs_diff(cp[1], exp_g) > 10 ||
            rh_abs_diff(cp[2], exp_b) > 10) {
            continue;
        }
        for (uint32_t dy = 0u; dy < max_r; ++dy) {
            const uint32_t py = (corner & 2) ? (r.y1 - dy) : (r.y0 + dy);
            uint8_t *row = pixels + (size_t)py * (size_t)stride;
            for (uint32_t dx = 0u; dx + dy < max_r; ++dx) {
                const uint32_t px_x = (corner & 1) ? (r.x1 - dx) : (r.x0 + dx);
                uint8_t *p = row + ((size_t)px_x << 2);
                if (rh_abs_diff(p[0], exp_r) <= 10 &&
                    rh_abs_diff(p[1], exp_g) <= 10 &&
                    rh_abs_diff(p[2], exp_b) <= 10) {
                    p[0] = 14u;
                    p[1] = 16u;
                    p[2] = 22u;
                    p[3] = 255u;
                } else {
                    break;
                }
            }
        }
    }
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

    /* Pass 2: Coarse block-grid embedded image/photo + subtle off-paper backdrop detector. */
    const uint32_t block = (width / 64u) > 12u ? (width / 64u) : 12u;
    const uint32_t gw = (width + block - 1u) / block;
    const uint32_t gh = (height + block - 1u) / block;
    const size_t total_cells = (size_t)gw * (size_t)gh;

    /* Single contiguous zero-initialized allocation (11 byte arrays + 1 uint32 BFS queue). */
    const size_t byte_arrays_size = total_cells * 11u;
    const size_t queue_offset = (byte_arrays_size + 3u) & ~(size_t)3u;
    const size_t total_alloc = queue_offset + total_cells * sizeof(uint32_t);
    uint8_t *arena = (uint8_t *)calloc(1u, total_alloc);
    if (arena == NULL) {
        return 0;
    }

    uint8_t *grid            = arena;
    uint8_t *off_paper_bg    = arena + total_cells;
    uint8_t *block_sat       = arena + total_cells * 2u;
    uint8_t *block_luma_mask = arena + total_cells * 3u;
    uint8_t *block_avg_luma  = arena + total_cells * 4u;
    uint8_t *block_true_mid  = arena + total_cells * 5u;
    uint8_t *visited         = arena + total_cells * 6u;
    uint8_t *seed_mask       = arena + total_cells * 7u;
    uint8_t *grow_visited    = arena + total_cells * 8u;
    uint8_t *keep_mask       = arena + total_cells * 9u;
    uint8_t *cell_type       = arena + total_cells * 10u;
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
            uint32_t off_paper_px = 0;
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
                    const int dr = rh_abs_diff(r, bg_r);
                    const int dg = rh_abs_diff(g, bg_g);
                    const int db = rh_abs_diff(b, bg_b);

                    if (dr >= 7 || dg >= 7 || db >= 7) {
                        off_paper_px++;
                    }
                    if (dr > 22 || dg > 22 || db > 22) {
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

            const size_t idx = gy_base + (size_t)gx;
            const uint32_t paper_px = 16u - off_paper_px;
            /* Continuous non-paper raster backdrop (e.g., studio wall RGB(234,234,234) inside a photo).
             * Never fires on body text printed on pure page paper (which has paper_px >= 10). */
            if (off_paper_px >= 12u && !(paper_px >= 5u && very_dark >= 2u && colorful == 0u)) {
                off_paper_bg[idx] = 1u;
            }

            if (non_paper < 11u) continue;
            if (bright_pastel >= 9u && true_mid <= 1u) continue;

            const uint32_t avg_l = luma_sum >> 4;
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

    /* Pass 3a: Connected components (BFS) on photo seed cells (rejects flat pastel/gray text boxes). */
    int has_seeds = 0;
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

        has_seeds = 1;
        for (size_t k = 0; k < cnt; ++k) {
            seed_mask[queue[k]] = 1u;
        }
    }

    /* Fast path: Pure text/vector page (zero embedded photos) -> pure NEON full-row sweep! */
    if (!has_seeds) {
        free(arena);
        for (uint32_t y = 0; y < height; ++y) {
            rh_invert_span(pixels + (size_t)y * (size_t)stride, width);
        }
        return 1;
    }

    /* Pass 3b: Grow confirmed photo seeds across contiguous off-paper photo backdrops (studio walls,
     * light banners, text overlays inside photos), then reconstruct pixel-exact solid photo rectangles. */
    RhRect grid_rects[MAX_PHOTO_RECTS];
    uint32_t rect_count = 0u;
    int has_irregular = 0;

    for (size_t start = 0; start < total_cells; ++start) {
        if (!seed_mask[start] || grow_visited[start]) continue;
        size_t q_head = 0;
        size_t q_tail = 0;
        queue[q_tail++] = (uint32_t)start;
        grow_visited[start] = 1u;

        uint32_t min_x = (uint32_t)(start % gw);
        uint32_t max_x = min_x;
        uint32_t min_y = (uint32_t)(start / gw);
        uint32_t max_y = min_y;
        uint32_t s_min_x = min_x, s_max_x = min_x, s_min_y = min_y, s_max_y = min_y;
        size_t seed_cnt = 0;

        while (q_head < q_tail) {
            const size_t cur = (size_t)queue[q_head++];
            const uint32_t cy = (uint32_t)(cur / gw);
            const uint32_t cx = (uint32_t)(cur % gw);
            if (cx < min_x) min_x = cx;
            if (cx > max_x) max_x = cx;
            if (cy < min_y) min_y = cy;
            if (cy > max_y) max_y = cy;
            if (seed_mask[cur]) {
                seed_cnt++;
                if (cx < s_min_x) s_min_x = cx;
                if (cx > s_max_x) s_max_x = cx;
                if (cy < s_min_y) s_min_y = cy;
                if (cy > s_max_y) s_max_y = cy;
            }

            if (cx > 0u) {
                const size_t n = cur - 1u;
                if ((seed_mask[n] || grid[n] || off_paper_bg[n]) && !grow_visited[n]) {
                    grow_visited[n] = 1u;
                    queue[q_tail++] = (uint32_t)n;
                }
            }
            if (cx + 1u < gw) {
                const size_t n = cur + 1u;
                if ((seed_mask[n] || grid[n] || off_paper_bg[n]) && !grow_visited[n]) {
                    grow_visited[n] = 1u;
                    queue[q_tail++] = (uint32_t)n;
                }
            }
            if (cy > 0u) {
                const size_t n = cur - gw;
                if ((seed_mask[n] || grid[n] || off_paper_bg[n]) && !grow_visited[n]) {
                    grow_visited[n] = 1u;
                    queue[q_tail++] = (uint32_t)n;
                }
            }
            if (cy + 1u < gh) {
                const size_t n = cur + gw;
                if ((seed_mask[n] || grid[n] || off_paper_bg[n]) && !grow_visited[n]) {
                    grow_visited[n] = 1u;
                    queue[q_tail++] = (uint32_t)n;
                }
            }
        }

        /* Safety guardrail: on a noisy scanned text page, never let backdrop flood-fill swallow the whole page. */
        const size_t grown_cnt = q_tail;
        const int runaway = (grown_cnt > (total_cells * 85u) / 100u && color_frac < 0.12f);
        if (runaway) {
            const uint32_t sbw = s_max_x - s_min_x + 1u;
            const uint32_t sbh = s_max_y - s_min_y + 1u;
            if (seed_cnt * 100u >= (size_t)sbw * (size_t)sbh * 45u && rect_count < MAX_PHOTO_RECTS) {
                grid_rects[rect_count].x0 = s_min_x;
                grid_rects[rect_count].y0 = s_min_y;
                grid_rects[rect_count].x1 = s_max_x;
                grid_rects[rect_count].y1 = s_max_y;
                rect_count++;
            } else {
                has_irregular = 1;
                for (size_t k = 0; k < grown_cnt; ++k) {
                    if (seed_mask[queue[k]]) keep_mask[queue[k]] = 1u;
                }
            }
            continue;
        }

        const uint32_t bw = max_x - min_x + 1u;
        const uint32_t bh = max_y - min_y + 1u;
        if (grown_cnt * 100u >= (size_t)bw * (size_t)bh * 40u && rect_count < MAX_PHOTO_RECTS) {
            grid_rects[rect_count].x0 = min_x;
            grid_rects[rect_count].y0 = min_y;
            grid_rects[rect_count].x1 = max_x;
            grid_rects[rect_count].y1 = max_y;
            rect_count++;
        } else {
            has_irregular = 1;
            for (size_t k = 0; k < grown_cnt; ++k) {
                keep_mask[queue[k]] = 1u;
            }
            /* Rectilinear hole fill for interior pure-white gaps bracketed horizontally & vertically. */
            for (uint32_t ry = min_y + 1u; ry < max_y; ++ry) {
                const size_t rb = (size_t)ry * (size_t)gw;
                uint32_t first_x = max_x + 1u;
                uint32_t last_x = min_x;
                for (uint32_t rx = min_x; rx <= max_x; ++rx) {
                    if (keep_mask[rb + rx]) {
                        if (first_x > max_x) first_x = rx;
                        last_x = rx;
                    }
                }
                if (first_x < last_x) {
                    for (uint32_t rx = first_x + 1u; rx < last_x; ++rx) {
                        if (!keep_mask[rb + rx]) {
                            int has_above = 0, has_below = 0;
                            for (uint32_t ay = min_y; ay < ry; ++ay) {
                                if (keep_mask[(size_t)ay * (size_t)gw + rx]) { has_above = 1; break; }
                            }
                            if (has_above) {
                                for (uint32_t by = ry + 1u; by <= max_y; ++by) {
                                    if (keep_mask[(size_t)by * (size_t)gw + rx]) { has_below = 1; break; }
                                }
                            }
                            if (has_above && has_below) keep_mask[rb + rx] = 1u;
                        }
                    }
                }
            }
        }
    }

    /* Merge overlapping or directly-touching grid rectangles before pixel snapping. */
    int merged_any = 1;
    while (merged_any && rect_count > 1u) {
        merged_any = 0;
        for (uint32_t i = 0u; i < rect_count; ++i) {
            for (uint32_t j = i + 1u; j < rect_count; ++j) {
                const int overlap_x = (grid_rects[i].x0 <= grid_rects[j].x1) && (grid_rects[j].x0 <= grid_rects[i].x1);
                const int overlap_y = (grid_rects[i].y0 <= grid_rects[j].y1) && (grid_rects[j].y0 <= grid_rects[i].y1);
                if (overlap_x && overlap_y) {
                    if (grid_rects[j].x0 < grid_rects[i].x0) grid_rects[i].x0 = grid_rects[j].x0;
                    if (grid_rects[j].y0 < grid_rects[i].y0) grid_rects[i].y0 = grid_rects[j].y0;
                    if (grid_rects[j].x1 > grid_rects[i].x1) grid_rects[i].x1 = grid_rects[j].x1;
                    if (grid_rects[j].y1 > grid_rects[i].y1) grid_rects[i].y1 = grid_rects[j].y1;
                    grid_rects[j] = grid_rects[rect_count - 1u];
                    rect_count--;
                    merged_any = 1;
                    break;
                }
            }
            if (merged_any) break;
        }
    }

    /* Snap every solid photo rectangle to exact 1-pixel straight boundaries + compute adaptive night dim. */
    RhRect px_rects[MAX_PHOTO_RECTS];
    uint8_t px_dim_mul[MAX_PHOTO_RECTS];
    for (uint32_t i = 0u; i < rect_count; ++i) {
        px_rects[i] = rh_snap_photo_rect(
            pixels, width, height, stride, block,
            bg_r, bg_g, bg_b,
            grid_rects[i].x0, grid_rects[i].y0, grid_rects[i].x1, grid_rects[i].y1
        );
        px_dim_mul[i] = rh_rect_dim_factor(pixels, stride, px_rects[i]);
    }

    /* Fast NEON-only path when all embedded photos are clean solid rectangles (99% of real PDFs!). */
    if (!has_irregular) {
        free(arena);
        for (uint32_t py = 0u; py < height; ++py) {
            uint8_t *row = pixels + (size_t)py * (size_t)stride;
            uint32_t seg_x0[MAX_PHOTO_RECTS];
            uint32_t seg_x1[MAX_PHOTO_RECTS];
            uint8_t seg_mul[MAX_PHOTO_RECTS];
            uint32_t seg_n = 0u;
            for (uint32_t r = 0u; r < rect_count; ++r) {
                if (py >= px_rects[r].y0 && py <= px_rects[r].y1) {
                    seg_x0[seg_n] = px_rects[r].x0;
                    seg_x1[seg_n] = px_rects[r].x1;
                    seg_mul[seg_n] = px_dim_mul[r];
                    seg_n++;
                }
            }
            if (seg_n == 0u) {
                rh_invert_span(row, width);
                continue;
            }
            for (uint32_t a = 1u; a < seg_n; ++a) {
                const uint32_t kx0 = seg_x0[a];
                const uint32_t kx1 = seg_x1[a];
                const uint8_t km = seg_mul[a];
                uint32_t b = a;
                while (b > 0u && seg_x0[b - 1u] > kx0) {
                    seg_x0[b] = seg_x0[b - 1u];
                    seg_x1[b] = seg_x1[b - 1u];
                    seg_mul[b] = seg_mul[b - 1u];
                    b--;
                }
                seg_x0[b] = kx0;
                seg_x1[b] = kx1;
                seg_mul[b] = km;
            }
            uint32_t cur_x = 0u;
            for (uint32_t s = 0u; s < seg_n; ++s) {
                uint32_t rx0 = seg_x0[s];
                uint32_t rx1 = seg_x1[s];
                if (rx0 > cur_x) {
                    rh_invert_span(row + ((size_t)cur_x << 2), rx0 - cur_x);
                } else {
                    rx0 = cur_x;
                }
                if (rx1 >= rx0) {
                    const uint32_t dim_len = rx1 - rx0 + 1u;
                    rh_dim_span_mul(row + ((size_t)rx0 << 2), dim_len, seg_mul[s]);
                    cur_x = rx1 + 1u;
                }
            }
            if (cur_x < width) {
                rh_invert_span(row + ((size_t)cur_x << 2), width - cur_x);
            }
        }
        for (uint32_t r = 0u; r < rect_count; ++r) {
            rh_clean_rect_corners(pixels, stride, px_rects[r], bg_r, bg_g, bg_b, px_dim_mul[r]);
        }
        return 1;
    }

    /* Mixed path (rare irregular non-rectangular graphics + optional solid photo rects). */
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

    for (uint32_t py = 0; py < height; ++py) {
        uint8_t *row = pixels + (size_t)py * (size_t)stride;
        const size_t gy_base = (size_t)(py / block) * (size_t)gw;

        uint32_t seg_x0[MAX_PHOTO_RECTS];
        uint32_t seg_x1[MAX_PHOTO_RECTS];
        uint32_t seg_n = 0u;
        for (uint32_t r = 0u; r < rect_count; ++r) {
            if (py >= px_rects[r].y0 && py <= px_rects[r].y1) {
                seg_x0[seg_n] = px_rects[r].x0;
                seg_x1[seg_n] = px_rects[r].x1;
                seg_n++;
            }
        }

        for (uint32_t px_x = 0u; px_x < width; ++px_x) {
            uint8_t *p = row + ((size_t)px_x << 2);
            int in_rect = 0;
            for (uint32_t s = 0u; s < seg_n; ++s) {
                if (px_x >= seg_x0[s] && px_x <= seg_x1[s]) {
                    in_rect = 1;
                    break;
                }
            }
            if (in_rect) {
                rh_dim_pixel_scalar(p);
                continue;
            }
            const uint8_t kind = cell_type[gy_base + (px_x / block)];
            if (kind == CELL_CORE) {
                rh_dim_pixel_scalar(p);
            } else if (kind == CELL_TEXT) {
                rh_invert_pixel_scalar(p);
            } else if (kind == CELL_RIM) {
                const int is_paper =
                    rh_abs_diff(p[0], bg_r) <= 14 &&
                    rh_abs_diff(p[1], bg_g) <= 14 &&
                    rh_abs_diff(p[2], bg_b) <= 14;
                if (is_paper) rh_invert_pixel_scalar(p);
                else rh_dim_pixel_scalar(p);
            } else {
                const int is_paper =
                    rh_abs_diff(p[0], bg_r) <= 14 &&
                    rh_abs_diff(p[1], bg_g) <= 14 &&
                    rh_abs_diff(p[2], bg_b) <= 14;
                const uint8_t mx = rh_max3(p[0], p[1], p[2]);
                const uint8_t mn = rh_min3(p[0], p[1], p[2]);
                const uint8_t luma = rh_luma(p[0], p[1], p[2]);
                const int is_neutral_black = (luma < 52u) && ((uint32_t)(mx - mn) < 18u);
                if (is_paper || is_neutral_black) rh_invert_pixel_scalar(p);
                else rh_dim_pixel_scalar(p);
            }
        }
    }

    for (uint32_t r = 0u; r < rect_count; ++r) {
        rh_clean_rect_corners(pixels, stride, px_rects[r], bg_r, bg_g, bg_b, px_dim_mul[r]);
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

    /* 4-pixel unrolled zero-branch LUT sweep with packed 32-bit stores (4x fewer memory writes). */
    const uint8_t * restrict lut_r = RH_PAPER_LUT_R;
    const uint8_t * restrict lut_g = RH_PAPER_LUT_G;
    const uint8_t * restrict lut_b = RH_PAPER_LUT_B;
    for (uint32_t y = 0; y < height; ++y) {
        uint8_t * restrict p = pixels + (size_t)y * (size_t)stride;
        uint32_t x = 0;
#if defined(__BYTE_ORDER__) && defined(__ORDER_LITTLE_ENDIAN__) && (__BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__)
        for (; x + 4u <= width; x += 4u, p += 16u) {
            const uint32_t w0 = (uint32_t)lut_r[p[0]]  | ((uint32_t)lut_g[p[1]]  << 8u) | ((uint32_t)lut_b[p[2]]  << 16u) | 0xFF000000u;
            const uint32_t w1 = (uint32_t)lut_r[p[4]]  | ((uint32_t)lut_g[p[5]]  << 8u) | ((uint32_t)lut_b[p[6]]  << 16u) | 0xFF000000u;
            const uint32_t w2 = (uint32_t)lut_r[p[8]]  | ((uint32_t)lut_g[p[9]]  << 8u) | ((uint32_t)lut_b[p[10]] << 16u) | 0xFF000000u;
            const uint32_t w3 = (uint32_t)lut_r[p[12]] | ((uint32_t)lut_g[p[13]] << 8u) | ((uint32_t)lut_b[p[14]] << 16u) | 0xFF000000u;
            memcpy(p,       &w0, 4u);
            memcpy(p + 4u,  &w1, 4u);
            memcpy(p + 8u,  &w2, 4u);
            memcpy(p + 12u, &w3, 4u);
        }
#else
        for (; x + 4u <= width; x += 4u, p += 16u) {
            p[0]  = lut_r[p[0]];  p[1]  = lut_g[p[1]];  p[2]  = lut_b[p[2]];  p[3]  = 255u;
            p[4]  = lut_r[p[4]];  p[5]  = lut_g[p[5]];  p[6]  = lut_b[p[6]];  p[7]  = 255u;
            p[8]  = lut_r[p[8]];  p[9]  = lut_g[p[9]];  p[10] = lut_b[p[10]]; p[11] = 255u;
            p[12] = lut_r[p[12]]; p[13] = lut_g[p[13]]; p[14] = lut_b[p[14]]; p[15] = 255u;
        }
#endif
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
