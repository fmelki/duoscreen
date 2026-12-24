// Wider picture for the Golden Sun games.
//
// The GBA only draws 240 columns, and the game only keeps a 256-pixel-wide piece of the room in video
// memory. But the whole room is in work RAM, so the extra columns are drawn here, line by line, from
// that room data plus the same sprites, colours and effects the console is using at that moment.
// The original 240 columns always come from mGBA's own renderer, untouched.
#include <mgba/flags.h>
#include "duo_wide.h"

#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/renderers/video-software.h>
#include <mgba-util/image.h>

#include <stdlib.h>
#include <string.h>

#define EWRAM_SIZE 0x40000
#define ROOM_MAP 0x10000     // 128x128 u32 cells; low 12 bits pick a 16x16 block
#define ROOM_BLOCKS 0x20000  // 4 tilemap entries per block
#define NO_ORIGIN (-1)

struct Layer {
	int kx, ky;   // which 256-pixel square of the room this layer's scroll registers sit in
};

struct DuoWide {
	struct GBA* gba;
	struct GBAVideoRenderer* renderer;
	void (*draw)(struct GBAVideoRenderer*, int);
	bool enabled;
	bool full;
	int mode;         // decided at the top of each frame
	int shownMode;
	struct Layer layer[4];
	uint32_t structAt; // EWRAM offset of the game's layer records, 0 = unknown
	int structStride;
	int rescanIn;
	bool bounded;
	int camX, minX, maxX;
	// Battle layers. Scenery is a panorama that joins up with itself, so it can simply carry on past the
	// screen. Spell effects (and some summon scenes) are only as wide as the screen: those get reflected.
	bool wraps[4];
	int seam[4], normal[4], seen[4], solid[4];
	uint32_t out[WIDE_WIDTH * WIDE_HEIGHT];
};

static DuoWide* s_wide;

// ---------------------------------------------------------------- memory helpers

static inline uint16_t io(const DuoWide* w, uint32_t reg) {
	return w->gba->memory.io[reg >> 1];
}

static inline uint32_t ew32(const DuoWide* w, uint32_t off) {
	const uint8_t* p = (const uint8_t*) w->gba->memory.wram + off;
	return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t) p[3] << 24);
}

static inline uint16_t ew16(const DuoWide* w, uint32_t off) {
	const uint8_t* p = (const uint8_t*) w->gba->memory.wram + off;
	return p[0] | (p[1] << 8);
}

static inline uint16_t vr16(const DuoWide* w, uint32_t off) {
	const uint8_t* p = (const uint8_t*) w->gba->video.vram + off;
	return p[0] | (p[1] << 8);
}

static inline uint8_t vr8(const DuoWide* w, uint32_t off) {
	return ((const uint8_t*) w->gba->video.vram)[off];
}

/** Tilemap entry at 8x8-tile position (tx, ty) of the 256x256-tile room. */
static inline uint16_t roomTile(const DuoWide* w, int tx, int ty) {
	tx &= 255;
	ty &= 255;
	uint32_t block = ew32(w, ROOM_MAP + (uint32_t) ((ty >> 1) * 128 + (tx >> 1)) * 4) & 0xFFF;
	return ew16(w, ROOM_BLOCKS + block * 8 + (uint32_t) ((ty & 1) * 2 + (tx & 1)) * 2);
}

// ---------------------------------------------------------------- finding the room

/** How many of the on-screen tiles match the room data if the layer sits at square (kx, ky). */
static int roomMatches(const DuoWide* w, int bg, int kx, int ky, int step, int* total) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	uint32_t screen = ((cnt >> 8) & 31) * 0x800;
	int sx = (io(w, 0x10 + bg * 4) & 0xFF) >> 3;
	int sy = (io(w, 0x12 + bg * 4) & 0xFF) >> 3;
	int hits = 0;
	int n = 0;
	for (int y = 0; y < 21; y += step) {
		for (int x = 0; x < 30; x += step) {
			uint16_t shown = vr16(w, screen + (uint32_t) (((sy + y) & 31) * 32 + ((sx + x) & 31)) * 2);
			hits += shown == roomTile(w, kx * 32 + sx + x, ky * 32 + sy + y);
			n++;
		}
	}
	*total = n;
	return hits;
}

