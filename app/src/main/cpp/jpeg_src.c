// Streaming JPEG decoder on libjpeg-turbo: one pass, top to bottom, so memory
// use is a few rows regardless of image size. (Progressive JPEGs are the
// exception: libjpeg has to buffer the whole image's coefficients.)
#include <setjmp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "jerror.h"
#include "jpeglib.h"
#include "exif.h"
#include "source.h"

typedef struct {
    struct jpeg_error_mgr pub;
    jmp_buf jb;
    char msg[JMSG_LENGTH_MAX];
} ErrMgr;

static void err_exit(j_common_ptr c) {
    ErrMgr *e = (ErrMgr *)c->err;
    (*c->err->format_message)(c, e->msg);
    longjmp(e->jb, 1);
}

static void silent_message(j_common_ptr c) { (void)c; }

typedef struct {
    struct jpeg_source_mgr pub;
    Reader *r;
} SrcMgr;

static const JOCTET fake_eoi[2] = {0xFF, JPEG_EOI};

static void src_init(j_decompress_ptr c) { (void)c; }

static boolean src_fill(j_decompress_ptr c) {
    SrcMgr *s = (SrcMgr *)c->src;
    Reader *r = s->r;
    size_t avail = r->len - r->pos;
    if (avail == 0) avail = reader_fill(r, 1);
    if (avail == 0) {
        // Truncated file: libjpeg fills the rest of the image with grey.
        WARNMS(c, JWRN_JPEG_EOF);
        s->pub.next_input_byte = fake_eoi;
        s->pub.bytes_in_buffer = 2;
        return TRUE;
    }
    s->pub.next_input_byte = r->buf + r->pos;
    s->pub.bytes_in_buffer = avail;
    r->pos = r->len;  // libjpeg now owns these bytes
    return TRUE;
}

static void src_skip(j_decompress_ptr c, long n) {
    SrcMgr *s = (SrcMgr *)c->src;
    if (n <= 0) return;
    if ((size_t)n <= s->pub.bytes_in_buffer) {
        s->pub.next_input_byte += n;
        s->pub.bytes_in_buffer -= (size_t)n;
        return;
    }
    uint64_t rest = (uint64_t)n - s->pub.bytes_in_buffer;
    s->pub.next_input_byte = NULL;
    s->pub.bytes_in_buffer = 0;
    reader_skip(s->r, rest);  // at EOF the next fill inserts a fake EOI
}

static void src_term(j_decompress_ptr c) { (void)c; }

typedef struct {
    RowSource base;
    struct jpeg_decompress_struct cinfo;
    ErrMgr jerr;
    SrcMgr src;
    int cmyk;      // decoding to CMYK, converted to RGB here
    int inverted;  // Adobe CMYK, stored inverted
    int started;   // jpeg_start_decompress has been called
    uint8_t *cmyk_rows;
} JpegSource;

enum { ROWS_PER_CALL = 16 };

static void cmyk_to_rgba(const uint8_t *src, uint8_t *dst, int width, int inverted) {
    for (int x = 0; x < width; x++, src += 4, dst += 4) {
        unsigned c = src[0], m = src[1], y = src[2], k = src[3];
        if (!inverted) { c = 255 - c; m = 255 - m; y = 255 - y; k = 255 - k; }
        dst[0] = div255(c * k);
        dst[1] = div255(m * k);
        dst[2] = div255(y * k);
        dst[3] = 255;
    }
}

