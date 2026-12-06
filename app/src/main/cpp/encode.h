// Tile encoders: JPEG for opaque tiles, PNG for tiles with transparency.
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
    uint8_t *data;
    size_t len, cap;
} Buf;

int buf_reserve(Buf *b, size_t cap);
void buf_free(Buf *b);

typedef struct TileEncoder TileEncoder;

TileEncoder *encoder_new(void);
void encoder_free(TileEncoder *e);

// Encode premultiplied RGBA pixels (alpha ignored) as a JPEG into out.
// gray: write a single-channel JPEG. Returns 0, or -1 with err set.
int encode_jpeg(TileEncoder *e, const uint8_t *rgba, int w, int h, size_t stride, int quality, int gray,
                Buf *out, char *err, size_t errlen);

// Encode premultiplied RGBA pixels as an 8-bit RGBA PNG (straight alpha).
int encode_png(TileEncoder *e, const uint8_t *rgba, int w, int h, size_t stride, Buf *out, char *err,
               size_t errlen);
