#ifndef CANONICAL_WIRE_H
#define CANONICAL_WIRE_H
#include <stdint.h>
#include <stddef.h>

typedef struct { size_t start, length; } HFSpan;
typedef struct {
    HFSpan kind, id, date, data;
    int64_t revision, start_ms, active_ms;
    int has_sets;
} HFRow;
typedef struct {
    HFSpan zone, next, changes;
    int64_t revision;
    size_t count;
    HFRow *rows;
} HFPage;

// Only accepts already normalized v1 upserts. Any other representation
// returns NULL for normal decoding, including escapes and unordered arrays.
HFPage *hf_scan(const uint8_t *bytes, size_t count);
void hf_free(HFPage *page);
#endif
