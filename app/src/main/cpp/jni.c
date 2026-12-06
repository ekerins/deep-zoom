// JNI bridge for com.ekerins.deepzoom.build.NativeBuilder.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "builder.h"

#define FN(name) Java_com_ekerins_deepzoom_build_NativeBuilder_##name

JNIEXPORT jlong JNICALL FN(create)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    DzProgress *p = (DzProgress *)calloc(1, sizeof(DzProgress));
    return (jlong)(intptr_t)p;
}

JNIEXPORT void JNICALL FN(destroy)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    free((DzProgress *)(intptr_t)h);
}

JNIEXPORT void JNICALL FN(cancel)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    DzProgress *p = (DzProgress *)(intptr_t)h;
    if (p) atomic_store(&p->cancel, 1);
}

// out: phase, rowsDone, totalRows, tilesDone, totalTiles, width, height,
//      hasAlpha, isGray, format, progressive, levels, orientation
JNIEXPORT void JNICALL FN(progress)(JNIEnv *env, jclass cls, jlong h, jlongArray out) {
    (void)cls;
    DzProgress *p = (DzProgress *)(intptr_t)h;
    if (!p) return;
    jlong v[13] = {
        atomic_load(&p->phase),     atomic_load(&p->rows_done),   atomic_load(&p->total_rows),
        atomic_load(&p->tiles_done), atomic_load(&p->total_tiles), atomic_load(&p->width),
        atomic_load(&p->height),     atomic_load(&p->has_alpha),   atomic_load(&p->is_gray),
        atomic_load(&p->format),     atomic_load(&p->progressive), atomic_load(&p->levels),
        atomic_load(&p->orientation),
    };
    jsize n = (*env)->GetArrayLength(env, out);
    (*env)->SetLongArrayRegion(env, out, 0, n < 13 ? n : 13, v);
}

JNIEXPORT jstring JNICALL FN(error)(JNIEnv *env, jclass cls, jlong h) {
    (void)cls;
    DzProgress *p = (DzProgress *)(intptr_t)h;
    return (*env)->NewStringUTF(env, p && p->error[0] ? p->error : "");
}

// Blocks until done. Returns 0 on success, 1 if cancelled, -1 on error.
JNIEXPORT jint JNICALL FN(build)(JNIEnv *env, jclass cls, jlong h, jint fd, jstring pack, jstring index,
                                 jint tileSize, jint quality, jint threads, jlong maxMemory) {
    (void)cls;
    DzProgress *p = (DzProgress *)(intptr_t)h;
    if (!p) return -1;
    int own = dup(fd);
    if (own < 0) {
        strcpy(p->error, "Could not open the file");
        atomic_store(&p->phase, DZ_PHASE_ERROR);
        return -1;
    }
    const char *pack_path = (*env)->GetStringUTFChars(env, pack, NULL);
    const char *index_path = (*env)->GetStringUTFChars(env, index, NULL);
    DzOptions opt = {tileSize, quality, threads, maxMemory};
    int rc = dz_build(p, own, pack_path, index_path, &opt);
    (*env)->ReleaseStringUTFChars(env, pack, pack_path);
    (*env)->ReleaseStringUTFChars(env, index, index_path);
    close(own);
    return rc;
}