static bool layerFits(const DuoWide* w, int bg, int kx, int ky) {
	int n;
	int hits = roomMatches(w, bg, kx, ky, 2, &n);
	return hits * 100 >= n * 85;
}

/** Reads the layer positions from the game's own records at off; false if they don't fit the screen. */
static bool readLayers(DuoWide* w, uint32_t off, int stride, bool checkTiles) {
	uint16_t dispcnt = io(w, 0);
	struct Layer found[4];
	bool any = false;
	for (int bg = 1; bg < 4; bg++) {
		uint32_t at = off + (uint32_t) (bg - 1) * stride;
		uint32_t x = ew32(w, at);
		uint32_t y = ew32(w, at + 4);
		found[bg].kx = (x >> 24) & 7;
		found[bg].ky = (y >> 24) & 7;
		if (!(dispcnt & (0x100 << bg))) {
			continue;
		}
		if ((x >> 27) || (y >> 27)) {
			return false;
		}
		int dx = (int) ((x >> 16) & 0xFF) - (io(w, 0x10 + bg * 4) & 0xFF);
		int dy = (int) ((y >> 16) & 0xFF) - (io(w, 0x12 + bg * 4) & 0xFF);
		// The game updates its records a moment before the screen: allow a small step between them.
		int wrapX = dx > 128 ? dx - 256 : (dx < -128 ? dx + 256 : dx);
		int wrapY = dy > 128 ? dy - 256 : (dy < -128 ? dy + 256 : dy);
		if (abs(wrapX) > 8 || abs(wrapY) > 8) {
			return false;
		}
		// If that step crossed a 256-pixel line, the screen is still in the previous square.
		int px = (int) (x >> 16) - wrapX;
		int py = (int) (y >> 16) - wrapY;
		found[bg].kx = (px >> 8) & 7;
		found[bg].ky = (py >> 8) & 7;
		any = true;
	}
	if (!any) {
		return false;
	}
	if (checkTiles) {
		for (int bg = 1; bg < 4; bg++) {
			if ((dispcnt & (0x100 << bg)) && !layerFits(w, bg, found[bg].kx, found[bg].ky)) {
				return false;
			}
		}
	}
	memcpy(w->layer, found, sizeof(found));
	return true;
}

/** The camera's limits sit just before the layer records: x, y, min x, min y, max x, max y. */
static void readBounds(DuoWide* w) {
	w->bounded = false;
	if (!w->structAt) {
		return;
	}
	for (uint32_t back = 0x18; back <= 0x40; back += 4) {
		uint32_t at = w->structAt - back;
		int32_t v[6];
		for (int i = 0; i < 6; i++) {
			v[i] = (int32_t) ew32(w, at + i * 4);
		}
		if ((v[2] | v[3] | v[4] | v[5]) & 0xFFFF) {
			continue;
		}
		if (v[2] < 0 || v[3] < 0 || v[4] > (2048 << 16) || v[5] > (2048 << 16)
				|| v[4] - v[2] < (240 << 16) || v[5] - v[3] < (160 << 16)
				|| v[0] < v[2] || v[0] > v[4] - (240 << 16) || v[1] < v[3] || v[1] > v[5] - (160 << 16)) {
			continue;
		}
		w->bounded = true;
		w->camX = v[0] >> 16;
		w->minX = v[2] >> 16;
		w->maxX = v[4] >> 16;
		return;
	}
}

static bool scanForLayers(DuoWide* w) {
	static const int strides[] = {0x38, 0x30, 0x34, 0x3C, 0x2C, 0x28};
	uint16_t dispcnt = io(w, 0);
	int first = -1;
	for (int bg = 1; bg < 4 && first < 0; bg++) {
		if (dispcnt & (0x100 << bg)) {
			first = bg;
		}
	}
	if (first < 0) {
		return false;
	}
	for (unsigned s = 0; s < sizeof(strides) / sizeof(*strides); s++) {
		for (uint32_t off = 0x28000; off + 0x100 < EWRAM_SIZE; off += 4) {
			if (readLayers(w, off, strides[s], false) && readLayers(w, off, strides[s], true)) {
				w->structAt = off;
				w->structStride = strides[s];
				readBounds(w);
				if (w->bounded) {
					return true;
				}
			}
		}
	}
	w->structAt = 0;
	return false;
}

