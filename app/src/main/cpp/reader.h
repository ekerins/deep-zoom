// Buffered sequential reader over a file descriptor. Works with pipes as well as
// files, because the decoders only ever read forwards.
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
    int fd;
    uint8_t *buf;
    size_t cap;   // buffer capacity
    size_t pos;   // next unread byte
    size_t len;   // bytes of valid data in buf
    int eof;      // read() returned 0
    int error;    // read() failed
} Reader;

int reader_init(Reader *r, int fd, size_t cap);
void reader_free(Reader *r);
// Make at least n bytes (n <= cap) available at buf+pos. Returns the number
// available, which is less than n only at end of file or on error.
size_t reader_fill(Reader *r, size_t n);
// Copy up to n bytes into dst. Returns the number copied.
size_t reader_read(Reader *r, void *dst, size_t n);
// Skip n bytes. Returns 0 on success, -1 if the file ended first.
int reader_skip(Reader *r, uint64_t n);
