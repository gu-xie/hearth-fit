#include <jni.h>
#include <limits.h>
#include <stdlib.h>
#include "CanonicalWire.h"

// Offsets are byte offsets into an ASCII subset of the original JSON, so the
// caller can slice the validated strings without a second UTF-8 decoding pass.
JNIEXPORT jlongArray JNICALL
Java_app_hearthfit_android_ui_health_CanonicalWire_scan(JNIEnv *env, jobject self, jbyteArray input) {
    jsize length = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return NULL;
    HFPage *page = hf_scan((const uint8_t *)bytes, length);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    if (!page) return NULL;

    if (page->count > (INT_MAX-7)/12) { hf_free(page); return NULL; }
    jsize n = 7 + 12*page->count;
    jlongArray result = (*env)->NewLongArray(env, n);
    if (result) {
        jlong *out = (*env)->GetLongArrayElements(env, result, NULL);
        if (out) {
            size_t i = 0;
#define SPAN(x) do { out[i++] = (x).start; out[i++] = (x).start + (x).length; } while (0)
            out[i++] = page->revision;
            SPAN(page->zone);
            SPAN(page->next);
            SPAN(page->changes);
            for (size_t index = 0; index < page->count; ++index) {
                HFRow row = page->rows[index];
                SPAN(row.kind);
                SPAN(row.id);
                SPAN(row.date);
                SPAN(row.data);
                out[i++] = row.revision;
                out[i++] = row.start_ms;
                out[i++] = row.active_ms;
                out[i++] = row.has_sets;
            }
            (*env)->ReleaseLongArrayElements(env, result, out, 0);
        }
    }
    hf_free(page);
    return result;
}
