#include "encode.h"

#include <setjmp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <zlib.h>

#include "jerror.h"
#include "jpeglib.h"

int buf_reserve(Buf *b, size_t cap) {
    if (b->cap >= cap) return 0;
    size_t n = b->cap ? b->cap : 65536;
    while (n < cap) n *= 2;
    uint8_t *d = (uint8_t *)realloc(b->data, n);
    if (!d) return -1;
    b->data = d;
    b->cap = n;
    return 0;
}

void buf_free(Buf *b) {
    free(b->data);
    b->data = NULL;
    b->len = b->cap = 0;
}

typedef struct {
    struct jpeg_error_mgr pub;
    jmp_buf jb;
    char msg[JMSG_LENGTH_MAX];
} EncErr;

typedef struct {
    struct jpeg_destination_mgr pub;
    Buf *b;
} DestMgr;

struct TileEncoder {
    struct jpeg_compress_struct c;
    EncErr err;
    DestMgr dest;
    int jpeg_ready;
    z_stream zs;
    int zs_ready;
    Buf filtered;  // PNG: filter byte + row, for every row
    Buf idat;
    uint8_t *row, *prev;  // PNG: straight-alpha rows
    size_t row_cap;
};

static void enc_err_exit(j_common_ptr c) {
    EncErr *e = (EncErr *)c->err;
    (*c->err->format_message)(c, e->msg);
    longjmp(e->jb, 1);
}

static void enc_silent(j_common_ptr c) { (void)c; }

static void dest_init(j_compress_ptr c) {
    DestMgr *d = (DestMgr *)c->dest;
    if (buf_reserve(d->b, 65536)) ERREXIT(c, JERR_OUT_OF_MEMORY);
    d->b->len = 0;
    d->pub.next_output_byte = d->b->data;
    d->pub.free_in_buffer = d->b->cap;
}

static boolean dest_empty(j_compress_ptr c) {
    DestMgr *d = (DestMgr *)c->dest;
    size_t used = d->b->cap;  // the whole buffer is full
    if (buf_reserve(d->b, used * 2)) ERREXIT(c, JERR_OUT_OF_MEMORY);
    d->pub.next_output_byte = d->b->data + used;
    d->pub.free_in_buffer = d->b->cap - used;
    return TRUE;
}

static void dest_term(j_compress_ptr c) {
    DestMgr *d = (DestMgr *)c->dest;
    d->b->len = d->b->cap - d->pub.free_in_buffer;
}

TileEncoder *encoder_new(void) {
    TileEncoder *e = (TileEncoder *)calloc(1, sizeof(TileEncoder));
    return e;
}

void encoder_free(TileEncoder *e) {
    if (!e) return;
    if (e->jpeg_ready) jpeg_destroy_compress(&e->c);
    if (e->zs_ready) deflateEnd(&e->zs);
    buf_free(&e->filtered);
    buf_free(&e->idat);
    free(e->row);
    free(e->prev);
    free(e);
}

int encode_jpeg(TileEncoder *e, const uint8_t *rgba, int w, int h, size_t stride, int quality, int gray,
                Buf *out, char *err, size_t errlen) {
    if (!e->jpeg_ready) {
        e->c.err = jpeg_std_error(&e->err.pub);
        e->err.pub.error_exit = enc_err_exit;
        e->err.pub.output_message = enc_silent;
        if (setjmp(e->err.jb)) {
            snprintf(err, errlen, "JPEG encoder: %s", e->err.msg);
            return -1;
        }
        jpeg_create_compress(&e->c);
        e->dest.pub.init_destination = dest_init;
        e->dest.pub.empty_output_buffer = dest_empty;
        e->dest.pub.term_destination = dest_term;
        e->jpeg_ready = 1;
    }
    if (setjmp(e->err.jb)) {
        snprintf(err, errlen, "JPEG encoder: %s", e->err.msg);
        jpeg_abort_compress(&e->c);
        return -1;
    }
    e->dest.b = out;
    e->c.dest = &e->dest.pub;
    e->c.image_width = (JDIMENSION)w;
    e->c.image_height = (JDIMENSION)h;
    e->c.input_components = 4;
    e->c.in_color_space = JCS_EXT_RGBA;
    jpeg_set_defaults(&e->c);
    if (gray) jpeg_set_colorspace(&e->c, JCS_GRAYSCALE);
    jpeg_set_quality(&e->c, quality, TRUE);
    // No chroma subsampling: colour detail (e.g. star colours) stays sharp when zoomed in.
    for (int i = 0; i < e->c.num_components; i++) {
        e->c.comp_info[i].h_samp_factor = 1;
        e->c.comp_info[i].v_samp_factor = 1;
    }
    e->c.optimize_coding = TRUE;
    e->c.dct_method = JDCT_ISLOW;
    jpeg_start_compress(&e->c, TRUE);
    while (e->c.next_scanline < e->c.image_height) {
        JSAMPROW row = (JSAMPROW)(rgba + (size_t)e->c.next_scanline * stride);
        jpeg_write_scanlines(&e->c, &row, 1);
    }
    jpeg_finish_compress(&e->c);
    return 0;
}

