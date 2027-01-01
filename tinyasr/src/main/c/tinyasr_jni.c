#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

#define JNI_FN(type, name) JNIEXPORT type JNICALL Java_io_github_cayde6_tinyasr_Native_##name
#define IGNORE(x) ((void)(x))
#define HANDLE(type, value) ((type *)(intptr_t)(value))
#define LONG_PTR(ptr) ((jlong)(intptr_t)(ptr))

static jbyteArray bytes(JNIEnv *env, const char *value) {
    if (!value) return NULL;
    size_t len = strlen(value);
    if (len > INT32_MAX) {
        jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
        if (cls) (*env)->ThrowNew(env, cls, "Native response exceeds JVM array limits");
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize)len);
    if (result && len) (*env)->SetByteArrayRegion(env, result, 0, (jsize)len, (const jbyte *)value);
    return result;
}

/* Native strings are real UTF-8, not the modified UTF-8 accepted by NewStringUTF.
 * Keep display paths and error messages Unicode-safe, including supplementary characters. */
static void fail(JNIEnv *env, const char *type, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass exceptionClass = (*env)->FindClass(env, type);
    if (!exceptionClass) return;
    jmethodID exceptionInit = (*env)->GetMethodID(env, exceptionClass, "<init>", "(Ljava/lang/String;)V");
    if (!exceptionInit) return;
    jclass stringClass = (*env)->FindClass(env, "java/lang/String");
    if (!stringClass) return;
    jmethodID stringInit = (*env)->GetMethodID(env, stringClass, "<init>", "([BLjava/lang/String;)V");
    if (!stringInit) return;
    jbyteArray content = bytes(env, message && *message ? message : "TinyASR native operation failed");
    if (!content || (*env)->ExceptionCheck(env)) return;
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    if (!charset) return;
    jstring detail = (*env)->NewObject(env, stringClass, stringInit, content, charset);
    if (!detail || (*env)->ExceptionCheck(env)) return;
    jthrowable error = (*env)->NewObject(env, exceptionClass, exceptionInit, detail);
    if (error) (*env)->Throw(env, error);
}

static char *c_string(JNIEnv *env, jbyteArray value) {
    if (!value) return NULL;
    jsize len = (*env)->GetArrayLength(env, value);
    char *buffer = malloc((size_t)len + 1);
    if (!buffer) {
        fail(env, "java/lang/OutOfMemoryError", "Cannot allocate TinyASR string");
        return NULL;
    }
    if (len) (*env)->GetByteArrayRegion(env, value, 0, len, (jbyte *)buffer);
    if ((*env)->ExceptionCheck(env)) {
        free(buffer);
        return NULL;
    }
    if (memchr(buffer, 0, (size_t)len)) {
        free(buffer);
        fail(env, "java/lang/IllegalArgumentException", "Embedded NUL in TinyASR string");
        return NULL;
    }
    buffer[len] = 0;
    return buffer;
}

/* Convert all context strings before mutating the recognizer. The setters copy/extract
 * the UTF-8 context during the native call; no JVM-owned array or pointer is retained. */
typedef struct {
    char *title;
    char *description;
    char *caption;
} context_strings;

static void free_context(context_strings *c) {
    free(c->title); free(c->description); free(c->caption);
}

static int read_context(JNIEnv *env, jbyteArray title, jbyteArray description,
                        jbyteArray caption, context_strings *c) {
    c->title = c_string(env, title);
    if (title && !c->title) return 0;
    c->description = c_string(env, description);
    if (description && !c->description) return 0;
    c->caption = c_string(env, caption);
    if (caption && !c->caption) return 0;
    return !(*env)->ExceptionCheck(env);
}

enum { max_context_phrases = 64 };
typedef struct {
    char *values[max_context_phrases];
    const char *pointers[max_context_phrases];
    size_t count;
} context_phrases;

static void free_phrases(context_phrases *p) {
    for (size_t i = 0; i < p->count; i++) free(p->values[i]);
}

static int read_phrases(JNIEnv *env, jobjectArray phrases, context_phrases *p) {
    if (!phrases || (*env)->GetArrayLength(env, phrases) > max_context_phrases) {
        fail(env, "java/lang/IllegalArgumentException", "Expected at most 64 context phrases");
        return 0;
    }
    p->count = (size_t)(*env)->GetArrayLength(env, phrases);
    for (size_t i = 0; i < p->count; i++) {
        jbyteArray value = (jbyteArray)(*env)->GetObjectArrayElement(env, phrases, (jsize)i);
        if (!value) {
            fail(env, "java/lang/IllegalArgumentException", "Context phrase must not be null");
            return 0;
        }
        p->values[i] = c_string(env, value);
        (*env)->DeleteLocalRef(env, value);
        if (!p->values[i]) return 0;
        p->pointers[i] = p->values[i];
    }
    return 1;
}

