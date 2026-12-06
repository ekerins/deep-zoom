#include "reader.h"

#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int reader_init(Reader *r, int fd, size_t cap) {
    memset(r, 0, sizeof(*r));
    r->fd = fd;
    r->buf = (uint8_t *)malloc(cap);
    if (!r->buf) return -1;
    r->cap = cap;
    return 0;
}

void reader_free(Reader *r) {
    free(r->buf);
    r->buf = NULL;
}

size_t reader_fill(Reader *r, size_t n) {
    if (n > r->cap) n = r->cap;
    size_t avail = r->len - r->pos;
    if (avail >= n) return avail;
    if (r->pos > 0) {
        if (avail) memmove(r->buf, r->buf + r->pos, avail);
        r->pos = 0;
        r->len = avail;
    }
    while (r->len < n && !r->eof && !r->error) {
        ssize_t got = read(r->fd, r->buf + r->len, r->cap - r->len);
        if (got > 0) {
            r->len += (size_t)got;
        } else if (got == 0) {
            r->eof = 1;
        } else if (errno != EINTR) {
            r->error = 1;
        }
    }
    return r->len - r->pos;
}

size_t reader_read(Reader *r, void *dst, size_t n) {
    uint8_t *out = (uint8_t *)dst;
    size_t done = 0;
    while (done < n) {
        size_t avail = r->len - r->pos;
        if (avail == 0) {
            // Large reads bypass the buffer.
            if (n - done >= r->cap) {
                ssize_t got = read(r->fd, out + done, n - done);
                if (got > 0) { done += (size_t)got; continue; }
                if (got == 0) { r->eof = 1; break; }
                if (errno == EINTR) continue;
                r->error = 1;
                break;
            }
            avail = reader_fill(r, 1);
            if (avail == 0) break;
        }
        size_t take = n - done < avail ? n - done : avail;
        memcpy(out + done, r->buf + r->pos, take);
        r->pos += take;
        done += take;
    }
    return done;
}

int reader_skip(Reader *r, uint64_t n) {
    while (n > 0) {
        size_t avail = r->len - r->pos;
        if (avail == 0) {
            avail = reader_fill(r, 1);
            if (avail == 0) return -1;
        }
        size_t take = n < avail ? (size_t)n : avail;
        r->pos += take;
        n -= take;
    }
    return 0;
}
