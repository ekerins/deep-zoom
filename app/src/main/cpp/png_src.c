// Streaming PNG decoder using zlib. Non-interlaced images are decoded one row
// at a time; interlaced (Adam7) images have to be decoded whole first.
// Supports every standard colour type and bit depth; 16-bit samples are
// reduced to 8 bits. Ancillary chunks other than PLTE and tRNS are ignored.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <zlib.h>

#include "exif.h"
#include "source.h"

#define PNG_MAX_DIM 1000000u

typedef struct {
    RowSource base;
    Reader *r;
    z_stream zs;
    int z_inited;
    uint32_t idat_left;  // unread bytes in the current IDAT chunk
    int idat_done;       // reached a chunk that isn't IDAT
    uint8_t inbuf[65536];

    uint32_t w, h;
    int depth, ctype, interlace;
    int channels;
    int bits_pp;  // bits per pixel
    int bpp;      // bytes per pixel for filtering (at least 1)
    uint8_t *cur, *prev;  // filter byte + row data, and previous row data

    uint8_t pal[256][4];
    int npal;
    int has_key;  // tRNS colour key for grey or RGB images
    unsigned key_g, key_r, key_b;

    uint8_t *full;  // whole decoded image (interlaced only)
    size_t max_full;
    uint32_t next_row;
} PngSource;

static uint32_t be32(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}

static int read_exact(PngSource *p, void *dst, size_t n) {
    return reader_read(p->r, dst, n) == n ? 0 : -1;
}

// Fill out[0..n) with decompressed image data. Returns 0 or -1 (err set).
static int z_read(PngSource *p, uint8_t *out, size_t n) {
    p->zs.next_out = out;
    p->zs.avail_out = (uInt)n;
    while (p->zs.avail_out > 0) {
        if (p->zs.avail_in == 0) {
            while (p->idat_left == 0) {
                if (p->idat_done) {
                    snprintf(p->base.err, sizeof(p->base.err), "PNG error: image data is truncated");
                    return -1;
                }
                uint8_t hdr[12];  // CRC of the previous chunk, then length and type
                if (read_exact(p, hdr, 12)) {
                    snprintf(p->base.err, sizeof(p->base.err), "PNG error: file is truncated");
                    return -1;
                }
                if (memcmp(hdr + 8, "IDAT", 4) == 0) {
                    p->idat_left = be32(hdr + 4);
                } else {
                    p->idat_done = 1;
                }
            }
            size_t take = p->idat_left < sizeof(p->inbuf) ? p->idat_left : sizeof(p->inbuf);
            size_t got = reader_read(p->r, p->inbuf, take);
            if (got == 0) {
                snprintf(p->base.err, sizeof(p->base.err), "PNG error: file is truncated");
                return -1;
            }
            p->idat_left -= (uint32_t)got;
            p->zs.next_in = p->inbuf;
            p->zs.avail_in = (uInt)got;
        }
        int ret = inflate(&p->zs, Z_NO_FLUSH);
        if (ret == Z_STREAM_END) {
            if (p->zs.avail_out > 0) {
                snprintf(p->base.err, sizeof(p->base.err), "PNG error: image data is too short");
                return -1;
            }
            break;
        }
        if (ret != Z_OK && ret != Z_BUF_ERROR) {
            snprintf(p->base.err, sizeof(p->base.err), "PNG error: %s",
                     p->zs.msg ? p->zs.msg : "corrupt image data");
            return -1;
        }
    }
    return 0;
}

static inline int paeth(int a, int b, int c) {
    int pa = abs(b - c), pb = abs(a - c), pc = abs(a + b - 2 * c);
    if (pa <= pb && pa <= pc) return a;
    return pb <= pc ? b : c;
}

// Undo the row filter in place. row[0] is the filter type.
static int unfilter(PngSource *p, uint8_t *row, const uint8_t *prev, size_t n) {
    uint8_t *x = row + 1;
    int bpp = p->bpp;
    switch (row[0]) {
        case 0:
            break;
        case 1:
            for (size_t i = (size_t)bpp; i < n; i++) x[i] = (uint8_t)(x[i] + x[i - bpp]);
            break;
        case 2:
            for (size_t i = 0; i < n; i++) x[i] = (uint8_t)(x[i] + prev[i]);
            break;
        case 3:
            for (size_t i = 0; i < (size_t)bpp && i < n; i++) x[i] = (uint8_t)(x[i] + (prev[i] >> 1));
            for (size_t i = (size_t)bpp; i < n; i++)
                x[i] = (uint8_t)(x[i] + ((x[i - bpp] + prev[i]) >> 1));
            break;
        case 4:
            for (size_t i = 0; i < (size_t)bpp && i < n; i++) x[i] = (uint8_t)(x[i] + prev[i]);
            for (size_t i = (size_t)bpp; i < n; i++)
                x[i] = (uint8_t)(x[i] + paeth(x[i - bpp], prev[i], prev[i - bpp]));
            break;
        default:
            snprintf(p->base.err, sizeof(p->base.err), "PNG error: bad filter type %d", row[0]);
            return -1;
    }
    return 0;
}

