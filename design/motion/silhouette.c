// Projected Blender geometry supplies coverage even when the athlete and the
// studio have the same color. Only the exposed floor can carry a shadow.
#include <math.h>
#include <png.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct { double x, y, z; } Point;
enum { SCALE = 4 };

// Fill the union of the projected triangles at 4x4 sample centers per pixel.
// Hidden faces cover the same samples as the visible faces, so no Z buffer.
static void draw(Point a, Point b, Point c, int stride, int rows, uint8_t *plane) {
    if (a.y > b.y) { Point t = a; a = b; b = t; }
    if (b.y > c.y) { Point t = b; b = c; c = t; }
    if (a.y > b.y) { Point t = a; a = b; b = t; }
    int first = fmax(0, ceil(a.y - 0.5)), end = fmin(rows, ceil(c.y - 0.5));
    if (first >= end) return;
    double ac = (c.x - a.x) / (c.y - a.y);
    double ab = a.y < b.y ? (b.x - a.x) / (b.y - a.y) : 0;
    double bc = b.y < c.y ? (c.x - b.x) / (c.y - b.y) : 0;
    for (int y = first; y < end; ++y) {
        double v = y + 0.5;
        double x = a.x + (v - a.y) * ac;
        double u = v < b.y ? a.x + (v - a.y) * ab : b.x + (v - b.y) * bc;
        int left = fmax(0, ceil(fmin(x, u) - 0.5));
        int right = fmin(stride, ceil(fmax(x, u) - 0.5));
        if (right > left) memset(plane + y * stride + left, 1, right - left);
    }
}

static void rasterize(const Point *vertices, const int32_t *triangles, int count,
                      int w, int h, uint8_t *plane, uint8_t *coverage) {
    int stride = w * SCALE;
    for (int i = 0; i < count; ++i) {
        // Clip the feet and equipment at the studio floor before rasterizing.
        Point p[4];
        int n = 0;
        for (int j = 0; j < 3; ++j) {
            Point a = vertices[triangles[3*i + j]];
            Point b = vertices[triangles[3*i + (j+1)%3]];
            if (a.z >= 0) p[n++] = a;
            if ((a.z >= 0) != (b.z >= 0)) {
                double t = a.z / (a.z - b.z);
                p[n++] = (Point){a.x + (b.x - a.x)*t, a.y + (b.y - a.y)*t, 0};
            }
        }
        for (int j = 0; j < n; ++j) {
            p[j].x *= SCALE;
            p[j].y *= SCALE;
        }
        for (int j = 2; j < n; ++j) draw(p[0], p[j-1], p[j], stride, h*SCALE, plane);
    }
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int samples = 0;
            for (int v = 0; v < SCALE; ++v)
                for (int u = 0; u < SCALE; ++u)
                    samples += plane[(y*SCALE + v)*stride + x*SCALE + u];
            coverage[y*w + x] = (samples*255 + SCALE*SCALE/2) / (SCALE*SCALE);
        }
    }
}

static uint8_t quantize(float c) { return (uint8_t)fmaxf(0, fminf(255, c + 0.5f)); }
static int luma(const uint8_t *p) { return p[0] + 2*p[1] + p[2]; }
static int interior(const uint8_t *m, int i, int w) {
    return (m[i-1] & m[i+1] & m[i-w] & m[i+w]) == 255;
}

// Average the nearest opaque samples. Prefer points one pixel inside the
// outline so the display transform's bright rim doesn't bleed into the matte.
static int neighbors(const uint8_t *rgb, const uint8_t *m, int w, int h,
                     int x, int y, int sum[3]) {
    int best = 30, count = 0;
    for (int v = -3; v <= 3; ++v) {
        if (y+v <= 0 || y+v >= h-1) continue;
        for (int u = -3; u <= 3; ++u) {
            int distance = u*u + v*v;
            if (!distance || distance > best || x+u <= 0 || x+u >= w-1) continue;
            int j = (y+v)*w + x+u;
            if (m[j] != 255) continue;
            if (!interior(m, j, w)) distance += 7;
            if (distance > best) continue;
            if (distance < best) {
                best = distance;
                count = sum[0] = sum[1] = sum[2] = 0;
            }
            ++count;
            for (int k = 0; k < 3; ++k) sum[k] += rgb[3*j+k];
        }
    }
    return count;
}

