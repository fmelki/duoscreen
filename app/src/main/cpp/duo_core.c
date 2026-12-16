#include <mgba/flags.h>
#include "duo_core.h"

#include <mgba/core/core.h>
#include <mgba/core/serialize.h>
#include <mgba-util/audio-buffer.h>
#include <mgba-util/audio-resampler.h>
#include <mgba-util/vfs.h>

#include <stdlib.h>
#include <string.h>
#include <fcntl.h>

#include <mgba/core/log.h>

static void duo_no_log(struct mLogger* logger, int category, enum mLogLevel level, const char* format, va_list args) {
	(void) logger; (void) category; (void) level; (void) format; (void) args;
}
static struct mLogger s_quietLogger = { .log = duo_no_log, .filter = NULL };

struct DuoCore {
	struct mCore* core;
	mColor* video;
	struct VFile* save;
	bool resampling;
	unsigned outRate;
	struct mAudioResampler resampler;
	struct mAudioBuffer out;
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
	if (duo->resampling) {
		mAudioResamplerDeinit(&duo->resampler);
		mAudioBufferDeinit(&duo->out);
	}
	if (duo->core) {
		duo->core->unloadROM(duo->core);
		duo->core->deinit(duo->core);
	}
	free(duo->video);
	free(duo);
}

void duo_reset(DuoCore* duo) {
	duo->core->reset(duo->core);
}

void duo_set_keys(DuoCore* duo, uint32_t keys) {
	duo->core->setKeys(duo->core, keys);
}

void duo_run_frame(DuoCore* duo) {
	duo->core->runFrame(duo->core);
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
}

size_t duo_read_audio(DuoCore* duo, int16_t* out, size_t maxFrames) {
	struct mAudioBuffer* buf = duo->core->getAudioBuffer(duo->core);
	if (!buf) {
		return 0;
	}
	if (!duo->resampling) {
		return mAudioBufferRead(buf, out, maxFrames);
	}
	mAudioResamplerSetSource(&duo->resampler, buf, duo->core->audioSampleRate(duo->core), true);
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

bool duo_save_state(DuoCore* duo, const char* path) {
	struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
	if (!vf) {
		return false;
	}
	bool ok = mCoreSaveStateNamed(duo->core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	vf->close(vf);
	return ok;
}

bool duo_load_state(DuoCore* duo, const char* path) {
	struct VFile* vf = VFileOpen(path, O_RDONLY);
	if (!vf) {
		return false;
	}
	bool ok = mCoreLoadStateNamed(duo->core, vf, SAVESTATE_RTC);
	vf->close(vf);
	return ok;
}