/** Without the game's records: work each layer's square out from what is on screen. */
static bool matchByTiles(DuoWide* w) {
	uint16_t dispcnt = io(w, 0);
	bool sure = false;
	for (int bg = 1; bg < 4; bg++) {
		struct Layer* l = &w->layer[bg];
		if (!(dispcnt & (0x100 << bg))) {
			continue;
		}
		int best = -1;
		int bestHits = -1;
		int ties = 0;
		int n = 1;
		for (int k = 0; k < 64; k++) {
			int hits = roomMatches(w, bg, k & 7, k >> 3, 2, &n);
			if (hits > bestHits) {
				bestHits = hits;
				best = k;
				ties = 1;
			} else if (hits == bestHits) {
				ties++;
			}
		}
		if (bestHits * 100 < n * 85) {
			return false;
		}
		if (ties == 1) {
			l->kx = best & 7;
			l->ky = best >> 3;
			sure = true;
		} else {
			l->kx = NO_ORIGIN; // e.g. an empty layer: nothing to show at the sides
		}
	}
	return sure;
}

static bool findRoom(DuoWide* w) {
	w->bounded = false;
	uint16_t dispcnt = io(w, 0);
	if (!(dispcnt & 0x0E00)) {
		return false;
	}
	for (int bg = 1; bg < 4; bg++) {
		// Rooms use 256x256 tilemaps with 16-colour or 256-colour tiles; anything else isn't a room.
		if ((dispcnt & (0x100 << bg)) && (io(w, 0x08 + bg * 2) >> 14)) {
			return false;
		}
	}
	if (w->structAt) {
		if (readLayers(w, w->structAt, w->structStride, true)) {
			readBounds(w);
			return true;
		}
	}
	if (w->rescanIn > 0) {
		w->rescanIn--;
	} else {
		w->rescanIn = 20;
		if (scanForLayers(w)) {
			return true;
		}
	}
	return !w->structAt && matchByTiles(w);
}

// ---------------------------------------------------------------- drawing one pixel at the sides

struct Pixel {
	uint16_t color;
	uint8_t layer;  // 0-3 backgrounds, 4 sprites, 5 backdrop
	bool semi;
};

struct ObjPixel {
	uint16_t color;
	uint8_t prio;
	bool set;
	bool semi;
};

/** Columns past the edge of the real screen, reflected back onto it. */
static inline int mirrored(int x) {
	return x < 0 ? -1 - x : (x > 239 ? 479 - x : x);
}

static bool textPixel(const DuoWide* w, int bg, int x, int y, uint16_t* color) {
	const struct Layer* l = &w->layer[bg];
	if (bg == 0) {
		return false; // menus and text boxes: they belong to the original screen
	}
	uint16_t cnt = io(w, 0x08 + bg * 2);
	int sx = io(w, 0x10 + bg * 4) & 0x1FF;
	int sy = io(w, 0x12 + bg * 4) & 0x1FF;
	int px, py;
	uint16_t entry;
	if (w->mode == 1) {
		if (l->kx < 0) {
			return false;
		}
		px = (l->kx << 8) + (sx & 0xFF) + x;
		py = (l->ky << 8) + (sy & 0xFF) + y;
		entry = roomTile(w, px >> 3, py >> 3);
	} else {
		if (!w->wraps[bg]) {
			x = mirrored(x);
		}
		px = (sx + x) & (cnt & 0x4000 ? 511 : 255);
		py = (sy + y) & (cnt & 0x8000 ? 511 : 255);
		int block = (px >> 8) + (py >> 8) * (cnt & 0x4000 ? 2 : 1);
		uint32_t at = (((cnt >> 8) & 31) + block) * 0x800 + (uint32_t) (((py >> 3) & 31) * 32 + ((px >> 3) & 31)) * 2;
		entry = vr16(w, at & 0xFFFF);
	}
	int fx = px & 7;
	int fy = py & 7;
	if (entry & 0x400) {
		fx ^= 7;
	}
	if (entry & 0x800) {
		fy ^= 7;
	}
	uint32_t base = ((cnt >> 2) & 3) * 0x4000;
	int idx;
	if (cnt & 0x80) {
		uint32_t at = base + (entry & 0x3FF) * 64 + fy * 8 + fx;
		idx = at < 0x10000 ? vr8(w, at) : 0;
	} else {
		uint32_t at = base + (entry & 0x3FF) * 32 + fy * 4 + (fx >> 1);
		idx = at < 0x10000 ? (vr8(w, at) >> ((fx & 1) * 4)) & 15 : 0;
		if (idx) {
			idx += (entry >> 12) * 16;
		}
	}
	if (!idx) {
		return false;
	}
	*color = w->gba->video.palette[idx];
	return true;
}

