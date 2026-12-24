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
#define LINES 160
#define MAX_SITES 24
#define REGS 44              // display registers 0x00-0x56
#define SOLID 0x8000         // marks a drawn pixel in the row buffers
#define MAX_COLUMNS (240 + 2 * WIDE_MAX_SIDE)
#define MAX_ROWS (160 + 2 * WIDE_MAX_TALL)
#define BATTLE_END 136       // battle messages and menus start on this line
#define EDGE 8               // how much of a room's edge repeats past it (a power of two)
#define FADE 28              // battle effects fade out over this many pixels past the screen

struct Layer {
	int kx, ky;   // which 256-pixel square of the room this layer's scroll registers sit in
};

struct DuoWide {
	struct GBA* gba;
	struct GBAVideoRenderer* renderer;
	void (*draw)(struct GBAVideoRenderer*, int);
	int side, tall;
	bool skip;
	bool full;
	bool scanned;
	int siteCount;
	struct {
		uint32_t off;
		int kind;
		uint16_t skip;
	} sites[MAX_SITES];
	int mode;         // decided at the top of each frame
	int shownMode;
	struct Layer layer[4];
	uint32_t structAt; // EWRAM offset of the game's layer records, 0 = unknown
	int structStride;
	bool structBackwards; // records run from background 3 to 1
	int rescanIn;
	bool bounded;
	int camX, minX, maxX;
	int camY, minY, maxY;
	// Battle layers. Scenery is a panorama that joins up with itself, so it can simply carry on past the
	// screen. Spell effects (and some summon scenes) are only as wide as the screen: those get reflected.
	bool wraps[4];
	bool lastWraps;
	bool scene[4];     // a full picture rather than loose effects
	int seam[4], normal[4], seen[4], solid[4];
	// What each line of this frame was drawn with; `regs` is the line being drawn now.
	const uint16_t* regs;
	uint16_t lineRegs[LINES][REGS];
	int32_t lineAff[LINES][4][4];
	uint32_t out[MAX_COLUMNS * MAX_ROWS];
};

static DuoWide* s_wide;

// ---------------------------------------------------------------- memory helpers

