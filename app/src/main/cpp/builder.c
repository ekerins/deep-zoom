#include "builder.h"

#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "encode.h"
#include "source.h"

#ifndef O_CLOEXEC
#define O_CLOEXEC 0
#endif

enum { ROWS_PER_READ = 16 };

typedef struct {
    int level, tx, ty, w, h;
    uint8_t *px;  // w * h * 4 bytes, premultiplied RGBA
} Job;

typedef struct {
    int w, h, tiles_x, tiles_y;
    uint8_t *band;   // tile_size rows of this level
    int band_rows;   // rows filled so far
    int band_index;  // tile row being filled
    uint64_t *offsets;
    uint32_t *lengths;
} Level;

typedef struct {
    DzProgress *p;
    const DzOptions *opt;
    int tile;
    int nlevels;
    Level *lv;
    int has_alpha, is_gray;

    pthread_mutex_t qm;
    pthread_cond_t not_empty, not_full;
    Job **q;
    int qcap, qhead, qcount, shutdown;

    pthread_mutex_t wm;  // guards writes to the pack file and the index arrays
    int out_fd;
    uint64_t write_pos;

    atomic_int failed;
    pthread_mutex_t fm;
    char fail_msg[256];

    pthread_t *threads;
    int nthreads;
} Ctx;

static void set_error(DzProgress *p, const char *msg) {
    snprintf(p->error, sizeof(p->error), "%s", msg);
}

static void fail(Ctx *c, const char *msg) {
    pthread_mutex_lock(&c->fm);
    if (!atomic_load(&c->failed)) {
        snprintf(c->fail_msg, sizeof(c->fail_msg), "%s", msg);
        atomic_store(&c->failed, 1);
    }
    pthread_mutex_unlock(&c->fm);
}

static void queue_push(Ctx *c, Job *j) {
    pthread_mutex_lock(&c->qm);
    while (c->qcount == c->qcap) pthread_cond_wait(&c->not_full, &c->qm);
    c->q[(c->qhead + c->qcount) % c->qcap] = j;
    c->qcount++;
    pthread_cond_signal(&c->not_empty);
    pthread_mutex_unlock(&c->qm);
}

static Job *queue_pop(Ctx *c) {
    pthread_mutex_lock(&c->qm);
    while (c->qcount == 0 && !c->shutdown) pthread_cond_wait(&c->not_empty, &c->qm);
    Job *j = NULL;
    if (c->qcount > 0) {
        j = c->q[c->qhead];
        c->qhead = (c->qhead + 1) % c->qcap;
        c->qcount--;
        pthread_cond_signal(&c->not_full);
    }
    pthread_mutex_unlock(&c->qm);
    return j;
}