static bool affinePixel(const DuoWide* w, int bg, int32_t sx, int32_t sy, int16_t dx, int16_t dy, int x, uint16_t* color) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	int size = 128 << (cnt >> 14);
	int px = (sx + dx * x) >> 8;
	int py = (sy + dy * x) >> 8;
	if (w->mode == 3 && !w->wraps[bg] && x != mirrored(x)) {
		x = mirrored(x);
		px = (sx + dx * x) >> 8;
		py = (sy + dy * x) >> 8;
	}
	if (cnt & 0x2000) {
		px &= size - 1;
		py &= size - 1;
	} else if (px < 0 || py < 0 || px >= size || py >= size) {
		return false;
	}
	uint32_t screen = ((cnt >> 8) & 31) * 0x800;
	uint32_t base = ((cnt >> 2) & 3) * 0x4000;
	uint32_t tile = vr8(w, (screen + (uint32_t) (py >> 3) * (size >> 3) + (px >> 3)) & 0xFFFF);
	int idx = vr8(w, (base + tile * 64 + (py & 7) * 8 + (px & 7)) & 0xFFFF);
	if (!idx) {
		return false;
	}
	*color = w->gba->video.palette[idx];
	return true;
}

/** Fills in the sprite pixels for the columns from..to (exclusive) of line y. */
static void objLine(const DuoWide* w, int y, int from, int to, struct ObjPixel* line) {
	static const uint8_t W[3][4] = {{8, 16, 32, 64}, {16, 32, 32, 64}, {8, 8, 16, 32}};
	static const uint8_t H[3][4] = {{8, 16, 32, 64}, {8, 8, 16, 32}, {16, 32, 32, 64}};
	uint16_t dispcnt = io(w, 0);
	const uint16_t* oam = w->gba->video.oam.raw;
	bool linear = dispcnt & 0x40;
	bool bitmap = (dispcnt & 7) >= 3;
	for (int i = 0; i < 128; i++) {
		uint16_t a = oam[i * 4];
		uint16_t b = oam[i * 4 + 1];
		uint16_t c = oam[i * 4 + 2];
		bool affine = a & 0x100;
		int kind = (a >> 10) & 3;
		int shape = a >> 14;
		if ((!affine && (a & 0x200)) || shape == 3 || kind >= 2) {
			continue;
		}
		int ow = W[shape][b >> 14];
		int oh = H[shape][b >> 14];
		int bw = affine && (a & 0x200) ? ow * 2 : ow;
		int bh = affine && (a & 0x200) ? oh * 2 : oh;
		int oy = a & 0xFF;
		int row = (y - oy) & 0xFF;
		if (row >= bh) {
			continue;
		}
		int ox = b & 0x1FF;
		if (ox >= 512 - 64 * 2 - WIDE_SIDE) {
			ox -= 512;
		}
		if (ox >= to || ox + bw <= from) {
			continue;
		}
		int prio = (c >> 10) & 3;
		int pa = 256, pb = 0, pc = 0, pd = 256;
		if (affine) {
			int m = (b >> 9) & 31;
			pa = (int16_t) oam[m * 16 + 3];
			pb = (int16_t) oam[m * 16 + 7];
			pc = (int16_t) oam[m * 16 + 11];
			pd = (int16_t) oam[m * 16 + 15];
		}
		for (int x = from > ox ? from : ox; x < to && x < ox + bw; x++) {
			struct ObjPixel* o = &line[x - from];
			if (o->set && o->prio <= prio) {
				continue;
			}
			int tx, ty;
			if (affine) {
				int cx = x - ox - bw / 2;
				int cy = row - bh / 2;
				tx = ((pa * cx + pb * cy) >> 8) + ow / 2;
				ty = ((pc * cx + pd * cy) >> 8) + oh / 2;
				if (tx < 0 || ty < 0 || tx >= ow || ty >= oh) {
					continue;
				}
			} else {
				tx = b & 0x1000 ? ow - 1 - (x - ox) : x - ox;
				ty = b & 0x2000 ? oh - 1 - row : row;
			}
			int tile = c & 0x3FF;
			int idx;
			if (bitmap && tile < 512) {
				continue;
			}
			if (a & 0x2000) {
				int stride = linear ? ow / 4 : 32;
				uint32_t at = ((uint32_t) (tile + (ty >> 3) * stride + (tx >> 3) * 2) * 32 + (ty & 7) * 8 + (tx & 7)) & 0x7FFF;
				idx = vr8(w, 0x10000 + at);
			} else {
				int stride = linear ? ow / 8 : 32;
				uint32_t at = ((uint32_t) (tile + (ty >> 3) * stride + (tx >> 3)) * 32 + (ty & 7) * 4 + ((tx & 7) >> 1)) & 0x7FFF;
				idx = (vr8(w, 0x10000 + at) >> ((tx & 1) * 4)) & 15;
				if (idx) {
					idx += (c >> 12) * 16;
				}
			}
			if (!idx) {
				continue;
			}
			o->set = true;
			o->prio = (uint8_t) prio;
			o->semi = kind == 1;
			o->color = w->gba->video.palette[256 + idx];
		}
	}
}

