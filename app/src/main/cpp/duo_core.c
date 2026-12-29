#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <mgba/flags.h>
#include "duo_core.h"
#include "duo_wide.h"

#include <mgba/core/core.h>
#include <mgba/core/serialize.h>
#include <mgba/core/lockstep.h>
#include <mgba/internal/arm/arm.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/sio/lockstep.h>
#include <mgba-util/audio-buffer.h>
#include <mgba-util/audio-resampler.h>
#include <mgba-util/vfs.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>

#include <mgba/core/log.h>

static void duo_no_log(struct mLogger* logger, int category, enum mLogLevel level, const char* format, va_list args) {
	(void) logger; (void) category; (void) level; (void) format; (void) args;
}
static struct mLogger s_quietLogger = { .log = duo_no_log, .filter = NULL };

struct DuoLinkUser {
	struct mLockstepUser d;
	volatile bool asleep;
};

struct DuoCore {
	struct mCore* core;
	// Link cable
	struct DuoCore* peer;
	struct GBASIOLockstepCoordinator* coordinator;
	struct GBASIOLockstepDriver driver;
	struct DuoLinkUser user;
	mColor* video;
	struct VFile* save;
	bool resampling;
	unsigned outRate;
	double rateAdjust;
	struct mAudioResampler resampler;
	struct mAudioBuffer out;
	DuoWide* wide;
	char* romPath;
	mColor* helperVideo;
	int cpuBoost; // 1 = the real console's speed
};

DuoCore* duo_open(const char* romPath, const char* savePath) {
	mLogSetDefaultLogger(&s_quietLogger);
	struct mCore* core = mCoreFind(romPath);
	if (!core) {
		return NULL;
	}
	if (!core->init(core)) {
		return NULL;
	}
	mCoreInitConfig(core, "duoscreen");

	DuoCore* duo = calloc(1, sizeof(*duo));
	duo->core = core;
	duo->romPath = strdup(romPath);
	duo->video = calloc(DUO_WIDTH * DUO_HEIGHT, sizeof(mColor));
	core->setVideoBuffer(core, duo->video, DUO_WIDTH);
	core->setAudioBufferSize(core, 2048);

	if (!mCoreLoadFile(core, romPath)) {
		duo_close(duo);
		return NULL;
	}
	if (savePath) {
		duo->save = VFileOpen(savePath, O_CREAT | O_RDWR);
		if (duo->save) {
			core->loadSave(core, duo->save);
		}
	}
	core->reset(core);
	return duo;
}

void duo_close(DuoCore* duo) {
	if (!duo) {
		return;
	}
	duo_link_close(duo);
	wide_close(duo->wide);
	if (duo->resampling) {
		mAudioResamplerDeinit(&duo->resampler);
		mAudioBufferDeinit(&duo->out);
	}
	if (duo->core) {
		duo->core->unloadROM(duo->core);
		duo->core->deinit(duo->core);
	}
	free(duo->video);
	free(duo->helperVideo);
	free(duo->romPath);
	free(duo);
}

/** A second console with the same game and no save, for running one of its routines out of sight. */
static struct mCore* duo_open_helper(void* with) {
	DuoCore* duo = with;
	struct mCore* core = mCoreFind(duo->romPath);
	if (!core) {
		return NULL;
	}
	if (!core->init(core)) {
		return NULL;
	}
	mCoreInitConfig(core, "duoscreen");
	if (!duo->helperVideo) {
		duo->helperVideo = calloc(DUO_WIDTH * DUO_HEIGHT, sizeof(mColor));
	}
	core->setVideoBuffer(core, duo->helperVideo, DUO_WIDTH);
	if (!mCoreLoadFile(core, duo->romPath)) {
		core->deinit(core);
		return NULL;
	}
	core->reset(core);
	return core;
}

void duo_set_view(DuoCore* duo, int side, int tall) {
	if (side > 0 && !duo->wide) {
		duo->wide = wide_open(duo->core->board, duo_open_helper, duo);
	}
	wide_set_size(duo->wide, side, tall);
}

void duo_skip_view(DuoCore* duo, bool skip) {
	wide_set_skip(duo->wide, skip);
}

const uint32_t* duo_view_framebuffer(DuoCore* duo, int* width, int* height) {
	*width = DUO_WIDTH + 2 * wide_side(duo->wide);
	*height = DUO_HEIGHT + 2 * wide_tall(duo->wide);
	return wide_enabled(duo->wide) ? wide_frame(duo->wide) : NULL;
}

bool duo_world_state(DuoCore* duo, int32_t out[4]) {
	if (!duo->wide) {
		duo->wide = wide_open(duo->core->board, duo_open_helper, duo);
	}
	return duo->wide && wide_world_state(duo->wide, out);
}

bool duo_world_row(DuoCore* duo, int row, uint32_t* out) {
	return duo->wide && wide_world_row(duo->wide, row, out);
}

