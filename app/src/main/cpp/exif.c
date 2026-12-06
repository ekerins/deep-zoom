#include "exif.h"

#include <string.h>

static unsigned rd16(const uint8_t *p, int le) {
    return le ? (unsigned)(p[0] | (p[1] << 8)) : (unsigned)((p[0] << 8) | p[1]);
}

static uint32_t rd32(const uint8_t *p, int le) {
    return le ? ((uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24))
              : (((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | (uint32_t)p[3]);
}

int exif_orientation(const uint8_t *data, size_t len) {
    if (len >= 6 && memcmp(data, "Exif\0\0", 6) == 0) {
        data += 6;
        len -= 6;
    }
    if (len < 8) return 1;
    int le;
    if (data[0] == 'I' && data[1] == 'I') le = 1;
    else if (data[0] == 'M' && data[1] == 'M') le = 0;
    else return 1;
    if (rd16(data + 2, le) != 42) return 1;
    uint32_t ifd = rd32(data + 4, le);
    if (ifd < 8 || ifd > len - 2) return 1;
    unsigned n = rd16(data + ifd, le);
    size_t pos = (size_t)ifd + 2;
    for (unsigned i = 0; i < n; i++, pos += 12) {
        if (pos + 12 > len) return 1;
        unsigned tag = rd16(data + pos, le);
        if (tag != 0x0112) continue;
        unsigned type = rd16(data + pos + 2, le);
        uint32_t count = rd32(data + pos + 4, le);
        if (count < 1) return 1;
        unsigned v;
        if (type == 3) v = rd16(data + pos + 8, le);           // SHORT, stored in the value field
        else if (type == 4) v = rd32(data + pos + 8, le);      // LONG (non-standard)
        else if (type == 1 || type == 7) v = data[pos + 8];    // BYTE (non-standard)
        else return 1;
        return v >= 1 && v <= 8 ? (int)v : 1;
    }
    return 1;
}