static inline uint16_t io(const DuoWide* w, uint32_t reg) {
	return w->regs[reg >> 1];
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
static bool readLayers(DuoWide* w, uint32_t off, int stride, bool backwards, bool checkTiles) {
	uint16_t dispcnt = io(w, 0);
	struct Layer found[4];
	bool any = false;
	for (int bg = 1; bg < 4; bg++) {
		uint32_t at = off + (uint32_t) (backwards ? 3 - bg : bg - 1) * stride;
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
		w->camY = v[1] >> 16;
		w->minY = v[3] >> 16;
		w->maxY = v[5] >> 16;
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
			for (int back = 1; back >= 0; back--) {
				if (readLayers(w, off, strides[s], back, false) && readLayers(w, off, strides[s], back, true)) {
					w->structAt = off;
					w->structStride = strides[s];
					w->structBackwards = back;
					readBounds(w);
					if (w->bounded) {
						return true;
					}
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
		if (readLayers(w, w->structAt, w->structStride, w->structBackwards, true)) {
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

// ---------------------------------------------------------------- one line of one layer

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

/** Reads one pixel of tile `entry`; 0 if it's see-through. */
static inline uint16_t tilePixel(const DuoWide* w, uint16_t cnt, uint16_t entry, int fx, int fy) {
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
	return idx ? w->gba->video.palette[idx] | SOLID : 0;
}

/**
 * Past a room's own edge, memory holds other rooms. Repeat this one's outermost tiles instead: they
 * are usually plain darkness, or more of the same ground, trees or water.
 */
static inline int insideRoom(int at, int min, int max) {
	if (at < min) {
		return min + ((at - min) & (EDGE - 1));
	}
	return at >= max ? max - EDGE + ((at - max) & (EDGE - 1)) : at;
}

/** Text layer pixels for columns from..to of line y, into line[0...]. */
static void textLine(const DuoWide* w, int bg, int y, int from, int to, uint16_t* line) {
	const struct Layer* l = &w->layer[bg];
	uint16_t cnt = io(w, 0x08 + bg * 2);
	int sx = io(w, 0x10 + bg * 4) & 0x1FF;
	int sy = io(w, 0x12 + bg * 4) & 0x1FF;
	bool room = w->mode == 1 && bg != 0;
	if ((bg == 0 && (y < 0 || y > 159)) || (room && l->kx < 0)) {
		memset(line, 0, (size_t) (to - from) * sizeof(*line));
		return;
	}
	int lastTile = INT32_MIN;
	uint16_t entry = 0;
	for (int x = from; x < to; x++) {
		uint16_t* out = &line[x - from];
		if (bg == 0 && (x < 0 || x > 239)) {
			*out = 0; // menus and text boxes belong to the original screen
			continue;
		}
		int px, py;
		if (room) {
			int rx = x;
			int ry = y;
			if (w->bounded) {
				rx = insideRoom(w->camX + x, w->minX, w->maxX) - w->camX;
				ry = insideRoom(w->camY + y, w->minY, w->maxY) - w->camY;
			}
			px = (l->kx << 8) + (sx & 0xFF) + rx;
			py = (l->ky << 8) + (sy & 0xFF) + ry;
			if ((px >> 3) != lastTile) {
				lastTile = px >> 3;
				entry = roomTile(w, px >> 3, py >> 3);
			}
		} else {
			int from_ = w->mode == 3 && !w->wraps[bg] ? mirrored(x) : x;
			px = (sx + from_) & (cnt & 0x4000 ? 511 : 255);
			py = (sy + y) & (cnt & 0x8000 ? 511 : 255);
			if ((px >> 3) != lastTile) {
				lastTile = px >> 3;
				int block = (px >> 8) + (py >> 8) * (cnt & 0x4000 ? 2 : 1);
				uint32_t at = (((cnt >> 8) & 31) + block) * 0x800
						+ (uint32_t) (((py >> 3) & 31) * 32 + ((px >> 3) & 31)) * 2;
				entry = vr16(w, at & 0xFFFF);
			}
		}
		*out = tilePixel(w, cnt, entry, px & 7, py & 7);
	}
}

static uint16_t affinePixel(const DuoWide* w, uint16_t cnt, int px, int py) {
	int size = 128 << (cnt >> 14);
	if (cnt & 0x2000) {
		px &= size - 1;
		py &= size - 1;
	} else if (px < 0 || py < 0 || px >= size || py >= size) {
		return 0;
	}
	uint32_t screen = ((cnt >> 8) & 31) * 0x800;
	uint32_t base = ((cnt >> 2) & 3) * 0x4000;
	uint32_t tile = vr8(w, (screen + (uint32_t) (py >> 3) * (size >> 3) + (px >> 3)) & 0xFFFF);
	int idx = vr8(w, (base + tile * 64 + (py & 7) * 8 + (px & 7)) & 0xFFFF);
	return idx ? w->gba->video.palette[idx] | SOLID : 0;
}

static void affineLine(const DuoWide* w, int bg, const int32_t a[4], int from, int to, uint16_t* line) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	bool reflect = w->mode == 3 && !w->wraps[bg];
	for (int x = from; x < to; x++) {
		int at = reflect ? mirrored(x) : x;
		line[x - from] = affinePixel(w, cnt, (a[0] + (int16_t) a[2] * at) >> 8, (a[1] + (int16_t) a[3] * at) >> 8);
	}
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
		if (a == 0xC0 && b == 0xC0 && c == 0xC0) {
			continue; // unused entry, parked just below the real screen
		}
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
		if (oy >= 160 + w->tall) {
			oy -= 256;
		}
		int row = y - oy;
		if (row < 0 || row >= bh) {
			continue;
		}
		int ox = b & 0x1FF;
		if (ox >= 240 + WIDE_MAX_SIDE) {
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

static bool pastRoom(const DuoWide* w, int x, int y) {
	if (w->mode != 1 || !w->bounded || w->full) {
		return false;
	}
	return w->camX + x < w->minX || w->camX + x >= w->maxX || w->camY + y < w->minY || w->camY + y >= w->maxY;
}

/** Puts the layers of one pixel together the way the console does. */
static uint16_t compose(const DuoWide* w, const uint16_t rows[4][MAX_COLUMNS], const int* order, const int* prios,
		int count, const struct ObjPixel* o, int i, int mask, int without) {
	uint16_t color[2];
	int layer[2];
	int n = 0;
	bool semi = false;
	bool objLeft = o->set && (mask & 0x10);
	for (int k = 0; k <= count && n < 2; k++) {
		if (objLeft && (k == count || o->prio <= prios[k])) {
			semi = n == 0 && o->semi;
			color[n] = o->color;
			layer[n++] = 4;
			objLeft = false;
			if (n == 2) {
				break;
			}
		}
		if (k == count) {
			break;
		}
		int bg = order[k];
		if ((mask & (1 << bg)) && !(without & (1 << bg)) && (rows[bg][i] & SOLID)) {
			color[n] = rows[bg][i];
			layer[n++] = bg;
		}
	}
	while (n < 2) {
		color[n] = w->gba->video.palette[0];
		layer[n++] = 5;
	}
	uint16_t bldcnt = io(w, 0x50);
	int effect = (bldcnt >> 6) & 3;
	bool first = bldcnt & (1 << layer[0]);
	bool second = bldcnt & (0x100 << layer[1]);
	int eva = io(w, 0x52) & 31;
	int evb = (io(w, 0x52) >> 8) & 31;
	int evy = io(w, 0x54) & 31;
	eva = eva > 16 ? 16 : eva;
	evb = evb > 16 ? 16 : evb;
	evy = evy > 16 ? 16 : evy;
	uint16_t c = color[0] & 0x7FFF;
	if (semi && second) {
		return mix(c, color[1], eva, evb);
	}
	if ((mask & 0x20) && first) {
		if (effect == 1 && second) {
			return mix(c, color[1], eva, evb);
		}
		if (effect == 2) {
			return mix(c, 0x7FFF, 16 - evy, evy);
		}
		if (effect == 3) {
			return mix(c, 0, 16 - evy, 0);
		}
	}
	return c;
}

/**
 * Draws columns from..to of row y (which may be above or below the real screen). In battle, rows above the
 * scenery's top edge pass the reflected line in `scenery`, while sprites and menus stay on row y.
 */
static void drawRow(DuoWide* w, int y, int scenery, int from, int to, const int32_t aff[4][4], int window) {
	uint32_t* out = &w->out[(y + w->tall) * (240 + 2 * w->side) + w->side];
	uint16_t dispcnt = io(w, 0);
	if (dispcnt & 0x80) {
		memset(out + from, 0, (size_t) (to - from) * sizeof(*out));
		return;
	}
	struct ObjPixel objs[MAX_COLUMNS];
	memset(objs, 0, (size_t) (to - from) * sizeof(*objs));
	if (dispcnt & 0x1000) {
		objLine(w, y, from, to, objs);
	}
	int videoMode = dispcnt & 7;
	int order[4], prios[4];
	int count = 0;
	uint16_t rows[4][MAX_COLUMNS];
	int loose = 0; // effect layers, which fade out past the screen
	for (int p = 0; p < 4; p++) {
		for (int bg = 0; bg < 4; bg++) {
			if (!(dispcnt & (0x100 << bg)) || (io(w, 0x08 + bg * 2) & 3) != p
					|| (videoMode == 1 && bg == 3) || (videoMode == 2 && bg < 2)) {
				continue;
			}
			order[count] = bg;
			prios[count++] = p;
			if (videoMode == 2 || (videoMode == 1 && bg == 2)) {
				affineLine(w, bg, aff[bg], from, to, rows[bg]);
			} else {
				textLine(w, bg, bg == 0 ? y : scenery, from, to, rows[bg]);
			}
			if (w->mode == 3 && bg && !w->wraps[bg] && !w->scene[bg]) {
				loose |= 1 << bg;
			}
		}
	}
	int above = scenery - y > 0 ? scenery - y : 0;
	for (int x = from; x < to; x++) {
		int i = x - from;
		int mask = window >= 0 ? window : windowMask(w, x, y < 0 ? 0 : (y > 159 ? 159 : y));
		if (w->mode == 3 && (y >= BATTLE_END || !(mask & 6)) && !w->full) {
			out[x] = 0xFF000000; // beside the message area
			continue;
		}
		if (pastRoom(w, x, y)) {
			objs[i].set = false;
		}
		uint16_t c = compose(w, rows, order, prios, count, &objs[i], i, mask, 0);
		if (loose && !w->full) {
			int past = x < 0 ? -x : (x > 239 ? x - 239 : 0);
			past = past > above / 2 ? past : above / 2;
			if (past > 0) {
				int keep = past >= FADE ? 0 : 16 - past * 16 / FADE;
				c = mix(c, compose(w, rows, order, prios, count, &objs[i], i, mask, loose), keep, 16 - keep);
			}
		}
		out[x] = mColorFrom555(c & 0x7FFF) | 0xFF000000;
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
		uint16_t c[2];
		int col = part * (size / 4) - 1;
		if (affine) {
			c[0] = affinePixel(w, cnt, col, aff[1] >> 8);
			c[1] = affinePixel(w, cnt, col + 1, aff[1] >> 8);
		} else {
			textLine(w, bg, y, col - scroll, col - scroll + 2, c);
		}
		w->solid[bg] += (c[0] >> 15) + (c[1] >> 15);
		if (part == 0) {
			w->seam[bg] += colorGap(c[0], c[1]) * 3;
		} else {
			w->normal[bg] += colorGap(c[0], c[1]);
		}
	}
	w->wraps[bg] = keep;
	w->seen[bg]++;
}

/** Sorts the battle layers into scenery and effects, from what this frame's lines showed. */
static void judgeLayers(DuoWide* w) {
	for (int bg = 1; bg < 3; bg++) {
		int n = w->seen[bg];
		w->scene[bg] = n > 0 && w->solid[bg] * 100 >= n * 8 * 97;
		w->wraps[bg] = w->scene[bg] && w->seam[bg] <= w->normal[bg] * 2 + n * 6;
	}
	if (w->scene[1] || w->scene[2]) {
		w->lastWraps = w->wraps[1] || w->wraps[2];
		return;
	}
	// Caught halfway through a swap: the fuller layer is the scenery, and it's what it was a frame ago.
	int best = w->solid[2] > w->solid[1] ? 2 : 1;
	if (w->solid[best] * 100 >= w->seen[best] * 8 * 60 && w->seen[best]) {
		w->scene[best] = true;
		w->wraps[best] = w->lastWraps;
	}
}

/** Decides what kind of picture this frame is. Called on its first line. */
static void startFrame(DuoWide* w) {
	uint16_t dispcnt = io(w, 0);
	w->mode = 0;
	if (!(dispcnt & 0x80)) {
		if ((dispcnt & 7) == 0 && findRoom(w)) {
			w->mode = 1;
		} else if ((dispcnt & 7) == 2) {
			w->mode = 2;
		} else if ((dispcnt & 7) == 1) {
			w->mode = 3;
		}
	}
	w->shownMode = w->mode;
	memset(w->seam, 0, sizeof(w->seam));
	memset(w->normal, 0, sizeof(w->normal));
	memset(w->seen, 0, sizeof(w->seen));
	memset(w->solid, 0, sizeof(w->solid));
}

/**
 * Carries the world map's perspective on past the screen. Its scale is one over a straight line, and its
 * position follows the scale, so the first and last lines give the rest.
 */
static void mapLine(const DuoWide* w, int y, int bg, int32_t out[4]) {
	const int32_t* t = w->lineAff[0][bg];
	const int32_t* b = w->lineAff[159][bg];
	double dt = t[2];
	double db = b[2];
	if (dt <= 0 || db <= 0 || dt - db < 2) {
		// Flat: keep going at the same rate.
		for (int i = 0; i < 4; i++) {
			out[i] = t[i] + (int32_t) ((int64_t) (b[i] - t[i]) * y / 159);
		}
		return;
	}
	double at = 1.0 / dt + (1.0 / db - 1.0 / dt) * y / 159.0;
	double scale = 1.0 / at;
	double along = (scale - dt) / (db - dt);
	out[0] = (int32_t) (t[0] + (b[0] - t[0]) * along);
	out[1] = (int32_t) (t[1] + (b[1] - t[1]) * along);
	out[2] = (int32_t) (scale + 0.5);
	out[3] = t[3];
	// Keep the middle column where it was, despite the rounding of the scale.
	out[0] += (int32_t) ((scale - out[2]) * 120);
}

static void blackRow(DuoWide* w, int y) {
	int width = 240 + 2 * w->side;
	memset(&w->out[(y + w->tall) * width], 0, (size_t) width * sizeof(uint32_t));
}

/** Darkens the reflected scenery towards the top, so it reads as a backdrop. The status box stays bright. */
static void dimReflection(DuoWide* w, int y, int up) {
	int width = 240 + 2 * w->side;
	uint32_t* row = &w->out[(y + w->tall) * width];
	uint16_t box[240] = {0};
	if (y >= 0) {
		w->regs = w->lineRegs[y];
		textLine(w, 0, y, 0, 240, box);
	}
	int keep = 256 - up * 3;
	for (int i = 0; i < width; i++) {
		int x = i - w->side;
		if (x >= 0 && x < 240 && (box[x] & SOLID)) {
			continue;
		}
		uint32_t c = row[i];
		row[i] = 0xFF000000 | ((((c & 0xFF00FF) * keep) >> 8) & 0xFF00FF) | ((((c & 0xFF00) * keep) >> 8) & 0xFF00);
	}
}

/** True while the opening or closing shutter of a battle covers line y (the status box sits further right). */
static bool shut(const DuoWide* w, int y) {
	const uint32_t* row = &w->out[(y + w->tall) * (240 + 2 * w->side) + w->side];
	for (int x = 0; x < 72; x++) {
		if (row[x < 32 ? x : x + 68] & 0xFFFFFF) {
			return false;
		}
	}
	return true;
}

/** Everything above and below the real screen, once all of its lines are known. */
static void finishFrame(DuoWide* w) {
	int from = -w->side;
	int to = 240 + w->side;
	if (w->mode != 3) {
		for (int y = -w->tall; y < 160 + w->tall; y++) {
			if (y == 0) {
				y = 160;
			}
			if (y >= 160 + w->tall) {
				break;
			}
			if (!w->mode) {
				blackRow(w, y);
				continue;
			}
			int32_t aff[4][4] = {{0}};
			w->regs = w->lineRegs[y < 0 ? 0 : 159];
			if (w->mode == 2) {
				mapLine(w, y, 2, aff[2]);
				mapLine(w, y, 3, aff[3]);
			}
			drawRow(w, y, y, from, to, (const int32_t (*)[4]) aff, -1);
		}
		return;
	}
	// Battle: the scenery sits in a window, with black above it. Extend it to the top of the picture and
	// leave the message area at the bottom black.
	for (int y = 160; y < 160 + w->tall; y++) {
		blackRow(w, y);
	}
	int top = 0;
	int open = 0;
	for (; top < 80; top++) {
		w->regs = w->lineRegs[top];
		open = windowMask(w, 120, top);
		if (open & 6) {
			// Some battles leave the first lines empty instead of closing the window over them.
			int32_t probe[4];
			memcpy(probe, w->lineAff[top][2], sizeof(probe));
			uint16_t line1[4] = {0}, line2[4] = {0};
			uint16_t dispcnt = io(w, 0);
			for (int i = 0; i < 4; i++) {
				if (dispcnt & 0x200) {
					textLine(w, 1, top, 24 + i * 60, 25 + i * 60, &line1[i]);
				}
				if (dispcnt & 0x400) {
					affineLine(w, 2, probe, 24 + i * 60, 25 + i * 60, &line2[i]);
				}
			}
			bool drawn1 = (line1[0] | line1[1] | line1[2] | line1[3]) & SOLID;
			bool drawn2 = (line2[0] | line2[1] | line2[2] | line2[3]) & SOLID;
			// Go by the scenery itself when there is some: effects can start on a different line.
			if (w->scene[1] || w->scene[2] ? (w->scene[1] && drawn1) || (w->scene[2] && drawn2) : drawn1 || drawn2) {
				break;
			}
		}
	}
	if (top == 80) {
		for (int y = -w->tall; y < 0; y++) {
			blackRow(w, y); // the scene is opening or closing
		}
		return;
	}
	if (top > 24) {
		for (int y = -w->tall; y < 0; y++) {
			blackRow(w, y);
		}
		return;
	}
	if (shut(w, top + 8)) {
		for (int y = -w->tall; y < 0; y++) {
			blackRow(w, y); // still opening
		}
		return;
	}
	for (int y = -w->tall; y < top; y++) {
		int source = 2 * top - 1 - y;
		w->regs = w->lineRegs[source];
		open = windowMask(w, 120, source);
		const int32_t (*aff)[4] = (const int32_t (*)[4]) w->lineAff[source];
		int32_t real[4][4];
		int32_t step = w->lineAff[top + 1][2][1] - w->lineAff[top][2][1];
		int32_t sy = w->lineAff[top][2][1] - step * (top - y);
		if (w->wraps[2] && sy >= 0) {
			// The scenery really does go on up here.
			w->regs = w->lineRegs[top];
			memcpy(real, w->lineAff[top], sizeof(real));
			real[2][1] = sy;
			aff = (const int32_t (*)[4]) real;
		}
		if (shut(w, source > 135 ? 135 : source)) {
			if (y < 0) {
				blackRow(w, y);
			}
			continue;
		}
		drawRow(w, y, source, from, to, aff, open | 0x11);
		if (source != y && aff == (const int32_t (*)[4]) w->lineAff[source]) {
			dimReflection(w, y, top - y);
		}
	}
}

static void drawLine(struct GBAVideoRenderer* renderer, int y) {
	DuoWide* w = s_wide;
	if (!w || w->renderer != renderer) {
		return;
	}
	if (!w->side || w->skip || y < 0 || y >= LINES) {
		w->draw(renderer, y);
		return;
	}
	const struct GBAVideoSoftwareRenderer* sw = (const struct GBAVideoSoftwareRenderer*) renderer;
	int32_t (*aff)[4] = w->lineAff[y];
	for (int bg = 0; bg < 4; bg++) {
		aff[bg][0] = sw->bg[bg].sx;
		aff[bg][1] = sw->bg[bg].sy;
		aff[bg][2] = sw->bg[bg].dx;
		aff[bg][3] = sw->bg[bg].dy;
	}
	w->draw(renderer, y);
	memcpy(w->lineRegs[y], w->gba->memory.io, sizeof(w->lineRegs[y]));
	w->regs = w->lineRegs[y];
	if (y == 0) {
		startFrame(w);
	}
	if (w->mode == 3 && (y & 1) && y > 20 && y < 132) {
		measureSeam(w, 1, y, aff[1]);
		measureSeam(w, 2, y, aff[2]);
	}
	const int32_t (*lines)[4] = (const int32_t (*)[4]) aff;
	if (w->mode == 3 && !w->full) {
		// Battle layers swap jobs from one frame to the next, so wait until the whole frame is known.
	} else if (!w->mode) {
		blackRow(w, y);
	} else if (w->full) {
		drawRow(w, y, y, -w->side, 240 + w->side, lines, -1);
	} else {
		drawRow(w, y, y, -w->side, 0, lines, -1);
		drawRow(w, y, y, 240, 240 + w->side, lines, -1);
	}
	uint32_t* middle = &w->out[(y + w->tall) * (240 + 2 * w->side) + w->side];
	if (!w->full || !w->mode) {
		memcpy(middle, &sw->outputBuffer[sw->outputBufferStride * y], 240 * sizeof(uint32_t));
	}
	if (y == LINES - 1) {
		if (w->mode == 3) {
			judgeLayers(w);
			for (int line = 0; line < LINES && !w->full; line++) {
				w->regs = w->lineRegs[line];
				lines = (const int32_t (*)[4]) w->lineAff[line];
				if (shut(w, line)) {
					uint32_t* row = &w->out[(line + w->tall) * (240 + 2 * w->side)];
					memset(row, 0, (size_t) w->side * sizeof(*row));
					memset(row + w->side + 240, 0, (size_t) w->side * sizeof(*row));
					continue;
				}
				drawRow(w, line, line, -w->side, 0, lines, -1);
				drawRow(w, line, line, 240, 240 + w->side, lines, -1);
			}
		}
		if (w->tall) {
			finishFrame(w);
		}
		w->regs = w->gba->memory.io;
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
 * The game skips sprites that are off its 240x160 screen. Moves those limits out by side and tall pixels
 * in the emulator's in-memory copy of the game (never in the file). 0, 0 puts them back.
 */
static void patchSpriteChecks(DuoWide* w, int side, int tall) {
	struct GBA* gba = w->gba;
	const uint32_t scan = 0x100000;
	if (!gba->memory.rom || gba->memory.romSize < scan) {
		return;
	}
	if (!w->scanned) {
		w->scanned = true;
		for (uint32_t off = 0; off + 24 < scan && w->siteCount < MAX_SITES; off += 2) {
			uint16_t op = rom16(gba, off);
			int kind = 0;
			if (!(off & 3) && rom32(gba, off) == 0x001FFFFF && rom32(gba, off + 4) == 0x012FFFFE) {
				// Object loop: position + 32 must be below 304. Often followed by the limits for y.
				kind = rom32(gba, off + 8) == 0xFFE00000 && rom32(gba, off + 12) == 0x00DFFFFF ? 2 : 1;
			} else if ((op & 0xF8FF) == 0x28EF && (rom16(gba, off + 2) & 0xFF00) == 0xDC00
					&& (rom16(gba, off + 4) & 0xF8FF) == 0x289F && (rom16(gba, off + 6) & 0xFF00) == 0xDC00) {
				kind = 3; // Sprite drawing: "x > 239: skip" then "y > 159: skip"
			} else if ((op & 0xF8FF) == 0x2098 && (rom16(gba, off + 2) & 0xF8FF) == 0x3020
					&& (rom16(gba, off + 4) & 0xFFC0) == 0x0040 && (rom16(gba, off + 6) & 0xFFC0) == 0x4280) {
				kind = 4; // Single sprites: x + 32 must be at most 304, then y + 32 at most 240
			}
			if (kind) {
				w->sites[w->siteCount].off = off;
				w->sites[w->siteCount].kind = kind;
				w->sites[w->siteCount++].skip = rom16(gba, off + 2);
			}
		}
	}
	for (int i = 0; i < w->siteCount; i++) {
		uint32_t off = w->sites[i].off;
		switch (w->sites[i].kind) {
		case 2:
			patch32(gba, off + 8, (uint32_t) -((32 + tall) << 16));
			patch32(gba, off + 12, ((uint32_t) (224 + tall) << 16) - 1);
			// Fall through
		case 1:
			patch32(gba, off, ((uint32_t) (32 + side) << 16) - 1);
			patch32(gba, off + 4, ((uint32_t) (304 + 2 * side) << 16) - 2);
			break;
		case 3:
			patch16(gba, off + 2, side ? 0x46C0 : w->sites[i].skip); // nop, or the original branch
			patch16(gba, off + 4, (uint16_t) ((rom16(gba, off + 4) & 0xFF00) | (159 + tall)));
			break;
		case 4:
			patch16(gba, off, (uint16_t) ((rom16(gba, off) & 0xFF00) | (152 + side)));
			patch16(gba, off + 2, (uint16_t) ((rom16(gba, off + 2) & 0xFF00) | (32 + side)));
			if ((rom16(gba, off + 14) & 0xF8FF) >= 0x3020 && (rom16(gba, off + 14) & 0xF800) == 0x3000
					&& (rom16(gba, off + 16) & 0xF800) == 0x2800) {
				int limit = 240 + tall;
				patch16(gba, off + 14, (uint16_t) ((rom16(gba, off + 14) & 0xFF00) | (32 + tall)));
				patch16(gba, off + 16, (uint16_t) ((rom16(gba, off + 16) & 0xFF00) | (limit > 255 ? 255 : limit)));
			}
			break;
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
	w->regs = gba->memory.io;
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

void wide_set_size(DuoWide* w, int side, int tall) {
	if (!w) {
		return;
	}
	side = side < 0 ? 0 : (side > WIDE_MAX_SIDE ? WIDE_MAX_SIDE : side);
	tall = !side || tall < 0 ? 0 : (tall > WIDE_MAX_TALL ? WIDE_MAX_TALL : tall);
	if (side == w->side && tall == w->tall) {
		return;
	}
	w->side = side;
	w->tall = tall;
	memset(w->out, 0, sizeof(w->out));
	patchSpriteChecks(w, side, tall);
	wide_forget(w);
}

bool wide_enabled(DuoWide* w) {
	return w && w->side;
}

int wide_side(DuoWide* w) {
	return w ? w->side : 0;
}

int wide_tall(DuoWide* w) {
	return w ? w->tall : 0;
}

void wide_set_skip(DuoWide* w, bool skip) {
	if (w) {
		w->skip = skip;
	}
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

const uint32_t* wide_frame(DuoWide* w) {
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
