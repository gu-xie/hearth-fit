#include "CanonicalWire.h"
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>

// A recognizer for the server's compact serialization. Each required field
// occurs exactly once. No recursion, string unescaping or object graph.
typedef struct {
    const uint8_t *bytes;
    size_t pos, end;
} Reader;

static bool match(Reader *r, const char *text, size_t n) {
    if (r->end - r->pos < n || memcmp(r->bytes + r->pos, text, n)) return false;
    r->pos += n;
    return true;
}
#define IS(s) match(r, s, sizeof(s)-1)
#define NEED(test) do { if (!(test)) return false; } while (0)
#define TAKE(s) NEED(IS(s))
#define FIELD(s) TAKE(",\"" s "\":")

static bool string(Reader *r, HFSpan *out) {
    TAKE("\"");
    size_t start = r->pos;
    while (r->pos < r->end) {
        uint8_t c = r->bytes[r->pos++];
        if (c == '"') {
            if (out) *out = (HFSpan){start, r->pos-start-1};
            return true;
        }
        NEED(c >= 32 && c < 127 && c != '\\');
    }
    return false;
}

static int compare(Reader *r, HFSpan a, HFSpan b) {
    size_t n = a.length < b.length ? a.length : b.length;
    int order = memcmp(r->bytes+a.start, r->bytes+b.start, n);
    return order ? order : (a.length > b.length) - (a.length < b.length);
}

static bool integer(Reader *r, int64_t *out) {
    bool negative = IS("-");
    if (r->pos == r->end) return false;
    if (IS("0")) {
        if (out) *out = 0;
        return !negative;
    }
    size_t start = r->pos;
    int64_t n = 0;
    while (r->pos < r->end) {
        int digit = r->bytes[r->pos] - '0';
        if (digit < 0 || digit > 9) break;
        n = n * 10 + digit;
        NEED(n <= 9007199254740991LL);
        r->pos++;
    }
    if (out) *out = negative ? -n : n;
    return start != r->pos;
}

static bool small(Reader *r) {
    int64_t n;
    return integer(r, &n) && n >= INT32_MIN && n <= INT32_MAX;
}

static bool date(Reader *r, HFSpan *out) {
    NEED(string(r, out) && out->length == 10);
    const uint8_t *s = r->bytes + out->start;
    int ymd = 0;
    for (int i = 0; i < 10; i++) {
        if (i == 4 || i == 7) { NEED(s[i] == '-'); continue; }
        NEED(s[i] >= '0' && s[i] <= '9');
        ymd = ymd*10 + s[i]-'0';
    }
    int year = ymd/10000, month = ymd/100%100, day = ymd%100;
    static const int days[] = {0,31,28,31,30,31,30,31,31,30,31,30,31};
    bool leap = year%4 == 0 && (year%100 != 0 || year%400 == 0);
    return year >= 1583 && month >= 1 && month <= 12 && day >= 1 &&
        day <= days[month] + (month == 2 && leap);
}

static bool strings(Reader *r) {
    TAKE("[");
    if (IS("]")) return true;
    HFSpan last = {0}, value;
    do {
        NEED(string(r, &value) && compare(r, last, value) <= 0);
        last = value;
    } while (IS(","));
    return IS("]");
}

static bool sources(Reader *r) {
    TAKE("[");
    HFSpan ecosystem, origin, device, a = {0}, b = {0}, c = {0};
    do {
        TAKE("{\"device_id\":"); NEED(string(r, &device));
        FIELD("ecosystem"); NEED(string(r, &ecosystem));
        FIELD("origin_record_id"); NEED(string(r, &origin));
        FIELD("revision"); NEED(integer(r, NULL)); TAKE("}");
        int order = compare(r, a, ecosystem);
        if (!order) order = compare(r, b, origin);
        if (!order) order = compare(r, c, device);
        NEED(order <= 0);
        a = ecosystem; b = origin; c = device;
    } while (IS(","));
    return IS("]");
}

static bool sets(Reader *r, HFRow *row) {
    TAKE("[");
    if (IS("]")) return true;
    row->has_sets = 1;
    HFSpan last = {0}, id;
    do {
        TAKE("{\"exercise\":"); NEED(string(r, NULL));
        FIELD("id"); NEED(string(r, &id) && compare(r, last, id) <= 0);
        FIELD("reps"); NEED(small(r));
        FIELD("weight_g"); NEED(IS("null") || integer(r, NULL)); TAKE("}");
        last = id;
    } while (IS(","));
    return IS("]");
}

static bool workout(Reader *r, HFRow *row) {
    int64_t effort, end;
    FIELD("active_ms"); NEED(integer(r, &row->active_ms) && row->active_ms >= 0);
    FIELD("date"); NEED(date(r, &row->date));
    FIELD("distance_mm"); NEED(IS("null") || integer(r, NULL));
    FIELD("effort"); NEED(integer(r, &effort) && effort >= 1 && effort <= 10);
    FIELD("effort_method"); NEED(string(r, NULL));
    FIELD("end_ms"); NEED(integer(r, &end));
    FIELD("hr"); TAKE("{\"ecosystems\":"); NEED(strings(r));
    FIELD("mean_bpm"); NEED(IS("null") || small(r));
    FIELD("peak_bpm"); NEED(IS("null") || small(r));
    FIELD("sample_count"); NEED(small(r)); TAKE("}");
    FIELD("review_ids"); NEED(strings(r));
    FIELD("sets"); NEED(sets(r, row));
    FIELD("sources"); NEED(sources(r));
    FIELD("start_ms"); NEED(integer(r, &row->start_ms) && row->start_ms <= end);
    FIELD("subtype"); NEED(string(r, NULL));
    FIELD("title"); NEED(IS("null") || string(r, NULL));
    return IS("}");
}