static int write_all(int fd, const uint8_t *data, size_t len) {
    while (len > 0) {
        ssize_t n = write(fd, data, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        data += n;
        len -= (size_t)n;
    }
    return 0;
}

static int store_tile(Ctx *c, const Job *j, const Buf *b) {
    Level *lv = &c->lv[j->level];
    size_t idx = (size_t)j->ty * (size_t)lv->tiles_x + (size_t)j->tx;
    pthread_mutex_lock(&c->wm);
    int rc = write_all(c->out_fd, b->data, b->len);
    if (rc == 0) {
        lv->offsets[idx] = c->write_pos;
        lv->lengths[idx] = (uint32_t)b->len;
        c->write_pos += b->len;
    }
    pthread_mutex_unlock(&c->wm);
    return rc;
}

static void *worker(void *arg) {
    Ctx *c = (Ctx *)arg;
    TileEncoder *enc = encoder_new();
    Buf out = {0};
    char err[256];
    if (!enc) fail(c, "Out of memory");
    for (;;) {
        Job *j = queue_pop(c);
        if (!j) break;
        if (enc && !atomic_load(&c->failed) && !atomic_load(&c->p->cancel)) {
            int opaque = 1;
            if (c->has_alpha) {
                size_t n = (size_t)j->w * (size_t)j->h;
                for (size_t i = 0; i < n; i++) {
                    if (j->px[i * 4 + 3] != 255) { opaque = 0; break; }
                }
            }
            int rc = opaque ? encode_jpeg(enc, j->px, j->w, j->h, (size_t)j->w * 4, c->opt->jpeg_quality,
                                          c->is_gray, &out, err, sizeof(err))
                            : encode_png(enc, j->px, j->w, j->h, (size_t)j->w * 4, &out, err, sizeof(err));
            if (rc) {
                fail(c, err);
            } else if (store_tile(c, j, &out)) {
                fail(c, "Could not write the tile file. Is the storage full?");
            } else {
                atomic_fetch_add(&c->p->tiles_done, 1);
            }
        }
        free(j->px);
        free(j);
    }
    encoder_free(enc);
    buf_free(&out);
    return NULL;
}

// 2x2 box filter of rows a and b (b may be NULL for a final odd row).
// The rounding alternates between columns so repeated halving doesn't drift.
static void downsample_row(const uint8_t *a, const uint8_t *b, int sw, uint8_t *d) {
    int pairs = sw / 2;
    if (b) {
        for (int x = 0; x < pairs; x++) {
            const uint8_t *p = a + 8 * x, *q = b + 8 * x;
            unsigned r = 1 + (unsigned)(x & 1);
            uint8_t *o = d + 4 * x;
            o[0] = (uint8_t)((p[0] + p[4] + q[0] + q[4] + r) >> 2);
            o[1] = (uint8_t)((p[1] + p[5] + q[1] + q[5] + r) >> 2);
            o[2] = (uint8_t)((p[2] + p[6] + q[2] + q[6] + r) >> 2);
            o[3] = (uint8_t)((p[3] + p[7] + q[3] + q[7] + r) >> 2);
        }
        if (sw & 1) {
            const uint8_t *p = a + 8 * pairs, *q = b + 8 * pairs;
            uint8_t *o = d + 4 * pairs;
            for (int k = 0; k < 4; k++) o[k] = (uint8_t)((p[k] + q[k] + 1) >> 1);
        }
    } else {
        for (int x = 0; x < pairs; x++) {
            const uint8_t *p = a + 8 * x;
            uint8_t *o = d + 4 * x;
            for (int k = 0; k < 4; k++) o[k] = (uint8_t)((p[k] + p[k + 4] + 1) >> 1);
        }
        if (sw & 1) memcpy(d + 4 * pairs, a + 8 * pairs, 4);
    }
}

static int flush_band(Ctx *c, int L);

static int push_downsampled(Ctx *c, int L, const uint8_t *a, const uint8_t *b, int sw) {
    Level *lv = &c->lv[L];
    uint8_t *dst = lv->band + (size_t)lv->band_rows * (size_t)lv->w * 4;
    downsample_row(a, b, sw, dst);
    lv->band_rows++;
    if (lv->band_rows == c->tile) return flush_band(c, L);
    return 0;
}

// Cut the filled band of level L into tiles, queue them for encoding, and
// feed the band, halved, into the next level.
static int flush_band(Ctx *c, int L) {
    Level *lv = &c->lv[L];
    int rows = lv->band_rows;
    size_t stride = (size_t)lv->w * 4;
    for (int tx = 0; tx < lv->tiles_x; tx++) {
        if (atomic_load(&c->failed)) return -1;
        if (atomic_load(&c->p->cancel)) return 1;
        int x0 = tx * c->tile;
        int tw = lv->w - x0 < c->tile ? lv->w - x0 : c->tile;
        Job *j = (Job *)malloc(sizeof(Job));
        uint8_t *px = (uint8_t *)malloc((size_t)tw * (size_t)rows * 4);
        if (!j || !px) {
            free(j);
            free(px);
            fail(c, "Out of memory");
            return -1;
        }
        for (int y = 0; y < rows; y++)
            memcpy(px + (size_t)y * (size_t)tw * 4, lv->band + (size_t)y * stride + (size_t)x0 * 4,
                   (size_t)tw * 4);
        j->level = L;
        j->tx = tx;
        j->ty = lv->band_index;
        j->w = tw;
        j->h = rows;
        j->px = px;
        queue_push(c, j);
    }
    if (L + 1 < c->nlevels) {
        for (int y = 0; y < rows; y += 2) {
            const uint8_t *a = lv->band + (size_t)y * stride;
            const uint8_t *b = y + 1 < rows ? a + stride : NULL;
            int rc = push_downsampled(c, L + 1, a, b, lv->w);
            if (rc) return rc;
        }
    }
    lv->band_rows = 0;
    lv->band_index++;
    return 0;
}

static void le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}

static void le64(uint8_t *p, uint64_t v) {
    le32(p, (uint32_t)v);
    le32(p + 4, (uint32_t)(v >> 32));
}