JNI_FN(jint, version)(JNIEnv *env, jobject self) {
    IGNORE(env); IGNORE(self);
    return (jint)tinyasr_version();
}
JNI_FN(jlong, load)(JNIEnv *env, jobject self, jbyteArray asr, jbyteArray vad, jbyteArray para, jint threads) {
    IGNORE(self);
    char *asr_path = NULL, *vad_path = NULL, *para_path = NULL;
    tinyasr_models *model = NULL;
    char error[1024] = {0};
    asr_path = c_string(env, asr);
    if (!asr_path) goto done;
    vad_path = c_string(env, vad);
    if (!vad_path) goto done;
    if (para) {
        para_path = c_string(env, para);
        if (!para_path) goto done;
    }
    model = tinyasr_load_file(asr_path, vad_path, error, sizeof error);
    if (!model) {
        fail(env, "java/lang/IllegalArgumentException", error);
        goto done;
    }
    if (para_path && !tinyasr_set_para_file(model, para_path, error, sizeof error)) {
        tinyasr_free(model);
        model = NULL;
        fail(env, "java/lang/IllegalArgumentException", error);
        goto done;
    }
    tinyasr_set_threads(model, (uint32_t)threads);
done:
    free(asr_path); free(vad_path); free(para_path);
    return LONG_PTR(model);
}
JNI_FN(void, freeModel)(JNIEnv *env, jobject self, jlong model) {
    IGNORE(env); IGNORE(self);
    tinyasr_free(HANDLE(tinyasr_models, model));
}
JNI_FN(jobjectArray, languages)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(self);
    tinyasr_models *model = HANDLE(tinyasr_models, handle);
    uint32_t count = tinyasr_lang_count(model);
    jclass byteClass = (*env)->FindClass(env, "[B");
    if (!byteClass) return NULL;
    jobjectArray array = (*env)->NewObjectArray(env, (jsize)count, byteClass, NULL);
    if (!array) return NULL;
    for (uint32_t i = 0; i < count; i++) {
        jbyteArray value = bytes(env, tinyasr_lang(model, i));
        if (!value || (*env)->ExceptionCheck(env)) return NULL;
        (*env)->SetObjectArrayElement(env, array, (jsize)i, value);
        (*env)->DeleteLocalRef(env, value);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    return array;
}
JNI_FN(jint, chunkMs)(JNIEnv *env, jobject self, jlong model) {
    IGNORE(env); IGNORE(self);
    return (jint)tinyasr_chunk_ms(HANDLE(tinyasr_models, model));
}
JNI_FN(jlong, createStream)(JNIEnv *env, jobject self, jlong model, jbyteArray language, jint beam, jboolean lowCpu) {
    IGNORE(self);
    char *lang = c_string(env, language);
    if (!lang) return 0;
    char error[1024] = {0};
    tinyasr_session *session = tinyasr_session_new(HANDLE(tinyasr_models, model), lang, NULL,
                                                  (uint32_t)beam, lowCpu != JNI_FALSE, error, sizeof error);
    free(lang);
    if (!session) fail(env, "java/lang/IllegalArgumentException", error);
    return LONG_PTR(session);
}
JNI_FN(void, streamSetContext)(JNIEnv *env, jobject self, jlong handle,
                               jbyteArray title, jbyteArray description, jbyteArray caption, jfloat score) {
    IGNORE(self);
    context_strings c = {0};
    if (read_context(env, title, description, caption, &c)) {
        tinyasr_session_set_context(HANDLE(tinyasr_session, handle), c.title, c.description, c.caption, score);
    }
    free_context(&c);
}
JNI_FN(void, streamSetContextPhrases)(JNIEnv *env, jobject self, jlong handle,
                                     jobjectArray phrases, jfloat score) {
    IGNORE(self);
    context_phrases p = {0};
    if (read_phrases(env, phrases, &p) &&
        !tinyasr_session_set_context_phrases(HANDLE(tinyasr_session, handle), p.pointers, p.count, score)) {
        fail(env, "java/lang/IllegalArgumentException", "Invalid context phrases");
    }
    free_phrases(&p);
}
JNI_FN(jbyteArray, streamPush)(JNIEnv *env, jobject self, jlong handle, jfloatArray input) {
    IGNORE(self);
    jsize length = (*env)->GetArrayLength(env, input);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, input, NULL);
    if (!pcm) return NULL;
    const char *json = tinyasr_session_push(HANDLE(tinyasr_session, handle), pcm, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, input, pcm, JNI_ABORT);
    if (!json) fail(env, "java/lang/IllegalStateException", "Missing streaming response");
    return bytes(env, json);
}
JNI_FN(jbyteArray, streamFinish)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(self);
    const char *json = tinyasr_session_finish(HANDLE(tinyasr_session, handle));
    if (!json) fail(env, "java/lang/IllegalStateException", "Missing final response");
    return bytes(env, json);
}
JNI_FN(void, freeStream)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(env); IGNORE(self);
    tinyasr_session_free(HANDLE(tinyasr_session, handle));
}
JNI_FN(jlong, createFile)(JNIEnv *env, jobject self, jlong model, jbyteArray language, jint beam) {
    IGNORE(self);
    char *lang = c_string(env, language);
    if (!lang) return 0;
    char error[1024] = {0};
    tinyasr_file *file = tinyasr_file_new(HANDLE(tinyasr_models, model), lang, (uint32_t)beam, error, sizeof error);
    free(lang);
    if (!file) fail(env, "java/lang/IllegalArgumentException", error);
    return LONG_PTR(file);
}
JNI_FN(void, fileSetContext)(JNIEnv *env, jobject self, jlong handle,
                             jbyteArray title, jbyteArray description, jbyteArray caption, jfloat score) {
    IGNORE(self);
    context_strings c = {0};
    if (read_context(env, title, description, caption, &c)) {
        tinyasr_file_set_context(HANDLE(tinyasr_file, handle), c.title, c.description, c.caption, score);
    }
    free_context(&c);
}
JNI_FN(void, fileSetContextPhrases)(JNIEnv *env, jobject self, jlong handle,
                                     jobjectArray phrases, jfloat score) {
    IGNORE(self);
    context_phrases p = {0};
    if (read_phrases(env, phrases, &p) &&
        !tinyasr_file_set_context_phrases(HANDLE(tinyasr_file, handle), p.pointers, p.count, score)) {
        fail(env, "java/lang/IllegalArgumentException", "Invalid context phrases");
    }
    free_phrases(&p);
}
JNI_FN(void, filePush)(JNIEnv *env, jobject self, jlong handle, jfloatArray input) {
    IGNORE(self);
    jsize length = (*env)->GetArrayLength(env, input);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, input, NULL);
    if (!pcm) return;
    tinyasr_file_push(HANDLE(tinyasr_file, handle), pcm, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, input, pcm, JNI_ABORT);
}
JNI_FN(void, fileFinish)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(env); IGNORE(self);
    tinyasr_file_finish(HANDLE(tinyasr_file, handle));
}
JNI_FN(jbyteArray, fileNext)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(self);
    return bytes(env, tinyasr_file_next(HANDLE(tinyasr_file, handle)));
}
JNI_FN(void, freeFile)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(env); IGNORE(self);
    tinyasr_file_free(HANDLE(tinyasr_file, handle));
}
JNI_FN(jlong, lidLoad)(JNIEnv *env, jobject self, jbyteArray model, jbyteArray vad, jint threads) {
    IGNORE(self);
    if (!model || !vad) {
        fail(env, "java/lang/IllegalArgumentException", "Missing tinylid model or VAD");
        return 0;
    }
    jsize model_len = (*env)->GetArrayLength(env, model);
    jbyte *model_bytes = (*env)->GetByteArrayElements(env, model, NULL);
    if (!model_bytes) return 0;
    TinylidModel *lid = tinylid_load((const uint8_t *)model_bytes, (size_t)model_len);
    (*env)->ReleaseByteArrayElements(env, model, model_bytes, JNI_ABORT);
    if (!lid) {
        fail(env, "java/lang/IllegalArgumentException", "Invalid tinylid model");
        return 0;
    }
    jsize vad_len = (*env)->GetArrayLength(env, vad);
    jbyte *vad_bytes = (*env)->GetByteArrayElements(env, vad, NULL);
    if (!vad_bytes) {
        tinylid_free(lid);
        return 0;
    }
    int32_t vad_rc = tinylid_set_vad(lid, (const uint8_t *)vad_bytes, (size_t)vad_len);
    (*env)->ReleaseByteArrayElements(env, vad, vad_bytes, JNI_ABORT);
    if (vad_rc != 0) {
        tinylid_free(lid);
        fail(env, "java/lang/IllegalArgumentException", "Invalid Silero VAD for tinylid");
        return 0;
    }
    if (threads > 0) tinylid_set_threads(lid, (uint32_t)threads);
    return LONG_PTR(lid);
}
JNI_FN(void, lidFree)(JNIEnv *env, jobject self, jlong handle) {
    IGNORE(env); IGNORE(self);
    if (handle) tinylid_free(HANDLE(TinylidModel, handle));
}
JNI_FN(jbyteArray, lidDetect)(JNIEnv *env, jobject self, jlong handle, jfloatArray pcm, jbyteArray candidates) {
    IGNORE(self);
    TinylidModel *lid = HANDLE(TinylidModel, handle);
    if (!lid || !pcm || !candidates) {
        fail(env, "java/lang/IllegalArgumentException", "Invalid tinylid detect arguments");
        return NULL;
    }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (length <= 0) return (*env)->NewByteArray(env, 0);
    char *cand = c_string(env, candidates);
    if (!cand) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) {
        free(cand);
        return NULL;
    }
    char language[64] = {0};
    float probability = 0.0f;
    int32_t rc = tinylid_detect(lid, (const float *)samples, (size_t)length, cand, language,
                                sizeof(language), &probability);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    free(cand);
    if (rc < 0) {
        fail(env, "java/lang/IllegalStateException", "tinylid_detect failed");
        return NULL;
    }
    if (rc == 0) return (*env)->NewByteArray(env, 0);
    char output[96];
    int written = snprintf(output, sizeof(output), "%s\n%.6f", language, (double)probability);
    if (written <= 0 || (size_t)written >= sizeof(output)) {
        fail(env, "java/lang/IllegalStateException", "Invalid tinylid output");
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize)written);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, written, (const jbyte *)output);
    return result;
}
