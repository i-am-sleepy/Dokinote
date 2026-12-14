// Bridge to LibreOffice's slide-show functions (Claude B, slides/).
//
// The engine we ship (LibreOffice 26.2.7.3) already contains the data and renderer Collabora Online uses for its
// slide show: getPresentationInfo() (slides, notes, transitions, the animation timeline), createSlideRenderer() and
// renderNextSlideLayer() (the slide painted as background + one picture per animated object). The Java binding
// (org.libreoffice.kit.Document) does not expose them, so this tiny library calls them through the engine's C API.
// The struct layout comes from the headers of the same tag (include/LibreOfficeKit, MPL-2.0); nSize is checked so an
// engine without these functions is detected instead of crashing.
#define LOK_USE_UNSTABLE_API 1
#include <jni.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#include "LibreOfficeKit/LibreOfficeKit.h"

namespace {

LibreOfficeKitDocument* docOf(JNIEnv* env, jobject handle)
{
    if (!handle)
        return nullptr;
    return static_cast<LibreOfficeKitDocument*>(env->GetDirectBufferAddress(handle));
}

bool supported(LibreOfficeKitDocument* d)
{
    return d && d->pClass
           && d->pClass->nSize >= offsetof(LibreOfficeKitDocumentClass, renderNextSlideLayer) + sizeof(void*)
           && d->pClass->getPresentationInfo && d->pClass->createSlideRenderer
           && d->pClass->renderNextSlideLayer && d->pClass->postSlideshowCleanup;
}

jbyteArray toBytes(JNIEnv* env, const char* data, size_t n)
{
    jbyteArray r = env->NewByteArray(static_cast<jsize>(n));
    if (r && n)
        env->SetByteArrayRegion(r, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(data));
    return r;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL Java_app_dokinote_office_lok_SlideshowNative_supported(JNIEnv* env, jclass, jobject handle)
{
    return supported(docOf(env, handle)) ? JNI_TRUE : JNI_FALSE;
}

/// The presentation as JSON (UTF-8 bytes), or null.
JNIEXPORT jbyteArray JNICALL Java_app_dokinote_office_lok_SlideshowNative_info(JNIEnv* env, jclass, jobject handle)
{
    LibreOfficeKitDocument* d = docOf(env, handle);
    if (!supported(d))
        return nullptr;
    char* s = d->pClass->getPresentationInfo(d);
    if (!s)
        return nullptr;
    jbyteArray r = toBytes(env, s, strlen(s));
    free(s);
    return r;
}

/// Starts rendering one slide in layers. Returns {width, height} in pixels (the engine may adjust the size), or null.
JNIEXPORT jintArray JNICALL Java_app_dokinote_office_lok_SlideshowNative_begin(
    JNIEnv* env, jclass, jobject handle, jstring hash, jint slide, jint width, jint height, jboolean background,
    jboolean master)
{
    LibreOfficeKitDocument* d = docOf(env, handle);
    if (!supported(d) || !hash)
        return nullptr;
    const char* h = env->GetStringUTFChars(hash, nullptr);
    unsigned w = static_cast<unsigned>(width);
    unsigned ht = static_cast<unsigned>(height);
    bool ok = d->pClass->createSlideRenderer(d, h, slide, &w, &ht, background == JNI_TRUE, master == JNI_TRUE);
    env->ReleaseStringUTFChars(hash, h);
    if (!ok)
        return nullptr;
    jint out[2] = { static_cast<jint>(w), static_cast<jint>(ht) };
    jintArray r = env->NewIntArray(2);
    if (r)
        env->SetIntArrayRegion(r, 0, 2, out);
    return r;
}

/// Paints the next layer into [buffer] (a direct buffer, at least width*height*4 bytes). Returns
/// [done(1 byte: 1 = no more layers), isBitmap(1 byte), scale (8 bytes, little-endian double), json (UTF-8)], or null.
JNIEXPORT jbyteArray JNICALL Java_app_dokinote_office_lok_SlideshowNative_next(
    JNIEnv* env, jclass, jobject handle, jobject buffer)
{
    LibreOfficeKitDocument* d = docOf(env, handle);
    if (!supported(d) || !buffer)
        return nullptr;
    unsigned char* px = static_cast<unsigned char*>(env->GetDirectBufferAddress(buffer));
    if (!px)
        return nullptr;
    bool isBitmap = false;
    double scale = 1.0;
    char* json = nullptr;
    bool done = d->pClass->renderNextSlideLayer(d, px, &isBitmap, &scale, &json);
    size_t n = json ? strlen(json) : 0;
    jbyteArray r = env->NewByteArray(static_cast<jsize>(10 + n));
    if (r) {
        jbyte head[10];
        head[0] = done ? 1 : 0;
        head[1] = isBitmap ? 1 : 0;
        memcpy(head + 2, &scale, 8);
        env->SetByteArrayRegion(r, 0, 10, head);
        if (n)
            env->SetByteArrayRegion(r, 10, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(json));
    }
    free(json);
    return r;
}

JNIEXPORT void JNICALL Java_app_dokinote_office_lok_SlideshowNative_cleanup(JNIEnv* env, jclass, jobject handle)
{
    LibreOfficeKitDocument* d = docOf(env, handle);
    if (supported(d))
        d->pClass->postSlideshowCleanup(d);
}

} // extern "C"
