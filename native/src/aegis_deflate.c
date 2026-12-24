/*
 * The only way into libdeflate: plain C functions for the Foreign Function & Memory API, and the JNI functions that call them.
 *
 * Lengths and results are int64_t. A negative result is an error, so one value is enough and no caller has to pass memory for a second.
 * Java has checked every argument already. The checks here only make sure that a mistake there cannot become a wild read.
 */
#include <jni.h>
#include <stddef.h>
#include <stdint.h>

#include "libdeflate.h"

#define ABI 1 /* must match the Java side; goes up when a function below changes */

#define BAD_DATA (-1)
#define TOO_SHORT (-2)
#define TOO_LONG (-3)
#define BAD_ARGUMENT (-4)

#ifdef _WIN32
#define API __declspec(dllexport)
#else
#define API __attribute__((__visibility__("default")))
#endif

API int32_t aegis_deflate_abi(void)
{
	return ABI;
}

/* 0 = out of memory. Java has checked the level. */
API int64_t aegis_deflate_new_compressor(int32_t level)
{
	return (int64_t)(intptr_t)libdeflate_alloc_compressor(level);
}

API int64_t aegis_deflate_new_decompressor(void)
{
	return (int64_t)(intptr_t)libdeflate_alloc_decompressor();
}

API void aegis_deflate_free_compressor(int64_t compressor)
{
	libdeflate_free_compressor((struct libdeflate_compressor *)(intptr_t)compressor);
}

API void aegis_deflate_free_decompressor(int64_t decompressor)
{
	libdeflate_free_decompressor((struct libdeflate_decompressor *)(intptr_t)decompressor);
}

static int bad(int64_t context, const void *in, int64_t in_len, const void *out, int64_t out_len)
{
	return context == 0 || in_len < 0 || out_len < 0 || (in == NULL && in_len > 0) || (out == NULL && out_len > 0);
}

/* Returns the bytes written, or 0 if they do not fit. */
API int64_t aegis_deflate_zlib_compress(int64_t compressor, const void *in, int64_t in_len, void *out, int64_t capacity)
{
	if (bad(compressor, in, in_len, out, capacity))
		return BAD_ARGUMENT;
	return (int64_t)libdeflate_zlib_compress((struct libdeflate_compressor *)(intptr_t)compressor,
						 in, (size_t)in_len, out, (size_t)capacity);
}

/*
 * Returns the bytes of the input that the stream took. The output must be exactly `expected` bytes.
 * A damaged or cut-off stream can also end in TOO_SHORT or TOO_LONG, so these two do not prove that the size was the only mistake.
 */
API int64_t aegis_deflate_zlib_decompress(int64_t decompressor, const void *in, int64_t in_len, void *out, int64_t expected)
{
	size_t used = 0;

	if (bad(decompressor, in, in_len, out, expected))
		return BAD_ARGUMENT;
	/* No pointer for the size of the output: that makes libdeflate insist on `expected`. */
	switch (libdeflate_zlib_decompress_ex((struct libdeflate_decompressor *)(intptr_t)decompressor,
					      in, (size_t)in_len, out, (size_t)expected, &used, NULL)) {
	case LIBDEFLATE_SUCCESS:
		return (int64_t)used;
	case LIBDEFLATE_SHORT_OUTPUT:
		return TOO_SHORT;
	case LIBDEFLATE_INSUFFICIENT_SPACE:
		return TOO_LONG;
	default:
		return BAD_DATA;
	}
}

/* JNI: static methods of io.github.solarbiscuit.aegis.deflate.JniCalls */

#define JNI(type, name) JNIEXPORT type JNICALL Java_io_github_solarbiscuit_aegis_deflate_JniCalls_##name

JNI(jint, abi0)(JNIEnv *env, jclass cls)
{
	(void)env, (void)cls;
	return aegis_deflate_abi();
}

JNI(jlong, newCompressor0)(JNIEnv *env, jclass cls, jint level)
{
	(void)env, (void)cls;
	return aegis_deflate_new_compressor(level);
}

JNI(jlong, newDecompressor0)(JNIEnv *env, jclass cls)
{
	(void)env, (void)cls;
	return aegis_deflate_new_decompressor();
}

JNI(void, freeCompressor0)(JNIEnv *env, jclass cls, jlong compressor)
{
	(void)env, (void)cls;
	aegis_deflate_free_compressor(compressor);
}

JNI(void, freeDecompressor0)(JNIEnv *env, jclass cls, jlong decompressor)
{
	(void)env, (void)cls;
	aegis_deflate_free_decompressor(decompressor);
}

JNI(jlong, compress0)(JNIEnv *env, jclass cls, jlong compressor, jlong in, jlong in_len, jlong out, jlong capacity)
{
	(void)env, (void)cls;
	return aegis_deflate_zlib_compress(compressor, (const void *)(intptr_t)in, in_len, (void *)(intptr_t)out, capacity);
}

JNI(jlong, decompress0)(JNIEnv *env, jclass cls, jlong decompressor, jlong in, jlong in_len, jlong out, jlong expected)
{
	(void)env, (void)cls;
	return aegis_deflate_zlib_decompress(decompressor, (const void *)(intptr_t)in, in_len, (void *)(intptr_t)out, expected);
}

/* The address of a direct buffer plus an offset; NULL for a heap buffer. */
static char *at(JNIEnv *env, jobject buffer, jlong offset)
{
	char *base = buffer == NULL ? NULL : (*env)->GetDirectBufferAddress(env, buffer);

	return base == NULL || offset < 0 ? NULL : base + offset;
}

JNI(jlong, compressBuffers0)(JNIEnv *env, jclass cls, jlong compressor, jobject in, jlong in_offset, jlong in_len,
			    jobject out, jlong out_offset, jlong capacity)
{
	(void)cls;
	return aegis_deflate_zlib_compress(compressor, at(env, in, in_offset), in_len, at(env, out, out_offset), capacity);
}

JNI(jlong, decompressBuffers0)(JNIEnv *env, jclass cls, jlong decompressor, jobject in, jlong in_offset, jlong in_len,
			      jobject out, jlong out_offset, jlong expected)
{
	(void)cls;
	return aegis_deflate_zlib_decompress(decompressor, at(env, in, in_offset), in_len, at(env, out, out_offset), expected);
}
