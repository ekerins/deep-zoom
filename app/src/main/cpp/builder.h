// Builds a tile pyramid from a JPEG or PNG in one streaming pass.
//
// Level 0 is full resolution; each further level halves the size (2x2 box
// filter on premultiplied RGBA) until the image fits in one tile. Tiles are
// encoded on worker threads (JPEG if opaque, PNG if they contain
// transparency) and appended to a pack file. An index file, written last,
// records every tile's offset and length.
//
// Index file layout (little-endian):
//   char[4] "DZIX"; u32 version (1); u32 width; u32 height; u32 tile_size;
//   u32 levels; u32 flags (1 = has alpha, 2 = grey); u32 format (1 JPEG, 2 PNG);
//   u32 progressive; u32 orientation (EXIF, 1-8);
//   then for each level from 0: u32 w; u32 h; u32 tiles_x; u32 tiles_y;
//   then tiles_x * tiles_y entries, row by row: u64 offset; u32 length.
// Pack file: char[4] "DZPK"; u32 version (1); u64 reserved; then tile data.
#pragma once
#include <stdatomic.h>
#include <stdint.h>

enum {
    DZ_PHASE_IDLE = 0,
    DZ_PHASE_OPENING = 1,
    DZ_PHASE_BUILDING = 2,
    DZ_PHASE_FINISHING = 3,
    DZ_PHASE_DONE = 4,
    DZ_PHASE_ERROR = 5,
    DZ_PHASE_CANCELLED = 6,
};

typedef struct {
    atomic_llong rows_done, total_rows, tiles_done, total_tiles;
    atomic_int phase, cancel;
    atomic_int width, height, has_alpha, is_gray, format, progressive, levels, orientation;
    char error[512];
} DzProgress;

typedef struct {
    int tile_size;         // even, e.g. 512
    int jpeg_quality;      // 1..100
    int threads;           // encoder threads
    long long max_memory;  // limit for band buffers, bytes
} DzOptions;

// Returns 0 on success, 1 if cancelled, -1 on error (message in p->error).
// fd is read from its current position and is not closed.
int dz_build(DzProgress *p, int fd, const char *pack_path, const char *index_path, const DzOptions *opt);
