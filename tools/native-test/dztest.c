// Host test driver for the native builder.
//   dztest build  <image> <pack> <index> [tile] [quality] [threads]
//   dztest decode <image> <out.rgba>      (premultiplied RGBA rows, for decoder tests)
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "builder.h"
#include "source.h"

static double now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec * 1e-9;
}

typedef struct {
    DzProgress *p;
    int fd;
    const char *pack, *index;
    DzOptions opt;
    int rc;
} Run;

static void *run_build(void *arg) {
    Run *r = (Run *)arg;
    r->rc = dz_build(r->p, r->fd, r->pack, r->index, &r->opt);
    return NULL;
}

int main(int argc, char **argv) {
    if (argc >= 4 && strcmp(argv[1], "decode") == 0) {
        int fd = open(argv[2], O_RDONLY);
        if (fd < 0) { perror("open"); return 2; }
        Reader r;
        reader_init(&r, fd, 1 << 20);
        reader_fill(&r, 8);
        char err[256];
        RowSource *s = r.buf[0] == 0xFF ? jpeg_source_open(&r, err, sizeof err)
                                        : png_source_open(&r, (size_t)1 << 30, err, sizeof err);
        if (!s) { printf("ERROR %s\n", err); return 1; }
        FILE *out = fopen(argv[3], "wb");
        size_t stride = (size_t)s->width * 4;
        uint8_t *row = malloc(stride * 7);
        int y = 0;
        while (y < s->height) {
            int n = s->height - y < 7 ? s->height - y : 7;
            if (s->read_rows(s, row, stride, n) != n) { printf("ERROR %s\n", s->err); return 1; }
            fwrite(row, 1, stride * n, out);
            y += n;
        }
        fclose(out);
        printf("OK %d %d alpha=%d gray=%d progressive=%d orientation=%d\n", s->width, s->height, s->has_alpha,
               s->is_gray, s->progressive, s->orientation);
        s->destroy(s);
        reader_free(&r);
        free(row);
        close(fd);
        return 0;
    }
    if (argc >= 5 && strcmp(argv[1], "build") == 0) {
        Run run;
        memset(&run, 0, sizeof run);
        DzProgress *p = calloc(1, sizeof(DzProgress));
        run.p = p;
        run.fd = open(argv[2], O_RDONLY);
        if (run.fd < 0) { perror("open"); return 2; }
        run.pack = argv[3];
        run.index = argv[4];
        run.opt.tile_size = argc > 5 ? atoi(argv[5]) : 512;
        run.opt.jpeg_quality = argc > 6 ? atoi(argv[6]) : 90;
        run.opt.threads = argc > 7 ? atoi(argv[7]) : 2;
        run.opt.max_memory = 1LL << 30;
        int cancel_at = getenv("DZ_CANCEL_AT") ? atoi(getenv("DZ_CANCEL_AT")) : -1;
        double t0 = now();
        pthread_t th;
        pthread_create(&th, NULL, run_build, &run);
        int phase;
        do {
            usleep(20000);
            phase = atomic_load(&p->phase);
            if (cancel_at >= 0 && atomic_load(&p->tiles_done) >= cancel_at) atomic_store(&p->cancel, 1);
        } while (phase != DZ_PHASE_DONE && phase != DZ_PHASE_ERROR && phase != DZ_PHASE_CANCELLED);
        pthread_join(th, NULL);
        double dt = now() - t0;
        if (run.rc == 0) {
            printf("OK %d %d levels=%d tiles=%lld time=%.3f\n", atomic_load(&p->width), atomic_load(&p->height),
                   atomic_load(&p->levels), (long long)atomic_load(&p->tiles_done), dt);
        } else if (run.rc == 1) {
            printf("CANCELLED tiles=%lld\n", (long long)atomic_load(&p->tiles_done));
        } else {
            printf("ERROR %s\n", p->error);
        }
        close(run.fd);
        free(p);
        return run.rc == 0 ? 0 : 1;
    }
    fprintf(stderr, "usage: dztest build|decode ...\n");
    return 2;
}