static inline unsigned sample(const uint8_t *s, int depth, size_t idx) {
    switch (depth) {
        case 8: return s[idx];
        case 16: return ((unsigned)s[2 * idx] << 8) | s[2 * idx + 1];
        default: {
            size_t bit = idx * (size_t)depth;
            return (s[bit >> 3] >> (8 - depth - (int)(bit & 7))) & ((1u << depth) - 1);
        }
    }
}

static inline uint8_t to8(unsigned v, int depth) {
    switch (depth) {
        case 16: return (uint8_t)(v >> 8);
        case 8: return (uint8_t)v;
        case 4: return (uint8_t)(v * 17);
        case 2: return (uint8_t)(v * 85);
        default: return (uint8_t)(v * 255);
    }
}

static inline void put(uint8_t *d, unsigned r, unsigned g, unsigned b, unsigned a) {
    if (a == 255) {
        d[0] = (uint8_t)r; d[1] = (uint8_t)g; d[2] = (uint8_t)b; d[3] = 255;
    } else {
        d[0] = div255(r * a); d[1] = div255(g * a); d[2] = div255(b * a); d[3] = (uint8_t)a;
    }
}

// Convert n pixels of unfiltered row data to premultiplied RGBA.
static void convert(PngSource *p, const uint8_t *s, uint32_t n, uint8_t *d) {
    int depth = p->depth;
    switch (p->ctype) {
        case 0:
            for (uint32_t i = 0; i < n; i++, d += 4) {
                unsigned v = sample(s, depth, i);
                unsigned g = to8(v, depth);
                put(d, g, g, g, (p->has_key && v == p->key_g) ? 0 : 255);
            }
            break;
        case 2:
            if (depth == 8 && !p->has_key) {
                for (uint32_t i = 0; i < n; i++, s += 3, d += 4) {
                    d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; d[3] = 255;
                }
            } else {
                for (uint32_t i = 0; i < n; i++, d += 4) {
                    unsigned r = sample(s, depth, 3 * (size_t)i), g = sample(s, depth, 3 * (size_t)i + 1),
                             b = sample(s, depth, 3 * (size_t)i + 2);
                    int key = p->has_key && r == p->key_r && g == p->key_g && b == p->key_b;
                    put(d, to8(r, depth), to8(g, depth), to8(b, depth), key ? 0 : 255);
                }
            }
            break;
        case 3:
            for (uint32_t i = 0; i < n; i++, d += 4) {
                unsigned v = sample(s, depth, i);
                const uint8_t *c = p->pal[v];  // missing entries were set to opaque black
                put(d, c[0], c[1], c[2], c[3]);
            }
            break;
        case 4:
            for (uint32_t i = 0; i < n; i++, d += 4) {
                unsigned g = to8(sample(s, depth, 2 * (size_t)i), depth);
                unsigned a = to8(sample(s, depth, 2 * (size_t)i + 1), depth);
                put(d, g, g, g, a);
            }
            break;
        case 6:
            if (depth == 8) {
                for (uint32_t i = 0; i < n; i++, s += 4, d += 4) put(d, s[0], s[1], s[2], s[3]);
            } else {
                for (uint32_t i = 0; i < n; i++, s += 8, d += 4) put(d, s[0], s[2], s[4], s[6]);
            }
            break;
    }
}

static size_t row_bytes(PngSource *p, uint32_t width) {
    return ((size_t)width * (size_t)p->bits_pp + 7) / 8;
}