static bool insideWindow(uint16_t range, int v, int limit) {
	int start = range >> 8;
	int end = range & 0xFF;
	if (end > limit) {
		end = limit;
	}
	if (start > end) {
		return v >= start || v < end;
	}
	return v >= start && v < end;
}

/** Which layers may show at (x, y). Beyond the real screen the nearest real column decides. */
static int windowMask(const DuoWide* w, int x, int y) {
	uint16_t dispcnt = io(w, 0);
	if (!(dispcnt & 0xE000)) {
		return 0x3F;
	}
	x = x < 0 ? 0 : (x > 239 ? 239 : x);
	for (int n = 0; n < 2; n++) {
		if ((dispcnt & (0x2000 << n)) && insideWindow(io(w, 0x40 + n * 2), x, 240)
				&& insideWindow(io(w, 0x44 + n * 2), y, 228)) {
			return (io(w, 0x48) >> (n * 8)) & 0x3F;
		}
	}
	return io(w, 0x4A) & 0x3F;
}

static uint16_t mix(uint16_t a, uint16_t b, int ea, int eb) {
	int out = 0;
	for (int s = 0; s < 15; s += 5) {
		int v = (((a >> s) & 31) * ea + ((b >> s) & 31) * eb) >> 4;
		out |= (v > 31 ? 31 : v) << s;
	}
	return (uint16_t) out;
}

