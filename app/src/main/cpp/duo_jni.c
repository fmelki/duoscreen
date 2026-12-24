// JNI bridge between the Java app and the DuoScreen core wrapper.
// All emulator calls happen on the app's single emulation thread.
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "duo_core.h"
#include "gs_text.h"

static DuoCore* g_duo = NULL;

// Text decoder over a read-only mapping of the user's ROM (for Psynergy names).
static GsText* g_text = NULL;
static void* g_textMap = NULL;
static size_t g_textSize = 0;

static void closeText(void) {
	if (g_text) {
		gs_text_close(g_text);
		g_text = NULL;
	}
	if (g_textMap) {
		munmap(g_textMap, g_textSize);
		g_textMap = NULL;
	}
}

JNIEXPORT jboolean JNICALL Java_com_fmelki_duoscreen_Emulator_nativeTextOpen(JNIEnv* env, jclass cls, jstring rom) {
	(void) cls;
	closeText();
	const char* path = (*env)->GetStringUTFChars(env, rom, NULL);
	int fd = open(path, O_RDONLY);
	(*env)->ReleaseStringUTFChars(env, rom, path);
	if (fd < 0) {
		return JNI_FALSE;
	}
	struct stat st;
	if (fstat(fd, &st) != 0 || st.st_size <= 0) {
		close(fd);
		return JNI_FALSE;
	}
	void* map = mmap(NULL, (size_t) st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
	close(fd);
	if (map == MAP_FAILED) {
		return JNI_FALSE;
	}
	g_textMap = map;
	g_textSize = (size_t) st.st_size;
	g_text = gs_text_open((const uint8_t*) map, g_textSize);
	if (!g_text) {
		closeText();
		return JNI_FALSE;
	}
	return JNI_TRUE;
}

JNIEXPORT jstring JNICALL Java_com_fmelki_duoscreen_Emulator_nativeTextGet(JNIEnv* env, jclass cls, jint index) {
	(void) cls;
	char buf[128];
	if (!g_text || gs_text_get(g_text, index, buf, sizeof(buf)) <= 0) {
		return NULL;
	}
	return (*env)->NewStringUTF(env, buf);
}

#define FN(name) Java_com_fmelki_duoscreen_Emulator_##name

JNIEXPORT jboolean JNICALL FN(nativeOpen)(JNIEnv* env, jclass cls, jstring rom, jstring save) {
	(void) cls;
	if (g_duo) {
		duo_close(g_duo);
		g_duo = NULL;
	}
	const char* romPath = (*env)->GetStringUTFChars(env, rom, NULL);
	const char* savePath = (*env)->GetStringUTFChars(env, save, NULL);
	g_duo = duo_open(romPath, savePath);
	(*env)->ReleaseStringUTFChars(env, rom, romPath);
	(*env)->ReleaseStringUTFChars(env, save, savePath);
	return g_duo != NULL;
}

JNIEXPORT void JNICALL FN(nativeClose)(JNIEnv* env, jclass cls) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_close(g_duo);
		g_duo = NULL;
	}
}

JNIEXPORT void JNICALL FN(nativeRunFrame)(JNIEnv* env, jclass cls, jint keys) {
	(void) env; (void) cls;
	if (!g_duo) {
		return;
	}
	duo_set_keys(g_duo, (uint32_t) keys);
	duo_run_frame(g_duo);
}

// Copies the frame as ARGB_8888 ints, ready for Bitmap.setPixels.
JNIEXPORT void JNICALL FN(nativeGetFrame)(JNIEnv* env, jclass cls, jintArray out) {
	(void) cls;
	if (!g_duo) {
		return;
	}
	const uint32_t* src = duo_framebuffer(g_duo);
	jint* dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
	if (!dst) {
		return;
	}
	for (int i = 0; i < DUO_WIDTH * DUO_HEIGHT; ++i) {
		uint32_t c = src[i];
		dst[i] = (jint) (0xFF000000u | ((c & 0xFFu) << 16) | (c & 0xFF00u) | ((c >> 16) & 0xFFu));
	}
	(*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
}

// Copies the bigger picture (as sized by nativeSetView) as ARGB_8888. Returns false while it's off.
JNIEXPORT jboolean JNICALL FN(nativeGetViewFrame)(JNIEnv* env, jclass cls, jintArray out) {
	(void) cls;
	int width = 0, height = 0;
	const uint32_t* src = g_duo ? duo_view_framebuffer(g_duo, &width, &height) : NULL;
	if (!src || (*env)->GetArrayLength(env, out) < width * height) {
		return JNI_FALSE;
	}
	jint* dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
	if (!dst) {
		return JNI_FALSE;
	}
	for (int i = 0; i < width * height; ++i) {
		uint32_t c = src[i];
		dst[i] = (jint) (0xFF000000u | ((c & 0xFFu) << 16) | (c & 0xFF00u) | ((c >> 16) & 0xFFu));
	}
	(*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
	return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(nativeSetView)(JNIEnv* env, jclass cls, jint side, jint tall) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_set_view(g_duo, side, tall);
	}
}

JNIEXPORT void JNICALL FN(nativeSkipView)(JNIEnv* env, jclass cls, jboolean skip) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_skip_view(g_duo, skip);
	}
}