static int jpeg_src_read_rows(RowSource *s, uint8_t *dst, size_t stride, int nrows) {
    JpegSource *j = (JpegSource *)s;
    if (setjmp(j->jerr.jb)) {
        snprintf(s->err, sizeof(s->err), "JPEG error: %s", j->jerr.msg);
        return -1;
    }
    if (!j->started) {
        // For progressive JPEGs this reads the whole file, so it is done here
        // (while progress is being shown) rather than when the file is opened.
        jpeg_start_decompress(&j->cinfo);
        j->started = 1;
        if ((int)j->cinfo.output_width != s->width || (int)j->cinfo.output_height != s->height) {
            snprintf(s->err, sizeof(s->err), "JPEG error: unexpected output size");
            return -1;
        }
        if (j->cmyk) {
            j->cmyk_rows = (uint8_t *)malloc((size_t)j->cinfo.output_width * 4 * ROWS_PER_CALL);
            if (!j->cmyk_rows) ERREXIT(&j->cinfo, JERR_OUT_OF_MEMORY);
        }
    }
    int done = 0;
    while (done < nrows) {
        if (j->cinfo.output_scanline >= j->cinfo.output_height) {
            snprintf(s->err, sizeof(s->err), "JPEG error: image ended early");
            return -1;
        }
        JSAMPROW rows[ROWS_PER_CALL];
        int want = nrows - done;
        if (want > ROWS_PER_CALL) want = ROWS_PER_CALL;
        for (int k = 0; k < want; k++) {
            rows[k] = j->cmyk ? j->cmyk_rows + (size_t)k * j->cinfo.output_width * 4
                              : dst + (size_t)(done + k) * stride;
        }
        JDIMENSION got = jpeg_read_scanlines(&j->cinfo, rows, (JDIMENSION)want);
        if (got == 0) {
            snprintf(s->err, sizeof(s->err), "JPEG error: no data");
            return -1;
        }
        if (j->cmyk) {
            for (JDIMENSION k = 0; k < got; k++) {
                cmyk_to_rgba(rows[k], dst + (size_t)(done + (int)k) * stride,
                             (int)j->cinfo.output_width, j->inverted);
            }
        }
        done += (int)got;
    }
    return done;
}

static void jpeg_src_destroy(RowSource *s) {
    JpegSource *j = (JpegSource *)s;
    jpeg_destroy_decompress(&j->cinfo);
    free(j->cmyk_rows);
    free(j);
}

RowSource *jpeg_source_open(Reader *r, char *err, size_t errlen) {
    JpegSource *j = (JpegSource *)calloc(1, sizeof(JpegSource));
    if (!j) {
        snprintf(err, errlen, "Out of memory");
        return NULL;
    }
    j->cinfo.err = jpeg_std_error(&j->jerr.pub);
    j->jerr.pub.error_exit = err_exit;
    j->jerr.pub.output_message = silent_message;
    if (setjmp(j->jerr.jb)) {
        snprintf(err, errlen, "JPEG error: %s", j->jerr.msg);
        jpeg_destroy_decompress(&j->cinfo);
        free(j->cmyk_rows);
        free(j);
        return NULL;
    }
    jpeg_create_decompress(&j->cinfo);
    j->src.r = r;
    j->src.pub.init_source = src_init;
    j->src.pub.fill_input_buffer = src_fill;
    j->src.pub.skip_input_data = src_skip;
    j->src.pub.resync_to_restart = jpeg_resync_to_restart;
    j->src.pub.term_source = src_term;
    j->src.pub.next_input_byte = NULL;
    j->src.pub.bytes_in_buffer = 0;
    j->cinfo.src = &j->src.pub;

    // Keep APP1 (EXIF) so the orientation can be read without a second pass over the file.
    jpeg_save_markers(&j->cinfo, JPEG_APP0 + 1, 0xFFFF);
    jpeg_read_header(&j->cinfo, TRUE);
    j->base.orientation = 1;
    for (jpeg_saved_marker_ptr m = j->cinfo.marker_list; m; m = m->next) {
        if (m->marker == JPEG_APP0 + 1 && m->data_length > 6 && memcmp(m->data, "Exif\0\0", 6) == 0) {
            j->base.orientation = exif_orientation(m->data, m->data_length);
            break;
        }
    }
    J_COLOR_SPACE cs = j->cinfo.jpeg_color_space;
    if (cs == JCS_CMYK || cs == JCS_YCCK) {
        j->cmyk = 1;
        j->inverted = j->cinfo.saw_Adobe_marker;
        j->cinfo.out_color_space = JCS_CMYK;
    } else {
        // libjpeg-turbo writes RGBA directly, with alpha = 255.
        j->cinfo.out_color_space = JCS_EXT_RGBA;
    }
    j->cinfo.dct_method = JDCT_ISLOW;
    j->base.progressive = j->cinfo.progressive_mode ? 1 : 0;
    j->base.is_gray = cs == JCS_GRAYSCALE;
    j->base.has_alpha = 0;
    j->base.format = DZ_FORMAT_JPEG;

    j->base.width = (int)j->cinfo.image_width;
    j->base.height = (int)j->cinfo.image_height;
    j->base.read_rows = jpeg_src_read_rows;
    j->base.destroy = jpeg_src_destroy;
    return &j->base;
}