static void put32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24); p[1] = (uint8_t)(v >> 16); p[2] = (uint8_t)(v >> 8); p[3] = (uint8_t)v;
}

// Append a chunk to out (space must already be reserved).
static void put_chunk(Buf *out, const char *type, const uint8_t *data, uint32_t len) {
    uint8_t *p = out->data + out->len;
    put32(p, len);
    memcpy(p + 4, type, 4);
    if (len) memcpy(p + 8, data, len);
    uLong crc = crc32(0L, p + 4, 4 + len);
    put32(p + 8 + len, (uint32_t)crc);
    out->len += 12 + (size_t)len;
}

static inline int paeth_pred(int a, int b, int c) {
    int pa = abs(b - c), pb = abs(a - c), pc = abs(a + b - 2 * c);
    if (pa <= pb && pa <= pc) return a;
    return pb <= pc ? b : c;
}

int encode_png(TileEncoder *e, const uint8_t *rgba, int w, int h, size_t stride, Buf *out, char *err,
               size_t errlen) {
    size_t rb = (size_t)w * 4;
    if (e->row_cap < rb) {
        free(e->row);
        free(e->prev);
        e->row = (uint8_t *)malloc(rb);
        e->prev = (uint8_t *)malloc(rb);
        if (!e->row || !e->prev) {
            e->row_cap = 0;
            snprintf(err, errlen, "Out of memory");
            return -1;
        }
        e->row_cap = rb;
    }
    if (buf_reserve(&e->filtered, (rb + 1) * (size_t)h)) {
        snprintf(err, errlen, "Out of memory");
        return -1;
    }
    memset(e->prev, 0, rb);
    uint8_t *f = e->filtered.data;
    for (int y = 0; y < h; y++) {
        const uint8_t *s = rgba + (size_t)y * stride;
        uint8_t *row = e->row;
        for (int x = 0; x < w; x++, s += 4, row += 4) {
            unsigned a = s[3];
            if (a == 255) {
                row[0] = s[0]; row[1] = s[1]; row[2] = s[2];
            } else if (a == 0) {
                row[0] = row[1] = row[2] = 0;
            } else {
                for (int k = 0; k < 3; k++) {
                    unsigned v = (s[k] * 255u + a / 2) / a;
                    row[k] = (uint8_t)(v > 255 ? 255 : v);
                }
            }
            row[3] = (uint8_t)a;
        }
        *f++ = 4;  // Paeth
        for (size_t i = 0; i < rb; i++) {
            int a = i >= 4 ? e->row[i - 4] : 0;
            int c = i >= 4 ? e->prev[i - 4] : 0;
            f[i] = (uint8_t)(e->row[i] - paeth_pred(a, e->prev[i], c));
        }
        f += rb;
        uint8_t *t = e->prev;
        e->prev = e->row;
        e->row = t;
    }
    size_t raw = (rb + 1) * (size_t)h;
    if (!e->zs_ready) {
        if (deflateInit(&e->zs, 3) != Z_OK) {
            snprintf(err, errlen, "zlib init failed");
            return -1;
        }
        e->zs_ready = 1;
    } else {
        deflateReset(&e->zs);
    }
    size_t bound = deflateBound(&e->zs, (uLong)raw);
    if (buf_reserve(&e->idat, bound)) {
        snprintf(err, errlen, "Out of memory");
        return -1;
    }
    e->zs.next_in = e->filtered.data;
    e->zs.avail_in = (uInt)raw;
    e->zs.next_out = e->idat.data;
    e->zs.avail_out = (uInt)e->idat.cap;
    if (deflate(&e->zs, Z_FINISH) != Z_STREAM_END) {
        snprintf(err, errlen, "zlib deflate failed");
        return -1;
    }
    size_t zlen = e->idat.cap - e->zs.avail_out;
    if (buf_reserve(out, 8 + 25 + 12 + zlen + 12)) {
        snprintf(err, errlen, "Out of memory");
        return -1;
    }
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    memcpy(out->data, sig, 8);
    out->len = 8;
    uint8_t ihdr[13];
    put32(ihdr, (uint32_t)w);
    put32(ihdr + 4, (uint32_t)h);
    ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
    put_chunk(out, "IHDR", ihdr, 13);
    put_chunk(out, "IDAT", e->idat.data, (uint32_t)zlen);
    put_chunk(out, "IEND", NULL, 0);
    return 0;
}