static int write_index(Ctx *c, const char *path, const RowSource *src) {
    FILE *f = fopen(path, "wb");
    if (!f) return -1;
    uint8_t h[40];
    memcpy(h, "DZIX", 4);
    le32(h + 4, 1);
    le32(h + 8, (uint32_t)src->width);
    le32(h + 12, (uint32_t)src->height);
    le32(h + 16, (uint32_t)c->tile);
    le32(h + 20, (uint32_t)c->nlevels);
    le32(h + 24, (uint32_t)((c->has_alpha ? 1 : 0) | (c->is_gray ? 2 : 0)));
    le32(h + 28, (uint32_t)src->format);
    le32(h + 32, (uint32_t)src->progressive);
    le32(h + 36, (uint32_t)src->orientation);
    int ok = fwrite(h, 1, 40, f) == 40;
    for (int L = 0; ok && L < c->nlevels; L++) {
        Level *lv = &c->lv[L];
        uint8_t lh[16];
        le32(lh, (uint32_t)lv->w);
        le32(lh + 4, (uint32_t)lv->h);
        le32(lh + 8, (uint32_t)lv->tiles_x);
        le32(lh + 12, (uint32_t)lv->tiles_y);
        ok = fwrite(lh, 1, 16, f) == 16;
        size_t n = (size_t)lv->tiles_x * (size_t)lv->tiles_y;
        for (size_t i = 0; ok && i < n; i++) {
            uint8_t e[12];
            le64(e, lv->offsets[i]);
            le32(e + 8, lv->lengths[i]);
            ok = fwrite(e, 1, 12, f) == 12;
        }
    }
    if (fclose(f) != 0) ok = 0;
    return ok ? 0 : -1;
}