static bool counts(Reader *r) {
    TAKE("{");
    if (IS("}")) return true;
    HFSpan last = {0}, key;
    do {
        NEED(string(r, &key) && compare(r, last, key) < 0);
        last = key;
        TAKE(":"); NEED(small(r));
    } while (IS(","));
    return IS("}");
}

static bool day(Reader *r, HFRow *row) {
    FIELD("date"); NEED(date(r, &row->date) && compare(r, row->id, row->date) == 0);
    FIELD("distance_mm"); NEED(IS("null") || integer(r, NULL));
    FIELD("hrv_method"); NEED(IS("null") || string(r, NULL));
    FIELD("hrv_milli_ms"); NEED(IS("null") || small(r));
    FIELD("readiness"); NEED(IS("null") || small(r));
    FIELD("rhr_milli_bpm"); NEED(IS("null") || small(r));
    FIELD("sleep"); TAKE("null");
    FIELD("source_counts"); NEED(counts(r));
    FIELD("steps"); NEED(IS("null") || small(r));
    FIELD("strain_milli"); NEED(IS("null") || small(r));
    FIELD("workout_efforts"); TAKE("[");
    if (!IS("]")) {
        HFSpan last = {0}, id;
        do {
            TAKE("{\"effort\":"); NEED(small(r));
            FIELD("id"); NEED(string(r, &id) && compare(r, last, id) <= 0);
            TAKE("}"); last = id;
        } while (IS(","));
        TAKE("]");
    }
    return IS("}");
}

static bool record(Reader *r, HFRow *row, int64_t revision) {
    TAKE("{\"revision\":");
    NEED(integer(r, &row->revision) && row->revision > 0 && row->revision <= revision);
    FIELD("kind"); NEED(string(r, &row->kind));
    FIELD("id"); NEED(string(r, &row->id) && row->id.length);
    NEED(r->bytes[row->id.start] != ' ');
    FIELD("data"); row->data.start = r->pos;
    const uint8_t *kind = r->bytes + row->kind.start;
    if ((row->kind.length == 7 && !memcmp(kind, "workout", 7)) ||
        (row->kind.length == 3 && !memcmp(kind, "day", 3))) {
        TAKE("{\"active_energy_mkcal\":"); NEED(IS("null") || integer(r, NULL));
        NEED(row->kind.length == 3 ? day(r,row) : workout(r,row));
    } else if (row->kind.length == 7 && !memcmp(kind, "sources", 7)) {
        NEED(row->id.length == 3 && !memcmp(r->bytes+row->id.start, "all", 3));
        TAKE("{\"source_counts\":"); NEED(counts(r)); TAKE("}");
    } else {
        NEED(row->kind.length == 5 && !memcmp(kind, "today", 5) && compare(r, row->kind, row->id) == 0);
        TAKE("{\"date\":"); NEED(date(r, &row->date));
        FIELD("message"); NEED(IS("null") || string(r, NULL));
        FIELD("readiness"); NEED(IS("null") || small(r));
        FIELD("sleep"); TAKE("null");
        FIELD("steps"); NEED(IS("null") || small(r));
        FIELD("strain_milli"); NEED(IS("null") || small(r)); TAKE("}");
    }
    row->data.length = r->pos - row->data.start;
    FIELD("replaced_by"); return IS("null}");
}

static bool scan(Reader *r, HFPage *page) {
    TAKE("{\"version\":1");
    FIELD("revision"); NEED(integer(r, &page->revision) && page->revision >= 0);
    FIELD("reporting_time_zone"); NEED(string(r, &page->zone));
    FIELD("records"); TAKE("[");
    size_t capacity = 0;
    if (!IS("]")) {
        do {
            if (capacity == page->count) {
                NEED(capacity <= SIZE_MAX / sizeof(HFRow) / 2);
                capacity = capacity ? capacity*2 : 16;
                HFRow *rows = realloc(page->rows, capacity*sizeof(HFRow));
                NEED(rows);
                page->rows = rows;
            }
            HFRow row = {0};
            NEED(record(r, &row, page->revision));
            page->rows[page->count++] = row;
        } while (IS(","));
        TAKE("]");
    }
    FIELD("next_cursor");
    if (IS("null")) {
        FIELD("changes_cursor"); NEED(string(r, &page->changes) && page->changes.length);
    } else {
        NEED(string(r, &page->next) && page->next.length);
        FIELD("changes_cursor"); TAKE("null");
    }
    return IS("}") && r->pos == r->end;
}

void hf_free(HFPage *page) {
    if (page) { free(page->rows); free(page); }
}

HFPage *hf_scan(const uint8_t *bytes, size_t count) {
    Reader r = {bytes, 0, count};
    HFPage *page = calloc(1, sizeof(HFPage));
    if (page && scan(&r, page)) return page;
    hf_free(page);
    return NULL;
}
