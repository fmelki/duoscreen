// DuoScreen core bridge: a thin, portable wrapper around libmgba.
// Used by the Linux test harness here and by the Android JNI layer.
#ifndef DUO_CORE_H
#define DUO_CORE_H

#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

#define DUO_WIDTH 240
#define DUO_HEIGHT 160

// GBA key bits (same order as the hardware KEYINPUT register)
enum {
	DUO_KEY_A = 1 << 0,
	DUO_KEY_B = 1 << 1,
	DUO_KEY_SELECT = 1 << 2,
	DUO_KEY_START = 1 << 3,
	DUO_KEY_RIGHT = 1 << 4,
	DUO_KEY_LEFT = 1 << 5,
	DUO_KEY_UP = 1 << 6,
	DUO_KEY_DOWN = 1 << 7,
	DUO_KEY_R = 1 << 8,
	DUO_KEY_L = 1 << 9,
};

typedef struct DuoCore DuoCore;

// Opens the ROM and attaches the battery save file (created if missing).
DuoCore* duo_open(const char* romPath, const char* savePath);
void duo_close(DuoCore*);

void duo_reset(DuoCore*);
void duo_set_keys(DuoCore*, uint32_t keys);
void duo_run_frame(DuoCore*);
uint32_t duo_frame_count(DuoCore*);

// 240x160 pixels, 32-bit XBGR8888 (R in the low byte), stride DUO_WIDTH.
const uint32_t* duo_framebuffer(DuoCore*);

// Runs the game's processor this many times faster (1 = like the real console), to remove slowdown.
void duo_set_cpu_boost(DuoCore*, int times);

// Bigger picture: adds `side` columns at each side and `tall` rows above and below in the Golden Sun games'
// towns, dungeons, world map and battles; everything else gets black surroundings. 0, 0 = off.
// The 240x160 picture stays available and unchanged.
void duo_set_view(DuoCore*, int side, int tall);
const uint32_t* duo_view_framebuffer(DuoCore*, int* width, int* height); // NULL while off
void duo_skip_view(DuoCore*, bool skip); // don't draw the extra parts of frames that won't be shown
bool duo_wide_plain(DuoCore*);           // no scenery around this screen: show it bigger
int duo_wide_mode(DuoCore*);             // 0 = black surroundings this frame

// The world map for the second screen; see duo_wide.h.
bool duo_world_state(DuoCore*, int32_t out[4]);
bool duo_world_row(DuoCore*, int row, uint32_t* out);
bool duo_world_view(DuoCore*, int x, int y, int step, int width, int height, uint32_t* out);

unsigned duo_audio_rate(DuoCore*);
// Resample to the device's output rate (e.g. 48000). After this, duo_audio_rate returns that rate.
void duo_set_output_rate(DuoCore*, unsigned rate);
// Scales the game's sample rate seen by the resampler (1.0 = exact). Used to keep sound
// in step when the game is paced by the display instead of by the sound card.
void duo_set_rate_adjust(DuoCore*, double factor);
// Reads up to maxFrames stereo frames (interleaved L/R int16). Returns frames read.
size_t duo_read_audio(DuoCore*, int16_t* out, size_t maxFrames);

// Copies len bytes of GBA memory starting at addr (bus addresses, e.g. 0x02000000).
void duo_read_mem(DuoCore*, uint32_t addr, uint8_t* out, size_t len);
void duo_write8(DuoCore*, uint32_t addr, uint8_t value);
// Writes 32 bits anywhere, including patching the in-memory ROM copy (testing only).
void duo_patch32(DuoCore*, uint32_t addr, uint32_t value);

// Link cable: runs a second game (e.g. Golden Sun 1) joined to this one by an emulated cable.
// Both games advance inside duo_run_frame. peerFirst swaps which end of the cable each game holds.
bool duo_link_open(DuoCore*, const char* romPath, const char* savePath, bool peerFirst);
void duo_link_close(DuoCore*);
bool duo_link_active(DuoCore*);
void duo_link_set_keys(DuoCore*, uint32_t keys);
const uint32_t* duo_link_framebuffer(DuoCore*);

// Writes the game's current battery save (the same raw format as RetroArch's .srm).
bool duo_export_save(DuoCore*, const char* path);

// Save states to/from files. Returns true on success.
bool duo_save_state(DuoCore*, const char* path);
bool duo_load_state(DuoCore*, const char* path);

#ifdef __cplusplus
}
#endif

#endif