static void drawColumns(DuoWide* w, int y, int from, int to, const int32_t aff[4][4]) {
	uint32_t* row = &w->out[y * WIDE_WIDTH + WIDE_SIDE];
	uint16_t dispcnt = io(w, 0);
	if (dispcnt & 0x80) {
		for (int x = from; x < to; x++) {
			row[x] = 0;
		}
		return;
	}
	struct ObjPixel objs[WIDE_WIDTH];
	memset(objs, 0, sizeof(objs));
	if (dispcnt & 0x1000) {
		objLine(w, y, from, to, objs);
	}
	uint16_t bldcnt = io(w, 0x50);
	int effect = (bldcnt >> 6) & 3;
	int eva = io(w, 0x52) & 31;
	int evb = (io(w, 0x52) >> 8) & 31;
	int evy = io(w, 0x54) & 31;
	eva = eva > 16 ? 16 : eva;
	evb = evb > 16 ? 16 : evb;
	evy = evy > 16 ? 16 : evy;
	int videoMode = dispcnt & 7;
	int order[4];
	int count = 0;
	for (int p = 0; p < 4; p++) {
		for (int bg = 0; bg < 4; bg++) {
			if ((dispcnt & (0x100 << bg)) && (io(w, 0x08 + bg * 2) & 3) == p) {
				if ((videoMode == 1 && bg == 3) || (videoMode == 2 && bg < 2)) {
					continue;
				}
				order[count++] = bg;
			}
		}
	}
	for (int x = from; x < to; x++) {
		if (w->mode == 1 && w->bounded && !w->full) {
			int at = w->camX + x;
			if (at < w->minX || at >= w->maxX) {
				row[x] = 0; // past the edge of the room
				continue;
			}
		}
		int mask = windowMask(w, x, y);
		struct Pixel top[2];
		int n = 0;
		struct ObjPixel* o = &objs[x - from];
		bool objLeft = o->set && (mask & 0x10);
		for (int k = 0; k <= count && n < 2; k++) {
			int prio = k < count ? io(w, 0x08 + order[k] * 2) & 3 : 4;
			if (objLeft && o->prio <= prio) {
				top[n++] = (struct Pixel) {o->color, 4, o->semi};
				objLeft = false;
				if (n == 2) {
					break;
				}
			}
			if (k == count) {
				break;
			}
			int bg = order[k];
			if (!(mask & (1 << bg))) {
				continue;
			}
			uint16_t color;
			bool affine = videoMode == 2 || (videoMode == 1 && bg == 2);
			bool hit = affine
					? affinePixel(w, bg, aff[bg][0], aff[bg][1], (int16_t) aff[bg][2], (int16_t) aff[bg][3], x, &color)
					: textPixel(w, bg, x, y, &color);
			if (hit) {
				top[n++] = (struct Pixel) {color, (uint8_t) bg, false};
			}
		}
		while (n < 2) {
			top[n++] = (struct Pixel) {w->gba->video.palette[0], 5, false};
		}
		uint16_t c = top[0].color;
		bool first = bldcnt & (1 << top[0].layer);
		bool second = bldcnt & (0x100 << top[1].layer);
		if (top[0].semi && second) {
			c = mix(c, top[1].color, eva, evb);
		} else if ((mask & 0x20) && first) {
			if (effect == 1 && second) {
				c = mix(c, top[1].color, eva, evb);
			} else if (effect == 2) {
				c = mix(c, 0x7FFF, 16 - evy, evy);
			} else if (effect == 3) {
				c = mix(c, 0, 16 - evy, 0);
			}
		}
		row[x] = mColorFrom555(c & 0x7FFF) | 0xFF000000;
	}
}

static int colorGap(uint16_t a, uint16_t b) {
	return abs((a & 31) - (b & 31)) + abs(((a >> 5) & 31) - ((b >> 5) & 31)) + abs(((a >> 10) & 31) - ((b >> 10) & 31));
}

/** Compares the colours where a battle layer's right edge meets its left edge with ordinary neighbours. */
static void measureSeam(DuoWide* w, int bg, int y, const int32_t aff[4]) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	bool affine = bg == 2;
	if (affine && aff[3]) {
		return;
	}
	int size = affine ? 128 << (cnt >> 14) : 256;
	int scroll = io(w, 0x10 + bg * 4) & 0x1FF;
	bool keep = w->wraps[bg];
	w->wraps[bg] = true; // read the layer as it is while measuring
	for (int part = 0; part < 4; part++) {
		uint16_t c[2] = {0, 0};
		int col = part * (size / 4) - 1;
		for (int k = 0; k < 2; k++) {
			w->solid[bg] += affine ? affinePixel(w, bg, col * 256, aff[1], 256, 0, k, &c[k])
					: textPixel(w, bg, col + k - scroll, y, &c[k]);
		}
		if (part == 0) {
			w->seam[bg] += colorGap(c[0], c[1]) * 3;
		} else {
			w->normal[bg] += colorGap(c[0], c[1]);
		}
	}
	w->wraps[bg] = keep;
	w->seen[bg]++;
}

