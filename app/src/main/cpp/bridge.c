#include <jni.h>
#include <stdlib.h>
#include <time.h>
#include "qjs/quickjs.h"

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t) ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}
static int expired(JSContext *ctx, void *end) {
    return now_ms() > *(int64_t *)end;
}

// Each call owns a fresh runtime. No module loader, libc, JNI or I/O objects in JS.
JNIEXPORT jbyteArray JNICALL Java_dev_tavern_nativechat_Engine_evaluate(
        JNIEnv *env, jobject self, jbyteArray input) {
    jbyteArray result = NULL;
    jsize n = (*env)->GetArrayLength(env, input);
    if (n > 16 * 1024 * 1024) return NULL;
    JSRuntime *rt = JS_NewRuntime();
    if (!rt) return NULL;
    JS_SetMemoryLimit(rt, 64 * 1024 * 1024);
    JS_SetMaxStackSize(rt, 384 * 1024);
    int64_t end = now_ms() + 1200;
    JS_SetInterruptHandler(rt, expired, &end);
    JSContext *ctx = JS_NewContext(rt);
    if (!ctx) goto cleanup;
    char *source = malloc(n + 1);
    if (!source) goto cleanup;
    (*env)->GetByteArrayRegion(env, input, 0, n, (jbyte*)source);
    source[n] = 0;
    JSValue promise = JS_Eval(ctx, source, n, "tavern.js", JS_EVAL_TYPE_GLOBAL);
    free(source);
    if (JS_IsPromise(promise)) {
        JSContext *job;
        while (!expired(ctx, &end) && JS_PromiseState(ctx, promise) == JS_PROMISE_PENDING
                && JS_ExecutePendingJob(rt, &job) > 0) {}
        if (JS_PromiseState(ctx, promise) == JS_PROMISE_FULFILLED) {
            JSValue value = JS_PromiseResult(ctx, promise);
            size_t len = 0;
            const char *str = JS_IsString(value) ? JS_ToCStringLen(ctx, &len, value) : NULL;
            if (str && len <= 8 * 1024 * 1024) {
                result = (*env)->NewByteArray(env, (jsize)len);
                if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)len, (const jbyte*)str);
            }
            if (str) JS_FreeCString(ctx, str);
            JS_FreeValue(ctx, value);
        }
    }
    JS_FreeValue(ctx, promise);
cleanup:
    if (ctx) JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return result;
}

