/*
 * The platform half of the JDK's jni.h, so that one JDK on any system is enough to build for all of them.
 * All targets are 64-bit; jni.h itself comes from the JDK that runs the build.
 */
#ifndef AEGIS_DEFLATE_JNI_MD_H
#define AEGIS_DEFLATE_JNI_MD_H

#include <stdint.h>

#ifdef _WIN32
#define JNIEXPORT __declspec(dllexport)
#define JNIIMPORT __declspec(dllimport)
#else
#define JNIEXPORT __attribute__((__visibility__("default")))
#define JNIIMPORT __attribute__((__visibility__("default")))
#endif
#define JNICALL

typedef int32_t jint;
typedef int64_t jlong;
typedef signed char jbyte;

#endif