static void drawLine(struct GBAVideoRenderer* renderer, int y) {
	DuoWide* w = s_wide;
	if (!w || w->renderer != renderer) {
		return;
	}
	if (!w->enabled || y < 0 || y >= WIDE_HEIGHT) {
		w->draw(renderer, y);
		return;
	}
	const struct GBAVideoSoftwareRenderer* sw = (const struct GBAVideoSoftwareRenderer*) renderer;
	int32_t aff[4][4];
	for (int bg = 0; bg < 4; bg++) {
		aff[bg][0] = sw->bg[bg].sx;
		aff[bg][1] = sw->bg[bg].sy;
		aff[bg][2] = sw->bg[bg].dx;
		aff[bg][3] = sw->bg[bg].dy;
	}
	w->draw(renderer, y);
	if (y == 0) {
		uint16_t dispcnt = io(w, 0);
		w->mode = 0;
		if (!(dispcnt & 0x80)) {
			if ((dispcnt & 7) == 0 && findRoom(w)) {
				w->mode = 1;
			} else if ((dispcnt & 7) == 2) {
				w->mode = 2;
			} else if ((dispcnt & 7) == 1) {
				w->mode = 3;
				for (int bg = 1; bg < 3; bg++) {
					int n = w->seen[bg];
					w->wraps[bg] = n > 0 && w->solid[bg] * 100 >= n * 8 * 97
							&& w->seam[bg] <= w->normal[bg] * 2 + n * 6;
				}
			}
		}
		w->shownMode = w->mode;
		memset(w->seam, 0, sizeof(w->seam));
		memset(w->normal, 0, sizeof(w->normal));
		memset(w->seen, 0, sizeof(w->seen));
		memset(w->solid, 0, sizeof(w->solid));
	}
	if (w->mode == 3 && (y & 1) && y > 20 && y < 132) {
		measureSeam(w, 1, y, aff[1]);
		measureSeam(w, 2, y, aff[2]);
	}
	if (w->mode && !w->full) {
		drawColumns(w, y, -WIDE_SIDE, 0, (const int32_t (*)[4]) aff);
		drawColumns(w, y, 240, 240 + WIDE_SIDE, (const int32_t (*)[4]) aff);
	} else if (w->mode) {
		drawColumns(w, y, -WIDE_SIDE, 240 + WIDE_SIDE, (const int32_t (*)[4]) aff);
	} else {
		uint32_t* row = &w->out[y * WIDE_WIDTH];
		memset(row, 0, WIDE_SIDE * sizeof(*row));
		memset(row + WIDE_SIDE + 240, 0, WIDE_SIDE * sizeof(*row));
	}
}

// ---------------------------------------------------------------- showing sprites past the old screen edge

static uint16_t rom16(const struct GBA* gba, uint32_t off) {
	const uint8_t* p = (const uint8_t*) gba->memory.rom + off;
	return p[0] | (p[1] << 8);
}

static uint32_t rom32(const struct GBA* gba, uint32_t off) {
	return rom16(gba, off) | ((uint32_t) rom16(gba, off + 2) << 16);
}

static void patch16(struct GBA* gba, uint32_t off, uint16_t value) {
	int16_t old;
	GBAPatch16(gba->cpu, 0x08000000 + off, (int16_t) value, &old);
}

static void patch32(struct GBA* gba, uint32_t off, uint32_t value) {
	int32_t old;
	GBAPatch32(gba->cpu, 0x08000000 + off, (int32_t) value, &old);
}

/**
 * The game skips sprites that are off its 240-pixel screen. Widens those checks in the emulator's
 * in-memory copy of the game (never in the file), or puts them back.
 */