bool duo_world_view(DuoCore* duo, int x, int y, int step, int width, int height, uint32_t* out) {
	return duo->wide && wide_world_view(duo->wide, x, y, step, width, height, out);
}

bool duo_wide_plain(DuoCore* duo) {
	return wide_plain(duo->wide);
}

int duo_wide_mode(DuoCore* duo) {
	return wide_mode(duo->wide);
}

#ifdef DUO_WIDE_TEST
void duo_wide_test_full(DuoCore* duo, bool on) {
	wide_test_full(duo->wide, on);
}
#endif

void duo_reset(DuoCore* duo) {
	wide_forget(duo->wide);
	duo->core->reset(duo->core);
}

void duo_set_keys(DuoCore* duo, uint32_t keys) {
	duo->core->setKeys(duo->core, keys);
}

void duo_set_cpu_boost(DuoCore* duo, int times) {
	duo->cpuBoost = times < 1 ? 1 : (times > 8 ? 8 : times);
}

/**
 * One frame with a faster processor: every instruction takes 1/times of its usual time, while the
 * screen, sound and timers keep the console's own pace. Scenes that were too heavy for the GBA
 * finish their work in time, so they stop slowing down.
 */
static void duo_run_boosted(DuoCore* duo) {
	struct GBA* gba = duo->core->board;
	struct ARMCore* cpu = gba->cpu;
	const int times = duo->cpuBoost;
	const uint32_t frame = gba->video.frameCounter;
	const int32_t start = mTimingCurrentTime(&gba->timing);
	int32_t owed = 0;
	while (gba->video.frameCounter == frame
			&& mTimingCurrentTime(&gba->timing) - start < VIDEO_TOTAL_LENGTH + VIDEO_HORIZONTAL_LENGTH) {
		const int32_t before = cpu->cycles;
		const uint32_t master = gba->timing.masterCycles;
		ARMRun(cpu);
		if (gba->timing.masterCycles != master) {
			continue; // events ran, so the cycle counter started over
		}
		if (cpu->nextEvent - cpu->cycles < 48) {
			// Something is about to happen (such as a memory copy the game just started, which it
			// expects to be finished by its next instruction): keep the console's exact timing.
			continue;
		}
		owed += (cpu->cycles - before) * (times - 1);
		const int32_t refund = owed / times;
		cpu->cycles -= refund;
		owed -= refund * times;
	}
}

void duo_run_frame(DuoCore* duo) {
	DuoCore* peer = duo->peer;
	if (!peer && duo->cpuBoost > 1) {
		duo_run_boosted(duo);
		return;
	}
	if (!peer) {
		duo->core->runFrame(duo->core);
		return;
	}
	// Linked: let both games take turns in short slices until this game finishes a frame.
	// When one is waiting on the cable, the link puts it to sleep and only the other runs.
	uint32_t start = duo->core->frameCounter(duo->core);
	int guard = 0;
	while (duo->core->frameCounter(duo->core) == start && guard++ < 200000) {
		bool ran = false;
		if (!duo->user.asleep) {
			duo->core->runLoop(duo->core);
			ran = true;
		}
		if (!peer->user.asleep) {
			peer->core->runLoop(peer->core);
			ran = true;
		}
		if (!ran) {
			break; // both asleep should never happen; don't spin
		}
	}
	// The second game's sound isn't played; keep its buffer from filling.
	struct mAudioBuffer* buf = peer->core->getAudioBuffer(peer->core);
	if (buf) {
		mAudioBufferClear(buf);
	}
}

static void duo_link_sleep(struct mLockstepUser* user) {
	((struct DuoLinkUser*) user)->asleep = true;
}

static void duo_link_wake(struct mLockstepUser* user) {
	((struct DuoLinkUser*) user)->asleep = false;
}

static void duo_link_attach(DuoCore* duo, struct GBASIOLockstepCoordinator* coordinator) {
	memset(&duo->user, 0, sizeof(duo->user));
	duo->user.d.sleep = duo_link_sleep;
	duo->user.d.wake = duo_link_wake;
	GBASIOLockstepDriverCreate(&duo->driver, &duo->user.d);
	GBASIOLockstepCoordinatorAttach(coordinator, &duo->driver);
	duo->core->setPeripheral(duo->core, mPERIPH_GBA_LINK_PORT, &duo->driver.d);
	duo->coordinator = coordinator;
}

static void duo_link_detach(DuoCore* duo) {
	if (!duo->coordinator) {
		return;
	}
	duo->core->setPeripheral(duo->core, mPERIPH_GBA_LINK_PORT, NULL);
	GBASIOLockstepCoordinatorDetach(duo->coordinator, &duo->driver);
	duo->coordinator = NULL;
	duo->user.asleep = false;
}

