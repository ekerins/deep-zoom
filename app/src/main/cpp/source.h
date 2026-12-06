// A row source decodes an image from top to bottom, a few rows at a time,
// without ever holding the whole image in memory (except interlaced PNGs).
#pragma once
#include <stddef.h>
#include <stdint.h>

#include "reader.h"

enum { DZ_FORMAT_JPEG = 1, DZ_FORMAT_PNG = 2 };

typedef struct RowSource RowSource;
struct RowSource {
    int width, height;
    int has_alpha;    // the image may contain transparent pixels
    int is_gray;      // every pixel is grey
    int format;       // DZ_FORMAT_*
    int progressive;  // progressive JPEG or interlaced PNG
    int orientation;  // EXIF orientation 1-8 (1 if none)
    // Decode the next nrows rows as premultiplied RGBA, 8 bits per channel,
    // into dst (stride bytes between rows). Returns nrows, or -1 on error with
    // a message in err.
    int (*read_rows)(RowSource *s, uint8_t *dst, size_t stride, int nrows);
    void (*destroy)(RowSource *s);
    char err[256];
};

RowSource *jpeg_source_open(Reader *r, char *err, size_t errlen);
RowSource *png_source_open(Reader *r, size_t max_interlaced_bytes, char *err, size_t errlen);

// Exact rounding of x/255 for 0 <= x <= 255*255.
static inline uint8_t div255(unsigned x) {
    x += 128;
    return (uint8_t)((x + (x >> 8)) >> 8);
}