static void patchSpriteChecks(struct GBA* gba, bool on) {
	const uint32_t scan = 0x100000;
	if (!gba->memory.rom || gba->memory.romSize < scan) {
		return;
	}
	const uint32_t fromBias = on ? 0x001FFFFF : 0x0037FFFF;
	const uint32_t fromSpan = on ? 0x012FFFFE : 0x015FFFFE;
	const uint32_t toBias = on ? 0x0037FFFF : 0x001FFFFF;
	const uint32_t toSpan = on ? 0x015FFFFE : 0x012FFFFE;
	for (uint32_t off = 0; off + 8 < scan; off += 2) {
		uint16_t op = rom16(gba, off);
		// Object loop: position + 32 must be below 304 (a pair of constants).
		if (!(off & 3) && rom32(gba, off) == fromBias && rom32(gba, off + 4) == fromSpan) {
			patch32(gba, off, toBias);
			patch32(gba, off + 4, toSpan);
			continue;
		}
		// Sprite drawing: "x > 239: skip" followed by "y > 159: skip".
		if ((op & 0xF8FF) == 0x28EF && (rom16(gba, off + 4) & 0xF8FF) == 0x289F
				&& (rom16(gba, off + 6) & 0xFF00) == 0xDC00) {
			uint16_t branch = rom16(gba, off + 2);
			uint16_t skip = (uint16_t) (0xDC00 | ((rom16(gba, off + 6) & 0xFF) + 2));
			if (on && branch == skip) {
				patch16(gba, off + 2, 0x46C0); // nop
			} else if (!on && branch == 0x46C0) {
				patch16(gba, off + 2, skip);
			}
			continue;
		}
		// Single sprites: x + 32 must be at most 304.
		if ((op & 0xF8FF) == (on ? 0x2098 : 0x20B0) && (rom16(gba, off + 2) & 0xF8FF) == (on ? 0x3020 : 0x3038)
				&& (rom16(gba, off + 4) & 0xFFC0) == 0x0040 && (rom16(gba, off + 6) & 0xFFC0) == 0x4280) {
			patch16(gba, off, (uint16_t) ((op & 0xFF00) | (on ? 0xB0 : 0x98)));
			patch16(gba, off + 2, (uint16_t) ((rom16(gba, off + 2) & 0xFF00) | (on ? 0x38 : 0x20)));
		}
	}
}

// ---------------------------------------------------------------- setup

DuoWide* wide_open(struct GBA* gba) {
	if (!gba || !gba->video.renderer) {
		return NULL;
	}
	DuoWide* w = calloc(1, sizeof(*w));
	w->gba = gba;
	w->renderer = gba->video.renderer;
	w->draw = w->renderer->drawScanline;
	w->renderer->drawScanline = drawLine;
	s_wide = w;
	return w;
}

void wide_close(DuoWide* w) {
	if (!w) {
		return;
	}
	w->renderer->drawScanline = w->draw;
	if (s_wide == w) {
		s_wide = NULL;
	}
	free(w);
}

void wide_set_enabled(DuoWide* w, bool on) {
	if (!w || w->enabled == on) {
		return;
	}
	w->enabled = on;
	patchSpriteChecks(w->gba, on);
	wide_forget(w);
}

bool wide_enabled(DuoWide* w) {
	return w && w->enabled;
}

void wide_forget(DuoWide* w) {
	if (!w) {
		return;
	}
	w->structAt = 0;
	w->rescanIn = 0;
	w->mode = 0;
	w->shownMode = 0;
}

const uint32_t* wide_frame(DuoWide* w, const uint32_t* center) {
	if (!w->full || !w->shownMode) {
		for (int y = 0; y < WIDE_HEIGHT; y++) {
			memcpy(&w->out[y * WIDE_WIDTH + WIDE_SIDE], center + y * 240, 240 * sizeof(uint32_t));
		}
	}
	return w->out;
}

int wide_mode(DuoWide* w) {
	return w ? w->shownMode : 0;
}

#ifdef DUO_WIDE_TEST
void wide_test_full(DuoWide* w, bool on) {
	w->full = on;
}
#endif
