// Minimal EXIF reader: just the orientation tag.
#pragma once
#include <stddef.h>
#include <stdint.h>

// data: a TIFF header and IFDs (the EXIF payload after any "Exif\0\0" prefix,
// which is skipped if present). Returns the orientation, 1-8, or 1 if absent
// or invalid.
int exif_orientation(const uint8_t *data, size_t len);