static int decode_interlaced(PngSource *p) {
    static const int x0[7] = {0, 4, 0, 2, 0, 1, 0}, y0[7] = {0, 0, 4, 0, 2, 0, 1};
    static const int dx[7] = {8, 8, 4, 4, 2, 2, 1}, dy[7] = {8, 8, 8, 4, 4, 2, 2};
    size_t stride = (size_t)p->w * 4;
    p->full = (uint8_t *)malloc(stride * p->h);
    uint8_t *tmp = (uint8_t *)malloc(stride);
    if (!p->full || !tmp) {
        free(tmp);
        snprintf(p->base.err, sizeof(p->base.err),
                 "Not enough memory for this interlaced PNG. Re-save it without interlacing.");
        return -1;
    }
    for (int pass = 0; pass < 7; pass++) {
        if ((uint32_t)x0[pass] >= p->w || (uint32_t)y0[pass] >= p->h) continue;
        uint32_t pw = (p->w - (uint32_t)x0[pass] + (uint32_t)dx[pass] - 1) / (uint32_t)dx[pass];
        uint32_t ph = (p->h - (uint32_t)y0[pass] + (uint32_t)dy[pass] - 1) / (uint32_t)dy[pass];
        size_t rb = row_bytes(p, pw);
        memset(p->prev, 0, rb);
        for (uint32_t y = 0; y < ph; y++) {
            if (z_read(p, p->cur, rb + 1) || unfilter(p, p->cur, p->prev, rb)) {
                free(tmp);
                return -1;
            }
            convert(p, p->cur + 1, pw, tmp);
            uint8_t *row = p->full + (size_t)(y0[pass] + (int)y * dy[pass]) * stride;
            for (uint32_t i = 0; i < pw; i++)
                memcpy(row + ((size_t)x0[pass] + (size_t)i * (size_t)dx[pass]) * 4, tmp + (size_t)i * 4, 4);
            memcpy(p->prev, p->cur + 1, rb);
        }
    }
    free(tmp);
    return 0;
}

static int png_read_rows(RowSource *s, uint8_t *dst, size_t stride, int nrows) {
    PngSource *p = (PngSource *)s;
    if (p->next_row + (uint32_t)nrows > p->h) {
        snprintf(s->err, sizeof(s->err), "PNG error: read past the end of the image");
        return -1;
    }
    if (p->interlace) {
        if (!p->full && decode_interlaced(p)) return -1;
        for (int k = 0; k < nrows; k++)
            memcpy(dst + (size_t)k * stride, p->full + (size_t)(p->next_row + (uint32_t)k) * p->w * 4,
                   (size_t)p->w * 4);
        p->next_row += (uint32_t)nrows;
        return nrows;
    }
    size_t rb = row_bytes(p, p->w);
    for (int k = 0; k < nrows; k++) {
        if (z_read(p, p->cur, rb + 1) || unfilter(p, p->cur, p->prev, rb)) return -1;
        convert(p, p->cur + 1, p->w, dst + (size_t)k * stride);
        uint8_t *t = p->prev;  // the unfiltered row becomes the previous row
        p->prev = p->cur + 1;
        p->cur = t - 1;
    }
    p->next_row += (uint32_t)nrows;
    return nrows;
}

static void png_destroy(RowSource *s) {
    PngSource *p = (PngSource *)s;
    if (p->z_inited) inflateEnd(&p->zs);
    // cur and prev point into one allocation; free whichever is its start.
    uint8_t *a = p->cur < p->prev ? p->cur : p->prev - 1;
    free(a);
    free(p->full);
    free(p);
}

static int valid_depth(int ctype, int depth) {
    switch (ctype) {
        case 0: return depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
        case 3: return depth == 1 || depth == 2 || depth == 4 || depth == 8;
        case 2: case 4: case 6: return depth == 8 || depth == 16;
        default: return 0;
    }
}