JNIEXPORT void JNICALL FN(nativeSetCpuBoost)(JNIEnv* env, jclass cls, jint times) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_set_cpu_boost(g_duo, times);
	}
}

JNIEXPORT jint JNICALL FN(nativeAudioRate)(JNIEnv* env, jclass cls) {
	(void) env; (void) cls;
	return g_duo ? (jint) duo_audio_rate(g_duo) : 32768;
}

JNIEXPORT void JNICALL FN(nativeSetOutputRate)(JNIEnv* env, jclass cls, jint rate) {
	(void) env; (void) cls;
	if (g_duo && rate > 0) {
		duo_set_output_rate(g_duo, (unsigned) rate);
	}
}

JNIEXPORT void JNICALL FN(nativeSetRateAdjust)(JNIEnv* env, jclass cls, jdouble factor) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_set_rate_adjust(g_duo, factor);
	}
}

// Fills the array with interleaved stereo samples. Returns the number of stereo frames.
JNIEXPORT jint JNICALL FN(nativeReadAudio)(JNIEnv* env, jclass cls, jshortArray out) {
	(void) cls;
	if (!g_duo) {
		return 0;
	}
	jsize len = (*env)->GetArrayLength(env, out);
	jshort* dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
	if (!dst) {
		return 0;
	}
	size_t frames = duo_read_audio(g_duo, (int16_t*) dst, (size_t) len / 2);
	(*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
	return (jint) frames;
}

JNIEXPORT void JNICALL FN(nativeReadMem)(JNIEnv* env, jclass cls, jint addr, jbyteArray out, jint len) {
	(void) cls;
	if (!g_duo) {
		return;
	}
	uint8_t* tmp = malloc((size_t) len);
	if (!tmp) {
		return;
	}
	duo_read_mem(g_duo, (uint32_t) addr, tmp, (size_t) len);
	(*env)->SetByteArrayRegion(env, out, 0, len, (const jbyte*) tmp);
	free(tmp);
}

JNIEXPORT jboolean JNICALL FN(nativeExportSave)(JNIEnv* env, jclass cls, jstring path) {
	(void) cls;
	if (!g_duo) {
		return JNI_FALSE;
	}
	const char* p = (*env)->GetStringUTFChars(env, path, NULL);
	bool ok = duo_export_save(g_duo, p);
	(*env)->ReleaseStringUTFChars(env, path, p);
	return ok;
}

JNIEXPORT jboolean JNICALL FN(nativeLinkOpen)(JNIEnv* env, jclass cls, jstring rom, jstring save, jboolean peerFirst) {
	(void) cls;
	if (!g_duo) {
		return JNI_FALSE;
	}
	const char* romPath = (*env)->GetStringUTFChars(env, rom, NULL);
	const char* savePath = (*env)->GetStringUTFChars(env, save, NULL);
	bool ok = duo_link_open(g_duo, romPath, savePath, peerFirst);
	(*env)->ReleaseStringUTFChars(env, rom, romPath);
	(*env)->ReleaseStringUTFChars(env, save, savePath);
	return ok;
}

JNIEXPORT void JNICALL FN(nativeLinkClose)(JNIEnv* env, jclass cls) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_link_close(g_duo);
	}
}

JNIEXPORT void JNICALL FN(nativeLinkSetKeys)(JNIEnv* env, jclass cls, jint keys) {
	(void) env; (void) cls;
	if (g_duo) {
		duo_link_set_keys(g_duo, (uint32_t) keys);
	}
}

// Copies the linked game's frame as ARGB_8888. Returns false when no game is linked.
JNIEXPORT jboolean JNICALL FN(nativeGetLinkFrame)(JNIEnv* env, jclass cls, jintArray out) {
	(void) cls;
	if (!g_duo) {
		return JNI_FALSE;
	}
	const uint32_t* src = duo_link_framebuffer(g_duo);
	if (!src) {
		return JNI_FALSE;
	}
	jint* dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
	if (!dst) {
		return JNI_FALSE;
	}
	for (int i = 0; i < DUO_WIDTH * DUO_HEIGHT; ++i) {
		uint32_t c = src[i];
		dst[i] = (jint) (0xFF000000u | ((c & 0xFFu) << 16) | (c & 0xFF00u) | ((c >> 16) & 0xFFu));
	}
	(*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
	return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL FN(nativeSaveState)(JNIEnv* env, jclass cls, jstring path) {
	(void) cls;
	if (!g_duo) {
		return JNI_FALSE;
	}
	const char* p = (*env)->GetStringUTFChars(env, path, NULL);
	bool ok = duo_save_state(g_duo, p);
	(*env)->ReleaseStringUTFChars(env, path, p);
	return ok;
}

JNIEXPORT jboolean JNICALL FN(nativeLoadState)(JNIEnv* env, jclass cls, jstring path) {
	(void) cls;
	if (!g_duo) {
		return JNI_FALSE;
	}
	const char* p = (*env)->GetStringUTFChars(env, path, NULL);
	bool ok = duo_load_state(g_duo, p);
	(*env)->ReleaseStringUTFChars(env, path, p);
	return ok;
}