static void extract(const uint8_t *rgb, const uint8_t *m, int w, int h,
                    const uint8_t *bg, uint8_t *out) {
    const int floor_luma = luma(bg);
    const float attenuation = 255.f / floor_luma;
    for (int i = 0; i < w*h; ++i) {
        const uint8_t *p = rgb + 3*i;
        uint8_t *d = out + 4*i;
        int a = m[i];
        if (!a) {
            // Black with varying opacity preserves contact shadows. Ignore
            // sub-level dithering on the lit floor (luma has a 4x scale).
            d[0] = d[1] = d[2] = 0;
            d[3] = quantize((floor_luma - luma(p) - 3) * attenuation);
            continue;
        }
        int x = i%w, y = i/w;
        if (a == 255 && (!x || !y || x == w-1 || y == h-1 || interior(m, i, w))) {
            memcpy(d, p, 3);
            d[3] = 255;
            continue;
        }
        // EEVEE resolves coverage before applying AgX. Unmixing sRGB alone
        // amplifies rounding and leaves gray fringes on low-coverage edges.
        int sum[3] = {0};
        int n = neighbors(rgb, m, w, h, x, y, sum);
        float blend = 1.f - 0.72f * (a/255.f) * (a/255.f);
        for (int k = 0; k < 3; ++k) {
            float raw = (p[k]*255 - (255-a)*bg[k]) / (float)a;
            if (n) {
                float color = sum[k] * (1.f/n);
                float estimate = fminf(color+12, fmaxf(color-20, raw));
                raw = color*blend + estimate*(1-blend);
            }
            d[k] = quantize(raw);
        }
        if (n && a < 255) {
            float contrast = floor_luma - luma(d);
            float delta = floor_luma - luma(p) - a*contrast/255.f;
            if (delta > 0) {
                // Combine the shadow in the exposed fraction with the
                // foreground in premultiplied space, then undo premultiplication.
                float alpha = fminf(255, a + delta*attenuation);
                for (int k = 0; k < 3; ++k) d[k] = quantize(d[k] * (a/alpha));
                a = quantize(alpha);
            } else if (contrast > 120) {
                // Bound the bright-edge correction to protect thin equipment.
                a = quantize(fmaxf(a*0.55f, a + delta*255.f/contrast));
            }
        }
        d[3] = a;
    }
}

// Return a static error message on failure, NULL on success.
const char *make_frame(const char *src, const char *dst, int w, int h,
                       const Point *vertices, const int32_t *triangles, int count,
                       const uint8_t *bg) {
    size_t pixels = (size_t)w*h;
    uint8_t *rgb = calloc(pixels, 3 + 4 + 1 + SCALE*SCALE);
    if (!rgb) return "Cannot allocate frame";
    uint8_t *rgba = rgb + 3*pixels, *mask = rgba + 4*pixels, *plane = mask + pixels;
    png_image image = {.version = PNG_IMAGE_VERSION};
    const char *error = "Expected a full-resolution RGB studio PNG";
    if (!png_image_begin_read_from_file(&image, src) ||
        image.width != (unsigned)w || image.height != (unsigned)h ||
        image.format != PNG_FORMAT_RGB) goto done;
    if (!png_image_finish_read(&image, NULL, rgb, 0, NULL)) goto done;

    // Don't extract shadow opacity from old white renders or a different stage.
    int matches = 0;
    for (int i = 0; i < w*h; i += 101) {
        const uint8_t *p = rgb + 3*i;
        if (abs(p[0]-bg[0]) <= 4 && abs(p[1]-bg[1]) <= 4 && abs(p[2]-bg[2]) <= 4)
            ++matches;
    }
    error = "Source backdrop does not match STUDIO_COLOR";
    if (matches < w*h/101/3) goto done;
    rasterize(vertices, triangles, count, w, h, plane, mask);
    extract(rgb, mask, w, h, bg, rgba);
    image.format = PNG_FORMAT_RGBA;
    image.flags = PNG_IMAGE_FLAG_FAST;
    error = png_image_write_to_file(&image, dst, 0, rgba, 0, NULL) ? NULL : "Cannot write RGBA PNG";
done:
    png_image_free(&image);
    free(rgb);
    return error;
}