bool duo_link_open(DuoCore* duo, const char* romPath, const char* savePath, bool peerFirst) {
	duo_link_close(duo);
	DuoCore* peer = duo_open(romPath, savePath);
	if (!peer) {
		return false;
	}
	struct GBASIOLockstepCoordinator* coordinator = calloc(1, sizeof(*coordinator));
	GBASIOLockstepCoordinatorInit(coordinator);
	if (peerFirst) {
		duo_link_attach(peer, coordinator);
		duo_link_attach(duo, coordinator);
	} else {
		duo_link_attach(duo, coordinator);
		duo_link_attach(peer, coordinator);
	}
	duo->peer = peer;
	return true;
}

void duo_link_close(DuoCore* duo) {
	DuoCore* peer = duo->peer;
	if (!peer) {
		return;
	}
	struct GBASIOLockstepCoordinator* coordinator = duo->coordinator;
	duo_link_detach(peer);
	duo_link_detach(duo);
	duo->peer = NULL;
	duo_close(peer);
	if (coordinator) {
		GBASIOLockstepCoordinatorDeinit(coordinator);
		free(coordinator);
	}
}

bool duo_link_active(DuoCore* duo) {
	return duo->peer != NULL;
}

void duo_link_set_keys(DuoCore* duo, uint32_t keys) {
	if (duo->peer) {
		duo->peer->core->setKeys(duo->peer->core, keys);
	}
}

const uint32_t* duo_link_framebuffer(DuoCore* duo) {
	return duo->peer ? (const uint32_t*) duo->peer->video : NULL;
}

uint32_t duo_frame_count(DuoCore* duo) {
	return duo->core->frameCounter(duo->core);
}

const uint32_t* duo_framebuffer(DuoCore* duo) {
	return (const uint32_t*) duo->video;
}

unsigned duo_audio_rate(DuoCore* duo) {
	return duo->resampling ? duo->outRate : duo->core->audioSampleRate(duo->core);
}

void duo_set_output_rate(DuoCore* duo, unsigned rate) {
	if (duo->resampling || !rate) {
		return;
	}
	mAudioBufferInit(&duo->out, 0x4000, 2);
	mAudioResamplerInit(&duo->resampler, mINTERPOLATOR_SINC);
	mAudioResamplerSetDestination(&duo->resampler, &duo->out, rate);
	duo->outRate = rate;
	duo->resampling = true;
	if (duo->rateAdjust <= 0) {
		duo->rateAdjust = 1.0;
	}
}

void duo_set_rate_adjust(DuoCore* duo, double factor) {
	if (factor > 0.9 && factor < 1.1) {
		duo->rateAdjust = factor;
	}
}

size_t duo_read_audio(DuoCore* duo, int16_t* out, size_t maxFrames) {
	struct mAudioBuffer* buf = duo->core->getAudioBuffer(duo->core);
	if (!buf) {
		return 0;
	}
	if (!duo->resampling) {
		return mAudioBufferRead(buf, out, maxFrames);
	}
	mAudioResamplerSetSource(&duo->resampler, buf, duo->core->audioSampleRate(duo->core) * duo->rateAdjust, true);
	mAudioResamplerProcess(&duo->resampler);
	return mAudioBufferRead(&duo->out, out, maxFrames);
}

void duo_read_mem(DuoCore* duo, uint32_t addr, uint8_t* out, size_t len) {
	for (size_t i = 0; i < len; ++i) {
		out[i] = (uint8_t) duo->core->busRead8(duo->core, addr + (uint32_t) i);
	}
}

void duo_write8(DuoCore* duo, uint32_t addr, uint8_t value) {
	duo->core->busWrite8(duo->core, addr, value);
}

void duo_patch32(DuoCore* duo, uint32_t addr, uint32_t value) {
	duo->core->rawWrite32(duo->core, addr, -1, value);
}

bool duo_export_save(DuoCore* duo, const char* path) {
	void* data = NULL;
	size_t size = duo->core->savedataClone(duo->core, &data);
	if (!size || !data) {
		return false;
	}
	FILE* f = fopen(path, "wb");
	bool ok = f && fwrite(data, 1, size, f) == size;
	if (f) {
		fclose(f);
	}
	free(data);
	return ok;
}

bool duo_save_state(DuoCore* duo, const char* path) {
	struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
	if (!vf) {
		return false;
	}
	wide_before_save(duo->wide);
	bool ok = mCoreSaveStateNamed(duo->core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	wide_after_save(duo->wide);
	vf->close(vf);
	return ok;
}

bool duo_load_state(DuoCore* duo, const char* path) {
	struct VFile* vf = VFileOpen(path, O_RDONLY);
	if (!vf) {
		return false;
	}
	bool ok = mCoreLoadStateNamed(duo->core, vf, SAVESTATE_RTC);
	wide_forget(duo->wide);
	vf->close(vf);
	return ok;
}