RowSource *png_source_open(Reader *r, size_t max_interlaced_bytes, char *err, size_t errlen) {
    PngSource *p = (PngSource *)calloc(1, sizeof(PngSource));
    if (!p) {
        snprintf(err, errlen, "Out of memory");
        return NULL;
    }
    p->r = r;
    p->max_full = max_interlaced_bytes;
    p->base.orientation = 1;
    uint8_t sig[8];
    static const uint8_t png_sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    if (read_exact(p, sig, 8) || memcmp(sig, png_sig, 8) != 0) {
        snprintf(err, errlen, "Not a PNG file");
        free(p);
        return NULL;
    }
    for (int i = 0; i < 256; i++) { p->pal[i][0] = p->pal[i][1] = p->pal[i][2] = 0; p->pal[i][3] = 255; }
    int have_ihdr = 0;
    for (;;) {
        uint8_t hdr[8];
        if (read_exact(p, hdr, 8)) {
            snprintf(err, errlen, "PNG error: file is truncated");
            goto fail;
        }
        uint32_t len = be32(hdr);
        const uint8_t *type = hdr + 4;
        if (len > 0x7FFFFFFFu) {
            snprintf(err, errlen, "PNG error: bad chunk length");
            goto fail;
        }
        if (!have_ihdr && memcmp(type, "IHDR", 4) != 0) {
            snprintf(err, errlen, "PNG error: missing IHDR");
            goto fail;
        }
        if (memcmp(type, "IHDR", 4) == 0) {
            uint8_t d[13];
            if (len != 13 || read_exact(p, d, 13) || reader_skip(r, 4)) {
                snprintf(err, errlen, "PNG error: bad IHDR");
                goto fail;
            }
            p->w = be32(d);
            p->h = be32(d + 4);
            p->depth = d[8];
            p->ctype = d[9];
            p->interlace = d[12];
            if (p->w == 0 || p->h == 0 || p->w > PNG_MAX_DIM || p->h > PNG_MAX_DIM) {
                snprintf(err, errlen, "PNG error: unsupported size %u x %u", p->w, p->h);
                goto fail;
            }
            if (!valid_depth(p->ctype, p->depth) || d[10] != 0 || d[11] != 0 || p->interlace > 1) {
                snprintf(err, errlen, "PNG error: unsupported format");
                goto fail;
            }
            have_ihdr = 1;
        } else if (memcmp(type, "PLTE", 4) == 0) {
            uint8_t d[768];
            if (len > 768 || len % 3 || read_exact(p, d, len) || reader_skip(r, 4)) {
                snprintf(err, errlen, "PNG error: bad palette");
                goto fail;
            }
            p->npal = (int)(len / 3);
            for (int i = 0; i < p->npal; i++) {
                p->pal[i][0] = d[3 * i]; p->pal[i][1] = d[3 * i + 1]; p->pal[i][2] = d[3 * i + 2];
            }
        } else if (memcmp(type, "tRNS", 4) == 0) {
            uint8_t d[256];
            if (len > 256 || read_exact(p, d, len) || reader_skip(r, 4)) {
                snprintf(err, errlen, "PNG error: bad tRNS");
                goto fail;
            }
            if (p->ctype == 3) {
                for (uint32_t i = 0; i < len; i++) p->pal[i][3] = d[i];
                p->base.has_alpha = 1;
            } else if (p->ctype == 0 && len >= 2) {
                p->key_g = ((unsigned)d[0] << 8) | d[1];
                p->has_key = 1;
                p->base.has_alpha = 1;
            } else if (p->ctype == 2 && len >= 6) {
                p->key_r = ((unsigned)d[0] << 8) | d[1];
                p->key_g = ((unsigned)d[2] << 8) | d[3];
                p->key_b = ((unsigned)d[4] << 8) | d[5];
                p->has_key = 1;
                p->base.has_alpha = 1;
            }
        } else if (memcmp(type, "eXIf", 4) == 0 && len <= (1u << 20)) {
            uint8_t *d = (uint8_t *)malloc(len ? len : 1);
            if (!d || read_exact(p, d, len) || reader_skip(r, 4)) {
                free(d);
                snprintf(err, errlen, "PNG error: bad eXIf chunk");
                goto fail;
            }
            p->base.orientation = exif_orientation(d, len);
            free(d);
        } else if (memcmp(type, "IDAT", 4) == 0) {
            p->idat_left = len;
            break;
        } else if (memcmp(type, "IEND", 4) == 0) {
            snprintf(err, errlen, "PNG error: no image data");
            goto fail;
        } else {
            if (reader_skip(r, (uint64_t)len + 4)) {
                snprintf(err, errlen, "PNG error: file is truncated");
                goto fail;
            }
        }
    }
    if (p->ctype == 3 && p->npal == 0) {
        snprintf(err, errlen, "PNG error: missing palette");
        goto fail;
    }
    static const int chans[7] = {1, 0, 3, 1, 2, 0, 4};
    p->channels = chans[p->ctype];
    p->bits_pp = p->channels * p->depth;
    p->bpp = p->bits_pp >= 8 ? p->bits_pp / 8 : 1;
    if (p->ctype == 4 || p->ctype == 6) p->base.has_alpha = 1;
    p->base.is_gray = p->ctype == 0 || p->ctype == 4;
    if (p->interlace && (size_t)p->w * p->h * 4 > p->max_full) {
        snprintf(err, errlen,
                 "This PNG is interlaced and too big to decode in one go (%u x %u). Re-save it without interlacing.",
                 p->w, p->h);
        goto fail;
    }
    {
        size_t rb = row_bytes(p, p->w);
        // One block: [pad][filter byte][row] [row]; cur = block+1, prev = block+2+rb.
        uint8_t *block = (uint8_t *)calloc(1, 2 * rb + 2);
        if (!block) {
            snprintf(err, errlen, "Out of memory");
            goto fail;
        }
        p->cur = block;
        p->prev = block + rb + 2;
    }
    if (inflateInit(&p->zs) != Z_OK) {
        snprintf(err, errlen, "zlib init failed");
        free(p->cur);
        goto fail;
    }
    p->z_inited = 1;
    p->base.width = (int)p->w;
    p->base.height = (int)p->h;
    p->base.format = DZ_FORMAT_PNG;
    p->base.progressive = p->interlace;
    p->base.read_rows = png_read_rows;
    p->base.destroy = png_destroy;
    return &p->base;
fail:
    free(p);
    return NULL;
}