int dz_build(DzProgress *p, int fd, const char *pack_path, const char *index_path, const DzOptions *opt) {
    atomic_store(&p->phase, DZ_PHASE_OPENING);
    atomic_store(&p->rows_done, 0);
    atomic_store(&p->tiles_done, 0);
    p->error[0] = 0;

    Ctx c;
    memset(&c, 0, sizeof(c));
    c.p = p;
    c.opt = opt;
    c.tile = opt->tile_size;
    c.out_fd = -1;
    pthread_mutex_init(&c.qm, NULL);
    pthread_cond_init(&c.not_empty, NULL);
    pthread_cond_init(&c.not_full, NULL);
    pthread_mutex_init(&c.wm, NULL);
    pthread_mutex_init(&c.fm, NULL);

    int result = -1;
    RowSource *src = NULL;
    Reader r;
    int reader_ok = 0;
    char err[256];

    if (c.tile < 16 || (c.tile & 1)) {
        set_error(p, "Bad tile size");
        goto done;
    }
    if (reader_init(&r, fd, 1 << 20)) {
        set_error(p, "Out of memory");
        goto done;
    }
    reader_ok = 1;
    size_t have = reader_fill(&r, 8);
    static const uint8_t png_sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    if (have >= 3 && r.buf[r.pos] == 0xFF && r.buf[r.pos + 1] == 0xD8 && r.buf[r.pos + 2] == 0xFF) {
        src = jpeg_source_open(&r, err, sizeof(err));
    } else if (have >= 8 && memcmp(r.buf + r.pos, png_sig, 8) == 0) {
        src = png_source_open(&r, (size_t)opt->max_memory, err, sizeof(err));
    } else {
        snprintf(err, sizeof(err), r.error ? "Could not read the file" : "This isn't a JPEG or PNG file");
    }
    if (!src) {
        set_error(p, err);
        goto done;
    }
    c.has_alpha = src->has_alpha;
    c.is_gray = src->is_gray;
    atomic_store(&p->width, src->width);
    atomic_store(&p->height, src->height);
    atomic_store(&p->has_alpha, src->has_alpha);
    atomic_store(&p->is_gray, src->is_gray);
    atomic_store(&p->format, src->format);
    atomic_store(&p->progressive, src->progressive);
    atomic_store(&p->orientation, src->orientation);
    atomic_store(&p->total_rows, src->height);

    // Pyramid geometry.
    {
        int w = src->width, h = src->height, n = 1;
        while (w > c.tile || h > c.tile) {
            w = (w + 1) / 2;
            h = (h + 1) / 2;
            n++;
        }
        c.nlevels = n;
    }
    c.lv = (Level *)calloc((size_t)c.nlevels, sizeof(Level));
    if (!c.lv) {
        set_error(p, "Out of memory");
        goto done;
    }
    {
        long long total_tiles = 0, band_bytes = 0;
        int w = src->width, h = src->height;
        for (int L = 0; L < c.nlevels; L++) {
            Level *lv = &c.lv[L];
            lv->w = w;
            lv->h = h;
            lv->tiles_x = (w + c.tile - 1) / c.tile;
            lv->tiles_y = (h + c.tile - 1) / c.tile;
            total_tiles += (long long)lv->tiles_x * lv->tiles_y;
            band_bytes += (long long)w * c.tile * 4;
            w = (w + 1) / 2;
            h = (h + 1) / 2;
        }
        if (band_bytes > opt->max_memory) {
            snprintf(err, sizeof(err), "This image is too wide to process on this device (%d pixels).",
                     src->width);
            set_error(p, err);
            goto done;
        }
        atomic_store(&p->total_tiles, total_tiles);
        atomic_store(&p->levels, c.nlevels);
        for (int L = 0; L < c.nlevels; L++) {
            Level *lv = &c.lv[L];
            size_t n = (size_t)lv->tiles_x * (size_t)lv->tiles_y;
            lv->band = (uint8_t *)malloc((size_t)lv->w * (size_t)c.tile * 4);
            lv->offsets = (uint64_t *)calloc(n, sizeof(uint64_t));
            lv->lengths = (uint32_t *)calloc(n, sizeof(uint32_t));
            if (!lv->band || !lv->offsets || !lv->lengths) {
                set_error(p, "Not enough memory for an image this size");
                goto done;
            }
        }
    }

    c.out_fd = open(pack_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (c.out_fd < 0) {
        set_error(p, "Could not create the tile file");
        goto done;
    }
    {
        uint8_t h[16] = {'D', 'Z', 'P', 'K'};
        le32(h + 4, 1);
        if (write_all(c.out_fd, h, 16)) {
            set_error(p, "Could not write the tile file. Is the storage full?");
            goto done;
        }
        c.write_pos = 16;
    }

    c.nthreads = opt->threads < 1 ? 1 : (opt->threads > 32 ? 32 : opt->threads);
    c.qcap = c.nthreads * 2;
    c.q = (Job **)calloc((size_t)c.qcap, sizeof(Job *));
    c.threads = (pthread_t *)calloc((size_t)c.nthreads, sizeof(pthread_t));
    if (!c.q || !c.threads) {
        set_error(p, "Out of memory");
        goto done;
    }
    {
        int started = 0;
        for (int i = 0; i < c.nthreads; i++) {
            if (pthread_create(&c.threads[i], NULL, worker, &c) != 0) break;
            started++;
        }
        c.nthreads = started;
        if (started == 0) {
            set_error(p, "Could not start worker threads");
            goto done;
        }
    }

    atomic_store(&p->phase, DZ_PHASE_BUILDING);
    {
        Level *l0 = &c.lv[0];
        size_t stride = (size_t)l0->w * 4;
        int rows_read = 0, rc = 0;
        while (rows_read < src->height && rc == 0) {
            int n = ROWS_PER_READ;
            if (n > c.tile - l0->band_rows) n = c.tile - l0->band_rows;
            if (n > src->height - rows_read) n = src->height - rows_read;
            if (src->read_rows(src, l0->band + (size_t)l0->band_rows * stride, stride, n) != n) {
                fail(&c, src->err);
                rc = -1;
                break;
            }
            l0->band_rows += n;
            rows_read += n;
            atomic_store(&p->rows_done, rows_read);
            if (atomic_load(&p->cancel)) rc = 1;
            else if (atomic_load(&c.failed)) rc = -1;
            else if (l0->band_rows == c.tile) rc = flush_band(&c, 0);
        }
        // The last, partial band of each level, from the bottom up.
        for (int L = 0; L < c.nlevels && rc == 0; L++) {
            if (c.lv[L].band_rows > 0) rc = flush_band(&c, L);
        }
        result = rc;
    }

done:
    // Stop the workers; they finish (or discard) whatever is queued.
    if (c.threads && c.nthreads > 0) {
        pthread_mutex_lock(&c.qm);
        c.shutdown = 1;
        pthread_cond_broadcast(&c.not_empty);
        pthread_mutex_unlock(&c.qm);
        for (int i = 0; i < c.nthreads; i++) pthread_join(c.threads[i], NULL);
    }
    if (result == 0 && atomic_load(&c.failed)) result = -1;
    if (result == 0 && atomic_load(&p->cancel)) result = 1;
    if (result == -1 && atomic_load(&c.failed) && !p->error[0]) set_error(p, c.fail_msg);
    if (c.out_fd >= 0) {
        if (close(c.out_fd) != 0 && result == 0) {
            set_error(p, "Could not write the tile file. Is the storage full?");
            result = -1;
        }
    }
    if (result == 0) {
        atomic_store(&p->phase, DZ_PHASE_FINISHING);
        if (write_index(&c, index_path, src)) {
            set_error(p, "Could not write the index file. Is the storage full?");
            result = -1;
        }
    }
    if (result == -1 && !p->error[0]) set_error(p, "Unknown error");
    atomic_store(&p->phase, result == 0 ? DZ_PHASE_DONE : (result == 1 ? DZ_PHASE_CANCELLED : DZ_PHASE_ERROR));

    if (c.lv) {
        for (int L = 0; L < c.nlevels; L++) {
            free(c.lv[L].band);
            free(c.lv[L].offsets);
            free(c.lv[L].lengths);
        }
        free(c.lv);
    }
    free(c.q);
    free(c.threads);
    if (src) src->destroy(src);
    if (reader_ok) reader_free(&r);
    pthread_mutex_destroy(&c.qm);
    pthread_cond_destroy(&c.not_empty);
    pthread_cond_destroy(&c.not_full);
    pthread_mutex_destroy(&c.wm);
    pthread_mutex_destroy(&c.fm);
    return result;
}
