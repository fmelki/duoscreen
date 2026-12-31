// Wider picture for the Golden Sun games.
//
// The GBA only draws 240 columns, and the game only keeps a 256-pixel-wide piece of the room in video
// memory. But the whole room is in work RAM, so the extra columns are drawn here, line by line, from
// that room data plus the same sprites, colours and effects the console is using at that moment.
// The original 240 columns always come from mGBA's own renderer, untouched.
#include <mgba/flags.h>
#include "duo_wide.h"

#include <mgba/internal/arm/arm.h>
#include <mgba/internal/arm/isa-inlines.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/renderers/video-software.h>
#include <mgba-util/image.h>

#include <stdlib.h>
#include <string.h>

#define EWRAM_SIZE 0x40000
#define ROOM_MAP 0x10000     // 128x128 u32 cells; low 12 bits pick a 16x16 block
#define ROOM_BLOCKS 0x20000  // 4 tilemap entries per block
#define LINES 160
#define BLOCK_BYTES 0xA000   // how much of that table the world map uses
#define SWAY 4               // water may bob this far around the camera's position; haze goes further
#define DRIFT_FOR 8          // frames it takes to tell the two apart
#define SWAY_HOLD 60         // frames a layer must keep to the camera before it counts as scenery again
#define ROOM_HOLD 30         // frames a new room gets to set its limits
#define SHAKE 32             // the furthest an earthquake moves the picture
#define SHAKE_HOLD 8         // frames to wait for the next jolt
#define STILL_OFF 8          // the furthest a picture of the world map can be off from the last view of it
#define SWING 40             // a shaking picture is back where it was within this many frames
#define MAP_MARKS 256        // places of the room's map that are compared to tell rooms apart
#define WIPE_LONG 45         // windows that stay longer than this aren't a wipe
#define OPENING 14           // frames the curtain takes
#define PLAIN_LONG 30        // after this many frames without surroundings, show the game bigger
#define SOFT_W 30            // the blurred copy of the screen used where there's no scenery
#define SOFT_H 20
#define MAX_SITES 40
#define PLACED 1024          // sprite positions remembered (a few frames' worth)
#define SPRITE_MARK 0xD5     // breakpoint number placed where the game checks a sprite's y
#define UNPACK_FRAMES 12      // an area's code is surely complete this long after it began to change
#define MAX_LOCALS 96         // places in one area's own code
#define LOCAL_FROM 0x8000    // where the game loads the code that belongs to an area
#define LOCAL_TO 0xFF00
#define TRACE 56             // instructions to look back from where a position is cut to size
#define MAP_TILES 256        // the most a room can be wide or high, in tiles
#define FLAKES 20            // so many equal see-through sprites are weather
#define COPIES 9
#define FAST 40              // how far the camera can go within a frame
#define REGS 44              // display registers 0x00-0x56
#define SOLID 0x8000         // marks a drawn pixel in the row buffers
#define MAX_COLUMNS (240 + 2 * WIDE_MAX_SIDE)
#define MAX_ROWS (160 + 2 * WIDE_MAX_TALL)
#define BATTLE_END 136       // battle messages and menus start on this line
#define FADE 28              // battle effects fade out over this many pixels past the screen

struct Layer {
	bool known;
	bool follows;       // moves exactly with the camera (light and cloud layers drift on their own)
	int x, y;           // room position of the screen's top left corner on this layer
	bool haze;          // not known, but it can repeat what's in video memory
	int offX, offY;     // where the layer's artwork starts in the room data
	int maskX, maskY;   // the artwork repeats every mask + 1 pixels
};

#define CHUNKS 128
#define CHUNK_CELLS 256
#define CLIMATES 4
#define FILLER 0x33C        // the first of four cells that fill the space beyond the world's edge
#define CLIMATE_COLORS 224
#define CLIMATE_FILES 5      // the colours and four pieces of 128 tiles

/** World map pieces (256x256 pixels) unpacked from the ROM, for the parts the console hasn't loaded. */
struct World {
	bool searched;
	uint32_t pointerAt;  // IWRAM address of the pointer to the game's map state
	uint32_t unpack;     // the game's own unpacking routine (ARM code in ROM)
	bool ready;          // this frame: the state below is valid
	uint32_t state, table;
	uint32_t id[CHUNKS];
	uint32_t used[CHUNKS];
	uint32_t cells[CHUNKS][CHUNK_CELLS];
	uint32_t clock;
	// The world's four climates (0 = temperate, 1 = polar, 2 = the outer seas, 3 = the far north), each with its own
	// colours and tiles. The game only has the one around the party at hand.
	uint32_t climateList;  // where the ROM lists their files, 0 = this game hasn't got them
	uint32_t climateFiles; // the ROM's list of all files
	uint32_t climateColors, climateTiles; // the routines that unpack them
	int climateStep;       // files unpacked so far
	uint16_t colors[CLIMATES][CLIMATE_COLORS];
	uint8_t tiles[CLIMATES][0x8000];
	struct mCore* helper; // a second, silent console that runs the unpacking routine
};

/** Where the game last put a sprite, before the console cut its position down to 8 bits. */
// Where the drawn artwork really stops: left, right, top, bottom. Learned while playing, kept for the room.
struct Edges {
	bool known[4];
	bool refuted[4]; // the screen went past it after all, so don't guess again
	int at[4]; // position on the unwrapped layer, just past the last artwork (or on the first)
};

struct Placed {
	int16_t x, y;
	uint32_t frame;
};

struct DuoWide {
	struct GBA* gba;
	struct GBAVideoRenderer* renderer;
	void (*draw)(struct GBAVideoRenderer*, int);
	int side, tall;
	int left, right, top, bottom; // the added columns and rows; uneven where the view stops at a room's edge
	int startX, startY;           // room position of the view's top left corner
	int ghostsUntil, ghostsFrom;  // lines of the real screen that show sprites from the other end
	int moved;                    // how far the camera went this frame
	bool skip;
	bool full;
	bool scanned;
	int siteCount;
	void (*breakpoint)(struct ARMCore*, int);
	struct Placed placed[PLACED];
	int objY[128];                // where each sprite really is, beyond the 8 bits the console keeps
	unsigned placedNext;
	int ripples;                  // layers that the game moves anew for every line, as bits
	int splits;                   // layers that jump elsewhere partway down the screen, as bits
	bool hurried;                 // the picture is more than a small step behind the game's records
	bool wildRipples;             // the first line still has what the last one was drawn with
	uint32_t weather;             // what every flake of falling snow looks like, 0 = there is none
	uint32_t weatherAt;           // when it was last seen
	struct World world;
	struct mCore* (*openHelper)(void*);
	void* openWith;
	// Room coordinates for each column of the row being drawn, when part of it lies past the room's edge
	bool remapped;
	int16_t rowX[MAX_COLUMNS], rowY[MAX_COLUMNS];
	uint8_t rowPast[MAX_COLUMNS]; // how far past the edge a reflected pixel is
	uint8_t bare[2][MAP_TILES]; // columns and rows of the room, in tiles, that hold nothing from end to end
	int sinceJump;              // frames since the picture went elsewhere, so that the view could as well
	bool shook;                 // a shake may have left the view a bit off
	int bareLooks;              // frames left in which to look for them
	int shown[4];               // how far the real screen has been: left, right, top, bottom
	struct Edges ownEdge[4];    // of backdrops that move on their own
	int roomKey[4];             // the limits these were learned with
	int lastCamX, lastCamY;
	bool flat[4];               // this side of the room mostly borders on nothing
	int flatX[4], flatY[4];     // a spot of that nothing
	int studied;                // frames spent in this room, up to the point where the sides are settled
	struct {
		uint32_t off;
		int kind;
		uint16_t skip;
		uint16_t compare;
		uint8_t regX, regY, back; // for effects: where the position is, and how far the sprite starts before it
	} sites[MAX_SITES];
	struct {
		uint32_t off;     // in EWRAM
		uint16_t op;      // the instruction that belongs there
		uint8_t cond;     // for checks: the condition of the branch that follows
		bool hides;       // that branch skips the sprite, rather than leading to it
		bool check, down; // a check, of y rather than x; otherwise the place where y is cut to 8 bits
		uint8_t regX;
		int off0;         // how much is added to the position for the check
		int limit;
	} locals[MAX_LOCALS];
	uint32_t code[(LOCAL_TO - LOCAL_FROM) / 4]; // the area's code at the last look
	uint32_t unpackedAt; // when the game was last seen writing over it
	bool unpacking;
	uint32_t splitAt;          // where in EWRAM the area keeps the line at which it switches a layer over, 0 = nowhere
	int localCount;
	int localScans, localWait; // searches left to do, and frames until the next
	int mode;         // decided at the top of each frame
	int shownMode;
	struct Layer layer[4];
	uint32_t structAt; // EWRAM offset of the game's layer records, 0 = unknown
	int structStride;
	bool structBackwards; // records run from background 3 to 1
	int rescanIn;
	uint32_t scanAt;      // where the search for them goes on next frame, 0 = from the start
	unsigned scanStep;
	uint32_t hintAt;      // where they were last time; the game keeps them in one place
	int hintStride;
	bool hintBackwards;
	bool bounded;
	int sentX, sentY; // where the game's record said the camera goes, a frame ago
	int strayed[4];   // frames in a row that each layer was away from the camera; stays at DRIFT_FOR
	int awayX[4], awayY[4]; // where each layer was from the camera a frame ago
	int stillFor;     // frames since the camera moved
	int withCamera[4]; // frames in a row that each layer was next to it
	// The room's limits, as opposed to those the game's camera has at the moment
	struct {
		bool known;
		int age;                     // frames since they were set for a new room
		int limits[4], game[4];      // min x, max x, min y, max y: ours, and the game's own last ones
		int restX, restY;            // where the camera was when a shake began
		int gone;                    // frames since it was last there
		int shaking;                 // frames for which the picture still has to move with the camera
		bool lifted;                 // the game has taken the limits off for a while
		uint16_t marks[MAP_MARKS];
	} own;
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
	const uint16_t* light;        // the line to take the first window from instead, or NULL
	int lightX;                   // the middle of the circle
	int lastLightX;               // the same in the frame before, 0 = there was none
	uint16_t lineRegs[LINES][REGS];
	int32_t lineAff[LINES][4][4];
	// Opening a menu on the world map makes the game store the screen over its map data and leave the map mode.
	// Meanwhile the last sound picture's surroundings stay up.
	uint8_t blocks[BLOCK_BYTES]; // the map's block table, to notice when it's borrowed
	bool haveBlocks;
	uint32_t strangeFrom, strangeLast; // frame numbers
	bool haveKept;
	int keptMode;
	int wipedFor;     // frames in a row with windows hiding part of a room
	int sinceScene;   // frames since a room, the world map or a battle was on screen
	int opening;      // frames left of the curtain that opens on the world map
	bool menu;        // the game shows a menu over the kept scenery
	int stillTries;   // to recognise the picture on layer 1 as the kept scenery, -1 = it is
	int stillX, stillY; // how far off it was taken
	int blackFor;
	int plainFor;     // frames in a row with nothing known around the screen
	uint32_t kept[MAX_COLUMNS * MAX_ROWS];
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

static inline int layerX(const struct Layer* l, int x) {
	return l->offX + ((l->x - l->offX + x) & l->maskX);
}

static inline int layerY(const struct Layer* l, int y) {
	return l->offY + ((l->y - l->offY + y) & l->maskY);
}

#define SCAN_WORK 6000 // tiles compared and places tried per frame while searching
static int s_scanWork;

/** How many of the on-screen tiles match the room data if the layer sits where l says. */
static int roomMatches(const DuoWide* w, int bg, const struct Layer* l, int step, int* total) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	uint32_t screen = ((cnt >> 8) & 31) * 0x800;
	int sx = (l->x & 0xFF) >> 3;
	int sy = (l->y & 0xFF) >> 3;
	int hits = 0;
	int n = 0;
	for (int y = 0; y < 20; y += step) {
		for (int x = 0; x < 30; x += step) {
			uint16_t shown = vr16(w, screen + (uint32_t) (((sy + y) & 31) * 32 + ((sx + x) & 31)) * 2);
			hits += shown == roomTile(w, layerX(l, x * 8) >> 3, layerY(l, y * 8) >> 3);
			n++;
		}
	}
	s_scanWork += n;
	*total = n;
	return hits;
}

static bool layerFits(const DuoWide* w, int bg, const struct Layer* l) {
	int n;
	int hits = roomMatches(w, bg, l, 2, &n);
	return hits * 100 >= n * 80;
}

/** Turns a packed size such as 0x3F80007F (y in the high half, shifted by 7) into pixel masks. */
static void readMasks(uint32_t packed, struct Layer* l) {
	uint32_t x = packed & 0xFFFF;
	uint32_t y = packed >> 23;
	l->maskX = 2047;
	l->maskY = 2047;
	if ((x == 0x7F || x == 0x3F || x == 0x1F || x == 0x0F) && (y == 0x7F || y == 0x3F || y == 0x1F || y == 0x0F)
			&& !(packed & 0x007F0000)) {
		l->maskX = (int) x * 16 + 15;
		l->maskY = (int) y * 16 + 15;
	}
}

static int apart(int x, int y, int otherX, int otherY) {
	int dx = abs(x - otherX);
	int dy = abs(y - otherY);
	return dx > dy ? dx : dy;
}

/** Reads the layer positions from the game's own records at off; false if they don't fit the screen. */
static bool readLayers(DuoWide* w, uint32_t off, int stride, bool backwards, bool checkTiles) {
	uint16_t dispcnt = io(w, 0);
	struct Layer found[4];
	int stepX[4], stepY[4];
	int wild = 0;  // layers whose first line isn't where they are
	int split = 0;
	int calm = 0;  // one that is
	memset(found, 0, sizeof(found));
	for (int bg = 1; bg < 4; bg++) {
		if (!(dispcnt & (0x100 << bg))) {
			continue;
		}
		uint32_t at = off + (uint32_t) (backwards ? 3 - bg : bg - 1) * stride;
		int x = (int32_t) ew32(w, at) >> 16;
		int y = (int32_t) ew32(w, at + 4) >> 16;
		// The game updates its records a moment before the screen: allow a small step between them.
		stepX[bg] = (int8_t) (x - io(w, 0x10 + bg * 4));
		stepY[bg] = (int8_t) (y - io(w, 0x12 + bg * 4));
		int step = apart(stepX[bg], stepY[bg], 0, 0);
		if (step > 8) {
			// Some places switch a layer over partway down, like the foam under the waterfalls, or move it anew on
			// every line. The first line still shows the lower part then, but the next one is right.
			const uint16_t* next = w->lineRegs[1];
			int nextX = (int8_t) (x - next[(0x10 + bg * 4) >> 1]);
			int nextY = (int8_t) (y - next[(0x12 + bg * 4) >> 1]);
			bool ripples = w->ripples >> bg & 1;
			uint32_t offX = ew32(w, at + 8);
			uint32_t offY = ew32(w, at + 12);
			if ((ripples || apart(nextX, nextY, 0, 0) <= 8) && !((offX | offY) & 0xFFFFFF) && !(offX >> 28)
					&& !(offY >> 28) && (unsigned) x < 4096 && (unsigned) y < 4096
					&& ew32(w, at + 16) - 1 < 0x40000 && ew32(w, at + 20) - 1 < 0x40000) { // its speed
				wild |= 1 << bg;
				split |= ripples ? 0 : 1 << bg;
				stepX[bg] = ripples && apart(nextX, nextY, 0, 0) > 8 ? 0 : nextX;
				stepY[bg] = ripples && apart(nextX, nextY, 0, 0) > 8 ? 0 : nextY;
			} else if (w->structAt != off || !checkTiles || step > FAST) {
				return false;
			} else {
				w->hurried = true; // e.g. when the camera follows a fall; the tiles will tell
			}
		}
		struct Layer* l = &found[bg];
		l->known = true;
		l->x = x;
		l->y = y;
		l->offX = (int32_t) ew32(w, at + 8) >> 16;
		l->offY = (int32_t) ew32(w, at + 12) >> 16;
		readMasks(ew32(w, at + 0x28), l);
		if (!(wild >> bg & 1)) {
			calm = !calm || !(w->ripples >> bg & 1) ? bg : calm;
		}
	}
	bool any = false;
	for (int bg = 1; bg < 4; bg++) {
		struct Layer* l = &found[bg];
		if (!l->known) {
			continue;
		}
		const struct Layer* c = &found[calm];
		if ((wild >> bg & 1) && calm && l->x - l->offX == c->x - c->offX && l->y - l->offY == c->y - c->offY) {
			stepX[bg] = stepX[calm]; // both move with the room
			stepY[bg] = stepY[calm];
		}
	}
	for (int bg = 1; bg < 4; bg++) {
		struct Layer* l = &found[bg];
		if (!l->known) {
			continue;
		}
		l->x -= stepX[bg];
		l->y -= stepY[bg];
		if (checkTiles && !layerFits(w, bg, l)) {
			// Other layouts: no offset, one big map.
			l->offX = 0;
			l->offY = 0;
			l->maskX = 2047;
			l->maskY = 2047;
			if (!layerFits(w, bg, l)) {
				// Haze that drifted off the room's map needn't take the room along with it.
				if (w->structAt != off || w->strayed[bg] < DRIFT_FOR) {
					return false;
				}
				l->known = false;
				l->haze = true;
				continue;
			}
		}
		any = true;
	}
	if (!any) {
		return false;
	}
	w->wildRipples = wild != 0;
	w->splits = split;
	memcpy(w->layer, found, sizeof(found));
	return true;
}

/**
 * Finds the layers that move with the camera, and where the screen really is: the game's own record may already
 * say where it goes next. Scenery is always exactly at the one or the other. Haze and clouds that drift on their
 * own may start out there too, but must not take the view along with them.
 */
static void followCamera(DuoWide* w, int camX, int camY) {
	int off[4];
	int best = 0;
	int near = w->hurried ? FAST : 8;
	for (int bg = 3; bg > 0; bg--) {
		struct Layer* l = &w->layer[bg];
		int x = l->x - l->offX;
		int y = l->y - l->offY;
		l->follows = l->known && abs(x - camX) <= near && abs(y - camY) <= near;
		int now = abs(x - camX) + abs(y - camY);
		int before = abs(x - w->sentX) + abs(y - w->sentY);
		off[bg] = (now < before ? now : before) * 2;
		// Layers of scenery agree with each other.
		bool agrees = false;
		for (int other = 1; other < 4; other++) {
			const struct Layer* o = &w->layer[other];
			agrees |= other != bg && o->known && o->x - o->offX == x && o->y - o->offY == y;
		}
		off[bg] += !agrees;
		bool drifts = w->strayed[bg] >= DRIFT_FOR;
		if (l->follows && (!best || drifts < (w->strayed[best] >= DRIFT_FOR)
				|| (drifts == (w->strayed[best] >= DRIFT_FOR) && off[bg] <= off[best]))) {
			best = bg;
		}
	}
	w->sentX = camX;
	w->sentY = camY;
	if (!best) {
		return;
	}
	w->bounded = true;
	int wasX = w->camX;
	int wasY = w->camY;
	w->camX = w->layer[best].x - w->layer[best].offX;
	w->camY = w->layer[best].y - w->layer[best].offY;
	// Water may trail behind the camera or run ahead of it a little, more so when that hurries.
	bool calm = off[best] < 2 && apart(w->camX, w->camY, wasX, wasY) <= 2;
	w->stillFor = w->camX == wasX && w->camY == wasY ? w->stillFor + 1 : 0;
	for (int bg = 1; bg < 4; bg++) {
		struct Layer* l = &w->layer[bg];
		int x = l->x - l->offX;
		int y = l->y - l->offY;
		bool moves = x - w->camX != w->awayX[bg] || y - w->camY != w->awayY[bg];
		w->awayX[bg] = x - w->camX;
		w->awayY[bg] = y - w->camY;
		int away = apart(x, y, w->camX, w->camY);
		int behind = apart(x, y, wasX, wasY);
		int ahead = apart(x, y, camX, camY);
		away = behind < away ? behind : away;
		away = ahead < away ? ahead : away;
		w->withCamera[bg] = away > SWAY / 2 ? 0 : w->withCamera[bg] + 1;
		if (w->withCamera[bg] > SWAY_HOLD) {
			w->strayed[bg] = 0; // scenery again, in another room
		} else if (away > SWAY / 2 && moves && w->stillFor > 4) {
			w->strayed[bg] = DRIFT_FOR; // no need to wait: water doesn't go this far on its own
		} else if (w->strayed[bg] < DRIFT_FOR && calm) {
			w->strayed[bg] = away > SWAY ? w->strayed[bg] + 1 : 0;
		}
		l->follows = l->follows && (w->strayed[bg] < DRIFT_FOR || bg == best);
	}
}

/** True if the map in memory is still that of the room our limits belong to; remembers it otherwise. */
static bool sameMap(DuoWide* w) {
	int changed = 0;
	for (int i = 0; i < MAP_MARKS; i++) {
		int at = (i * 8161 + 37) & 0x3FFF; // spread over the 128x128 blocks
		uint16_t mark = ew32(w, ROOM_MAP + (uint32_t) at * 4) & 0xFFF;
		changed += mark != w->own.marks[i];
		w->own.marks[i] = mark;
	}
	return changed <= 3; // doors open, stones move
}

static bool holds(const int outer[4], const int inner[4]) {
	return outer[0] <= inner[0] && outer[1] >= inner[1] && outer[2] <= inner[2] && outer[3] >= inner[3];
}

/**
 * Keeps to the limits of the room itself. While the ground shakes (Tremor, Pound), the game takes those of its
 * camera off or lets it stray past them a little, and the room next door would come into view.
 */
static void settleLimits(DuoWide* w) {
	int game[4] = {w->minX, w->maxX, w->minY, w->maxY};
	bool same = sameMap(w);
	if (!same) {
		w->own.age = 0;
		w->localScans = 3;
		w->localWait = 1;
	}
	bool changed = memcmp(game, w->own.game, sizeof(game)) != 0;
	bool jumped = abs(w->camX - w->lastCamX) > 24 || abs(w->camY - w->lastCamY) > 24;
	memcpy(w->own.game, game, sizeof(game));
	if (!w->own.known || w->own.age < ROOM_HOLD) {
		w->own.known = true;
		w->own.lifted = false;
		w->own.shaking = 0;
		w->own.age++;
		memcpy(w->own.limits, game, sizeof(game));
		return;
	}
	if (changed) {
		w->own.lifted = false;
		if (game[0] == 0 && game[2] == 0 && holds(game, w->own.limits)) {
			w->own.lifted = memcmp(game, w->own.limits, sizeof(game)) != 0;
			w->own.restX = w->camX;
			w->own.restY = w->camY;
			w->own.gone = 0;
		} else if (jumped || !holds(w->own.limits, game)) {
			memcpy(w->own.limits, game, sizeof(game));
		}
		// Otherwise the game only keeps its own camera to a part of the same place for a while, e.g. at the edge of a
		// village. The rest was in view a moment ago, so it can stay there.
	} else if (jumped && !w->own.lifted && !w->own.shaking) {
		memcpy(w->own.limits, game, sizeof(game));
	}
	if (w->own.lifted) {
		w->own.shaking = SHAKE_HOLD;
		int off = apart(w->camX, w->camY, w->own.restX, w->own.restY);
		w->own.gone = off <= 2 ? 0 : w->own.gone + 1;
		if (off > SHAKE || (off > 8 && w->own.gone > SWING)) {
			// Not a shake: the camera really goes somewhere else.
			memcpy(w->own.limits, game, sizeof(game));
			w->own.lifted = false;
			w->own.shaking = 0;
		}
	} else if (w->camX < game[0] || w->camX > game[1] - 240 || w->camY < game[2] || w->camY > game[3] - LINES) {
		w->own.shaking = SHAKE_HOLD;
	} else if (w->own.shaking) {
		w->own.shaking--;
	}
	w->minX = w->own.limits[0];
	w->maxX = w->own.limits[1];
	w->minY = w->own.limits[2];
	w->maxY = w->own.limits[3];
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
				|| v[0] < v[2] - (SHAKE << 16) || v[0] > v[4] - ((240 - SHAKE) << 16)
				|| v[1] < v[3] - (SHAKE << 16) || v[1] > v[5] - ((LINES - SHAKE) << 16)) {
			continue;
		}
		w->camX = v[0] >> 16;
		w->minX = v[2] >> 16;
		w->maxX = v[4] >> 16;
		w->camY = v[1] >> 16;
		w->minY = v[3] >> 16;
		w->maxY = v[5] >> 16;
		followCamera(w, v[0] >> 16, v[1] >> 16);
		if (w->bounded) {
			settleLimits(w);
		}
		return;
	}
}

static bool tryLayers(DuoWide* w, uint32_t off, int stride, bool backwards) {
	s_scanWork++;
	if (!readLayers(w, off, stride, backwards, false) || !readLayers(w, off, stride, backwards, true)) {
		return false;
	}
	w->structAt = off;
	w->structStride = stride;
	w->structBackwards = backwards;
	readBounds(w);
	if (!w->bounded) {
		w->structAt = 0;
		return false;
	}
	w->hintAt = off;
	w->hintStride = stride;
	w->hintBackwards = backwards;
	return true;
}

/** Searches the game's memory for the layer records, a little per frame so the game never stalls. */
static bool scanForLayers(DuoWide* w) {
	static const int strides[] = {0x38, 0x30, 0x34, 0x3C, 0x2C, 0x28};
	if (!(io(w, 0) & 0x0E00)) {
		return false;
	}
	if (w->hintAt && tryLayers(w, w->hintAt, w->hintStride, w->hintBackwards)) {
		w->scanAt = 0;
		return true;
	}
	if (w->rescanIn > 0) {
		w->rescanIn--;
		return false;
	}
	if (!w->scanAt) {
		w->scanAt = 0x28000;
		w->scanStep = 0;
	}
	s_scanWork = 0;
	for (; w->scanStep < sizeof(strides) / sizeof(*strides); w->scanStep++, w->scanAt = 0x28000) {
		for (; w->scanAt + 0x100 < EWRAM_SIZE; w->scanAt += 4) {
			if (s_scanWork > SCAN_WORK) {
				return false; // more next frame
			}
			for (int back = 1; back >= 0; back--) {
				if (tryLayers(w, w->scanAt, strides[w->scanStep], back)) {
					w->scanAt = 0;
					return true;
				}
			}
		}
	}
	w->scanAt = 0;
	w->rescanIn = 20;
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
		struct Layer best = {0};
		int bestHits = -1;
		int ties = 0;
		int n = 1;
		for (int k = 0; k < 64; k++) {
			struct Layer at = {true, false, (k & 7) * 256 + (io(w, 0x10 + bg * 4) & 0xFF),
				(k >> 3) * 256 + (io(w, 0x12 + bg * 4) & 0xFF), 0, 0, 2047, 2047};
			int hits = roomMatches(w, bg, &at, 2, &n);
			if (hits > bestHits) {
				bestHits = hits;
				best = at;
				ties = 1;
			} else if (hits == bestHits) {
				ties++;
			}
		}
		if (bestHits * 100 < n * 85) {
			return false;
		}
		if (ties == 1) {
			*l = best;
			sure = true;
		} else {
			l->known = false; // e.g. an empty layer: nothing to show at the sides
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
	if (scanForLayers(w)) {
		return true;
	}
	return !w->structAt && matchByTiles(w);
}

// ---------------------------------------------------------------- the world map beyond what's loaded

static uint16_t rom16(const struct GBA* gba, uint32_t off) {
	const uint8_t* p = (const uint8_t*) gba->memory.rom + off;
	return p[0] | (p[1] << 8);
}

static uint32_t rom32(const struct GBA* gba, uint32_t off) {
	return rom16(gba, off) | ((uint32_t) rom16(gba, off + 2) << 16);
}

static uint32_t callTarget(const struct GBA* gba, uint32_t off) {
	uint32_t a = rom16(gba, off);
	uint32_t b = rom16(gba, off + 2);
	if ((a >> 11) != 0x1E || (b >> 11) != 0x1F) {
		return 0;
	}
	int32_t jump = (int32_t) (((a & 0x7FF) << 12) | ((b & 0x7FF) << 1));
	if (jump & (1 << 22)) {
		jump -= 1 << 23;
	}
	return off + 4 + jump;
}

/** The routine that one of the ROM's unpackers copies to fast memory, or 0. */
static uint32_t copiedRoutine(const struct GBA* gba, uint32_t unpacker) {
	if (!unpacker || unpacker + 0x4C > 0x100000 || (rom16(gba, unpacker + 0x22) >> 11) != 9) {
		return 0;
	}
	uint32_t routine = rom32(gba, ((unpacker + 0x22 + 4) & ~3u) + (rom16(gba, unpacker + 0x22) & 0xFF) * 4);
	return routine >> 24 == 8 && !(routine & 3) ? routine : 0;
}

/** Finds where the game loads the climate of a spot: it divides a number of the map cell by ten and picks from a list. */
static void findClimates(DuoWide* w) {
	static const uint16_t code[] = {
		0x682B, 0x210A, 0x009B, 0x0E98, 0, 0, 0x2303, 0x2803, 0xD009, 0x2803, 0xDC03, 0x2302, 0x2802, 0xD004, 0xE002,
		0x2301, 0x2804, 0xD000, 0x2300, 0x00DE, 0x18F6, 0, 0x00B6, 0x18F6,
	};
	const unsigned count = sizeof(code) / sizeof(*code);
	struct World* m = &w->world;
	const struct GBA* gba = w->gba;
	for (uint32_t off = 0; off < 0xFFF00; off += 2) {
		unsigned i = 0;
		while (i < count && (!code[i] || rom16(gba, off + i * 2) == code[i])) {
			i++;
		}
		if (i < count) {
			continue;
		}
		uint32_t file = callTarget(gba, off + 0x44);
		if (!file || file > 0xFFF00 || rom16(gba, off + 0x2A) >> 8 != 0x4B || rom16(gba, file) >> 8 != 0x4B) {
			return;
		}
		uint32_t list = rom32(gba, ((off + 0x2A + 4) & ~3u) + (rom16(gba, off + 0x2A) & 0xFF) * 4);
		m->climateFiles = rom32(gba, ((file + 4) & ~3u) + (rom16(gba, file) & 0xFF) * 4);
		m->climateColors = copiedRoutine(gba, callTarget(gba, off + 0x4A));
		m->climateTiles = copiedRoutine(gba, callTarget(gba, off + 0x76));
		if (m->climateColors && m->climateTiles && list >> 24 == 8 && m->climateFiles >> 25 == 4
				&& (list & 0x1FFFFFF) + 0x100 < gba->memory.romSize) {
			m->climateList = list;
		}
		return;
	}
}

/**
 * The console holds a 512x512 piece of the world map, four 256x256 chunks. Finds the game's chunk loader in
 * the ROM, which tells where the list of chunks is and which routine unpacks one.
 */
static void findWorldLoader(DuoWide* w) {
	static const uint16_t start[] = {
		0xB5E0, 0x465F, 0x4656, 0x464D, 0xB4E0, 0x4647, 0xB480, 0x1C1D, 0x23C0, 0x049B, 0x4690, 0x6A1A, 0x468A,
		0x218A, 0x0049, 0x1853, 0x681B,
	};
	struct World* m = &w->world;
	const struct GBA* gba = w->gba;
	m->searched = true;
	if (!gba->memory.rom || gba->memory.romSize < 0x100000) {
		return;
	}
	for (uint32_t off = 0; off < 0xFFF00; off += 2) {
		unsigned i = 0;
		while (i < sizeof(start) / sizeof(*start) && (i == 11 ? (rom16(gba, off + 22) & 0xF83F) == 0x681A
				: rom16(gba, off + i * 2) == start[i])) {
			i++;
		}
		if (i < sizeof(start) / sizeof(*start)) {
			continue;
		}
		uint32_t unpack = callTarget(gba, off + 0x76);
		if (!unpack || unpack + 0x4C > 0x100000 || (rom16(gba, unpack + 0x22) >> 11) != 9) {
			return;
		}
		// The unpacker copies an ARM routine to fast memory and calls it: take the routine itself.
		uint32_t literal = ((unpack + 0x22 + 4) & ~3u) + (rom16(gba, unpack + 0x22) & 0xFF) * 4;
		uint32_t routine = rom32(gba, literal);
		if (routine >> 24 != 8 || (routine & 3)) {
			return;
		}
		m->pointerAt = 0x03000000 + ((rom16(gba, off + 22) >> 6) & 31) * 4;
		m->unpack = routine;
		findClimates(w);
		return;
	}
}

static bool readState(const DuoWide* w, uint32_t addr, uint32_t* out) {
	const uint8_t* p;
	if (addr >> 24 == 3 && (addr & 0xFFFFFF) < 0x7FF0) {
		p = (const uint8_t*) w->gba->memory.iwram + (addr & 0x7FFF);
	} else if (addr >> 24 == 2 && (addr & 0xFFFFFF) < 0x3FFF0) {
		p = (const uint8_t*) w->gba->memory.wram + (addr & 0x3FFFF);
	} else {
		return false;
	}
	*out = p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t) p[3] << 24);
	return true;
}

static int stateHalf(const DuoWide* w, uint32_t addr) {
	uint32_t v = 0;
	if (!readState(w, addr & ~3u, &v)) {
		return -1;
	}
	return (int) ((addr & 2 ? v >> 16 : v) & 0xFFFF);
}

/** The chunk number at a place on the 32x32 chunk world. */
static int chunkAt(const DuoWide* w, int cx, int cy) {
	return stateHalf(w, w->world.state + 0x148 + (uint32_t) ((cy & 31) * 32 + (cx & 31)) * 2);
}

/** Checks, once a frame, that the game's map state really describes what's on screen. */
static void readWorld(DuoWide* w, const int32_t aff[4]) {
	struct World* m = &w->world;
	m->ready = false;
	if (!m->searched) {
		findWorldLoader(w);
	}
	uint32_t table = 0;
	if (!m->unpack || !readState(w, m->pointerAt, &m->state) || !readState(w, m->state + 0x114, &table)
			|| table >> 25 != 4) {
		return;
	}
	int cx = ((aff[0] + (int16_t) aff[2] * 120) >> 16) & 31;
	int cy = (aff[1] >> 16) & 31;
	int slot = stateHalf(w, m->state + 0x948 + (uint32_t) ((cy & 1) * 2 + (cx & 1)) * 2);
	if (slot != chunkAt(w, cx, cy)) {
		return;
	}
	if (table != m->table) {
		m->table = table;
		memset(m->used, 0, sizeof(m->used));
	}
	m->ready = true;
}

/** Runs one of the game's unpacking routines on the helper console. */
static bool unpackWith(DuoWide* w, uint32_t routine, uint32_t source, void* out, size_t size) {
	struct World* m = &w->world;
	if (!m->helper) {
		m->helper = w->openHelper ? w->openHelper(w->openWith) : NULL;
		if (!m->helper) {
			m->unpack = 0; // don't try again
			return false;
		}
	}
	struct GBA* gba = m->helper->board;
	struct ARMCore* cpu = gba->cpu;
	const uint32_t stop = 0x03007F00;
	m->helper->reset(m->helper);
	memset((uint8_t*) gba->memory.wram, 0, 0x3000);
	((uint32_t*) gba->memory.iwram)[(stop & 0x7FFF) >> 2] = 0xEAFFFFFE; // wait here when done
	cpu->cpsr.i = 1;
	cpu->gprs[0] = source;
	cpu->gprs[1] = 0x02000000;
	cpu->gprs[ARM_SP] = 0x03007E00;
	cpu->gprs[ARM_LR] = stop;
	cpu->gprs[ARM_PC] = routine;
	ARMWritePC(cpu);
	for (int i = 0; i < 1500000; i++) {
		if (cpu->gprs[ARM_PC] == stop + 4 && cpu->executionMode == MODE_ARM) {
			memcpy(out, gba->memory.wram, size);
			return true;
		}
		ARMRun(cpu);
	}
	return false;
}

static bool unpackChunk(DuoWide* w, uint32_t source, uint32_t* cells) {
	return unpackWith(w, w->world.unpack, source, cells, CHUNK_CELLS * sizeof(uint32_t));
}

/** Unpacks one more file of the climates, so that no frame takes long. True when there's nothing left to do. */
static bool climatesReady(DuoWide* w) {
	struct World* m = &w->world;
	if (!m->climateList || m->climateStep == CLIMATES * CLIMATE_FILES) {
		return true;
	}
	int climate = m->climateStep / CLIMATE_FILES;
	int part = m->climateStep % CLIMATE_FILES;
	// Each has a list of nine files: the colours, one for other uses, then the tiles.
	uint32_t number = rom32(w->gba, (m->climateList & 0x1FFFFFF) + (uint32_t) (climate * 9 + (part ? part + 2 : 0)) * 4);
	uint32_t entry = (m->climateFiles & 0x1FFFFFF) + number * 4;
	uint32_t source = number < 0x4000 && entry + 4 <= w->gba->memory.romSize ? rom32(w->gba, entry) : 0;
	bool done = source >> 25 == 4 && (part
			? unpackWith(w, m->climateTiles, source, m->tiles[climate] + (part - 1) * 0x2000, 0x2000)
			: unpackWith(w, m->climateColors, source, m->colors[climate], sizeof(m->colors[climate])));
	if (!done) {
		m->climateList = 0; // then the colours on the screen have to do
		return true;
	}
	return ++m->climateStep == CLIMATES * CLIMATE_FILES;
}

/** Which climate a cell of the ground has, y cells from the top of the map. */
static int climateOf(uint32_t cell, int y) {
	int zone = (int) (cell >> 24 & 63) / 10;
	if (!(cell >> 24 & 63) && (y < 124 || y >= 350)) {
		return 1; // the far north and south have spots without one
	}
	return zone == 4 ? 1 : (zone == 2 || zone == 3 ? zone : 0);
}

/** The 16x16 cells of one world chunk, unpacked if needed. NULL if it can't be had. */
static const uint32_t* worldChunk(DuoWide* w, int layer, int cx, int cy) {
	struct World* m = &w->world;
	int number = chunkAt(w, cx, cy);
	if (number < 0 || layer < 0 || layer > 1) {
		return NULL;
	}
	uint32_t id = (uint32_t) number + (uint32_t) layer * 0x400;
	int oldest = 0;
	for (int i = 0; i < CHUNKS; i++) {
		if (m->used[i] && m->id[i] == id) {
			m->used[i] = ++m->clock;
			return m->cells[i];
		}
		if (m->used[i] < m->used[oldest]) {
			oldest = i;
		}
	}
	uint32_t entry = (m->table & 0x1FFFFFF) + id * 4;
	if (entry + 4 > w->gba->memory.romSize) {
		return NULL;
	}
	uint32_t offset = rom32(w->gba, entry);
	if (!offset) {
		memset(m->cells[oldest], 0, sizeof(m->cells[oldest]));
	} else if (!unpackChunk(w, m->table + offset, m->cells[oldest])) {
		return NULL;
	}
	m->id[oldest] = id;
	m->used[oldest] = ++m->clock;
	return m->cells[oldest];
}

// ---------------------------------------------------------------- one line of one layer

struct ObjPixel {
	uint16_t color;
	uint8_t prio;
	bool set;
	bool semi;
	bool flake; // part of falling snow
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

/** What a layer's tile at (px, py) looks like: 0 = scenery, 1 = one dark colour or almost black, 2 = nothing. */
static int tileKind(const DuoWide* w, int bg, int px, int py) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	uint16_t entry = roomTile(w, px >> 3, py >> 3);
	uint32_t bytes = cnt & 0x80 ? 64 : 32;
	uint32_t at = ((cnt >> 2) & 3) * 0x4000 + (entry & 0x3FF) * bytes;
	if (at + bytes > 0x10000) {
		return 2;
	}
	const uint8_t* tile = (const uint8_t*) w->gba->video.vram + at;
	uint8_t first = tile[0];
	bool same = (cnt & 0x80) || (first >> 4) == (first & 15);
	for (uint32_t i = 1; i < bytes && same; i++) {
		same = tile[i] == first;
	}
	if (same) {
		if (!first) {
			return 2;
		}
		uint16_t c = w->gba->video.palette[cnt & 0x80 ? first : (first & 15) + (entry >> 12) * 16];
		return (c & 31) <= 12 && ((c >> 5) & 31) <= 8 && ((c >> 10) & 31) <= 12 ? 1 : 0;
	}
	for (uint32_t i = 0; i < bytes * (cnt & 0x80 ? 1 : 2); i++) {
		int idx = cnt & 0x80 ? tile[i] : (tile[i >> 1] >> ((i & 1) * 4)) & 15;
		if (idx) {
			uint16_t c = w->gba->video.palette[cnt & 0x80 ? idx : idx + (entry >> 12) * 16];
			if ((c & 31) > 2 || ((c >> 5) & 31) > 2 || ((c >> 10) & 31) > 2) {
				return 0;
			}
		}
	}
	return 1;
}

/** True if there's no scenery to see at this spot of the room: the frontmost layer with anything on it counts. */
static bool plainAt(const DuoWide* w, int x, int y) {
	uint16_t dispcnt = io(w, 0);
	for (int prio = 0; prio < 4; prio++) {
		for (int bg = 1; bg < 4; bg++) {
			const struct Layer* l = &w->layer[bg];
			if (!(dispcnt & (0x100 << bg)) || !l->follows || (io(w, 0x08 + bg * 2) & 3) != prio) {
				continue;
			}
			int kind = tileKind(w, bg, layerX(l, x - w->camX), layerY(l, y - w->camY));
			if (kind != 2) {
				return kind == 1;
			}
		}
	}
	uint16_t back = w->gba->video.palette[0];
	return (back & 31) <= 12 && ((back >> 5) & 31) <= 8 && ((back >> 10) & 31) <= 12;
}

/** True for the room's first block where that's a mark for "nothing here", like a dot in every tile. */
static bool unused(const DuoWide* w, int bg, int px, int py) {
	if (ew32(w, ROOM_MAP + (uint32_t) (((py >> 4) & 127) * 128 + ((px >> 4) & 127)) * 4) & 0xFFF) {
		return false;
	}
	uint16_t entry = ew16(w, ROOM_BLOCKS);
	for (int i = 1; i < 4; i++) {
		if (ew16(w, ROOM_BLOCKS + i * 2) != entry) {
			return false;
		}
	}
	uint16_t cnt = io(w, 0x08 + bg * 2);
	int black = 0;
	for (int i = 0; i < 64; i++) {
		uint16_t c = tilePixel(w, cnt, entry, i & 7, i >> 3);
		black += !(c & SOLID) || ((c & 31) <= 2 && ((c >> 5) & 31) <= 2 && ((c >> 10) & 31) <= 2);
	}
	return black >= 44;
}

/** Percentage of a layer's tiles along one screen column (or row) that hold nothing. */
static int emptyShare(const DuoWide* w, int bg, bool column, int at, bool marksOnly) {
	const struct Layer* l = &w->layer[bg];
	int empty = 0;
	int n = column ? LINES / 8 : 240 / 8;
	for (int i = 0; i < n; i++) {
		int along = i * 8 + 4;
		int px = layerX(l, column ? at : along);
		int py = layerY(l, column ? along : at);
		empty += (!marksOnly && tileKind(w, bg, px, py) == 2) || unused(w, bg, px, py);
	}
	return empty * 100 / n;
}

/** A backdrop that goes along with the room, but a bit of its own way too, like the sea around a ship. */
static bool drifts(const struct Layer* l) {
	return l->follows && ((l->offX & 15) || (l->offY & 15));
}

/** Looks past each side of the screen for the place where a layer's artwork suddenly stops. */
static void learnEdges(const DuoWide* w, int bg, int x, int y, bool marksOnly, struct Edges* e) {
	const int most[4] = {-w->left, 240 + w->right, -w->top, LINES + w->bottom};
	for (int k = 0; k < 4; k++) {
		bool column = k < 2;
		int here = column ? x : y;
		int size = column ? 240 : LINES;
		int dir = k & 1 ? 1 : -1;
		if (e->known[k]) {
			// Seen on the real screen after all, so it wasn't the end.
			if (dir < 0 ? here < e->at[k] : here + size > e->at[k]) {
				e->known[k] = false;
				e->refuted[k] = true;
			}
			continue;
		}
		if (e->refuted[k]) {
			continue;
		}
		// Tile borders in screen positions, going outwards from the last whole tile inside.
		int border = dir < 0 ? -(here & 7) : size + ((8 - ((here + size) & 7)) & 7);
		int inside = emptyShare(w, bg, column, dir < 0 ? border + 12 : border - 12, marksOnly);
		for (; dir < 0 ? border > most[k] : border < most[k]; border += dir * 8) {
			int next = emptyShare(w, bg, column, dir < 0 ? border - 4 : border + 4, marksOnly);
			if ((inside <= 40 && next >= 95) || (inside <= 5 && next >= 60)) {
				e->known[k] = true;
				e->at[k] = here + border;
				break;
			}
			inside = next;
		}
	}
}

/** Works out, for the room on screen, how its sides should be carried on. */
/**
 * True if the room's first block is a pattern that stands for "nothing here", rather than a plain colour: the same tile
 * four times, with more than one colour in it. The game never lets the camera see those.
 */
static bool hasFiller(const DuoWide* w) {
	uint16_t entry = ew16(w, ROOM_BLOCKS);
	for (int i = 1; i < 4; i++) {
		if (ew16(w, ROOM_BLOCKS + i * 2) != entry) {
			return false;
		}
	}
	uint16_t cnt = io(w, 0x0E);
	uint16_t first = tilePixel(w, cnt, entry, 0, 0);
	for (int i = 1; i < 64; i++) {
		if (tilePixel(w, cnt, entry, i & 7, i >> 3) != first) {
			return true;
		}
	}
	return false;
}

/** True if nothing is drawn on this tile of the room, by any layer that moves along with it. */
static bool bareAt(const DuoWide* w, int x, int y, bool filler) {
	uint16_t dispcnt = io(w, 0);
	for (int bg = 1; bg < 4; bg++) {
		const struct Layer* l = &w->layer[bg];
		// A pattern that repeats without end isn't scenery, even while it happens to be in step with the room.
		if ((dispcnt & (0x100 << bg)) && l->known && l->follows && l->maskX > 511 && l->maskY > 511) {
			int px = layerX(l, x - w->camX);
			int py = layerY(l, y - w->camY);
			uint32_t block = ew32(w, ROOM_MAP + (uint32_t) (((py >> 4) & 127) * 128 + ((px >> 4) & 127)) * 4) & 0xFFF;
			if ((block || !filler) && tileKind(w, bg, px, py) != 2) {
				return false;
			}
		}
	}
	return true;
}

/** Finds the columns and rows of the room, within the game's limits, that are empty from one end to the other. */
static void findBare(DuoWide* w) {
	int x0 = w->minX >> 3;
	int x1 = (w->maxX + 7) >> 3;
	int y0 = w->minY >> 3;
	int y1 = (w->maxY + 7) >> 3;
	if (x0 < 0 || y0 < 0 || x1 > MAP_TILES || y1 > MAP_TILES || w->minX & 7 || w->minY & 7) {
		return;
	}
	bool filler = hasFiller(w);
	memset(w->bare, 0, sizeof(w->bare));
	memset(w->bare[0] + x0, 1, (size_t) (x1 - x0));
	for (int y = y0; y < y1; y++) {
		w->bare[1][y] = 1;
		for (int x = x0; x < x1; x++) {
			if ((w->bare[0][x] || w->bare[1][y]) && !bareAt(w, x * 8 + 4, y * 8 + 4, filler)) {
				w->bare[0][x] = 0;
				w->bare[1][y] = 0;
			}
		}
	}
}

/** Moves the room's limits to where its artwork stops, if that's a clean cut: what follows may be another room. */
static void stopAtBare(DuoWide* w) {
	const int now[4] = {w->camX, w->camX + 240, w->camY, w->camY + LINES};
	int* limit[4] = {&w->minX, &w->maxX, &w->minY, &w->maxY};
	// A sky or sea that repeats without end fills whatever the room leaves open.
	bool sky[2] = {false, false};
	uint16_t dispcnt = io(w, 0);
	for (int bg = 1; bg < 4; bg++) {
		const struct Layer* l = &w->layer[bg];
		if ((dispcnt & (0x100 << bg)) && l->known) {
			sky[0] |= l->maskX <= 511;
			sky[1] |= l->maskY <= 511;
		}
	}
	for (int k = 0; k < 4; k++) {
		const uint8_t* bare = w->bare[k >> 1];
		int end = *limit[k];
		if (sky[k >> 1]) {
			// Then only stop where another room follows.
			int t = k & 1 ? (end + 7) >> 3 : (end >> 3) - 1;
			for (; k & 1 ? t > 0 && bare[t - 1] : t + 1 < MAP_TILES && bare[t + 1]; t += k & 1 ? -1 : 1) {
				end = k & 1 ? (t - 1) * 8 : (t + 2) * 8;
			}
		}
		if (k & 1) {
			w->shown[k] = now[k] > w->shown[k] ? now[k] : w->shown[k];
			int in = (w->shown[k] - 1) >> 3;
			if (in >= 0 && in < MAP_TILES - 1 && w->shown[k] < end && bare[in] && ((in + 1) * 8 >= end || bare[in + 1])) {
				*limit[k] = w->shown[k]; // the real screen is among them already: go along with it exactly
				continue;
			}
			for (int t = (w->shown[k] + 7) >> 3; t * 8 < end && t < MAP_TILES; t++) {
				if (bare[t] && ((t + 1) * 8 >= end || bare[t + 1])) {
					*limit[k] = t * 8;
					break;
				}
			}
		} else {
			w->shown[k] = now[k] < w->shown[k] ? now[k] : w->shown[k];
			int in = w->shown[k] >> 3;
			if (in >= 0 && in < MAP_TILES && w->shown[k] > end && bare[in] && (in * 8 <= end || bare[in - 1])) {
				*limit[k] = w->shown[k];
				continue;
			}
			for (int t = (w->shown[k] >> 3) - 1; t * 8 >= end && t >= 0; t--) {
				if (bare[t] && (t * 8 <= end || bare[t - 1])) {
					*limit[k] = (t + 1) * 8;
					break;
				}
			}
		}
	}
}

static void studyRoom(DuoWide* w) {
	int key[4] = {w->minX, w->maxX, w->minY, w->maxY};
	if (memcmp(key, w->roomKey, sizeof(key)) || abs(w->camX - w->lastCamX) > 24 || abs(w->camY - w->lastCamY) > 24) {
		memcpy(w->roomKey, key, sizeof(key));
		w->bareLooks = 2;
		w->shown[0] = w->camX;
		w->shown[1] = w->camX + 240;
		w->shown[2] = w->camY;
		w->shown[3] = w->camY + LINES;
		memset(w->ownEdge, 0, sizeof(w->ownEdge));
		memset(w->strayed, 0, sizeof(w->strayed));
		w->studied = 0;
	}
	bool jumped = abs(w->camX - w->lastCamX) > 24 || abs(w->camY - w->lastCamY) > 24;
	w->sinceJump = jumped || w->blackFor || w->own.age < ROOM_HOLD ? 0 : w->sinceJump + 1;
	int movedX = abs(w->camX - w->lastCamX);
	int movedY = abs(w->camY - w->lastCamY);
	w->moved = movedX > movedY ? movedX : movedY;
	w->lastCamX = w->camX;
	w->lastCamY = w->camY;
	uint16_t dispcnt = io(w, 0);
	bool ground = false;
	for (int bg = 1; bg < 4 && !w->own.shaking; bg++) { // what a shake uncovers says nothing about the room
		const struct Layer* l = &w->layer[bg];
		if (!(dispcnt & (0x100 << bg)) || !l->known) {
			continue;
		}
		if (l->follows) {
			ground = true;
			if (drifts(l)) {
				learnEdges(w, bg, l->x, l->y, true, &w->ownEdge[bg]);
			}
		} else {
			learnEdges(w, bg, l->x - l->offX, l->y - l->offY, false, &w->ownEdge[bg]);
		}
	}
	if (ground && w->bareLooks) {
		// The map is complete before it can be seen. Later on the game may move parts of it, like the big lifts.
		findBare(w);
		w->bareLooks -= !w->blackFor;
	} else if (!ground && !w->own.shaking) {
		memset(w->bare, 0, sizeof(w->bare));
	}
	stopAtBare(w);
	// The room may still be loading or fading in: look again often at first. Later on, keep to it, as
	// Psynergy effects tint the whole room.
	if (w->studied > 180 || w->studied++ % 4) {
		return;
	}
	int closed = 0;
	int spare = -1;
	for (int k = 0; k < 4; k++) {
		int from = k < 2 ? w->minY : w->minX;
		int to = k < 2 ? w->maxY : w->maxX;
		int fixed = k == 0 ? w->minX : (k == 1 ? w->maxX - 1 : (k == 2 ? w->minY : w->maxY - 1));
		int n = 0;
		int plain = 0;
		int run = 0;
		int longest = 0;
		for (int i = from + 4; i < to; i += 8) {
			int px = k < 2 ? fixed : i;
			int py = k < 2 ? i : fixed;
			n++;
			run = plainAt(w, px, py) ? run + 1 : 0;
			plain += run > 0;
			if (run > longest) {
				longest = run; // well inside a stretch of nothing is the safest place to copy
				w->flatX[k] = k < 2 ? fixed : i - (run / 2) * 8;
				w->flatY[k] = k < 2 ? i - (run / 2) * 8 : fixed;
			}
		}
		w->flat[k] = plain && plain * 100 >= n * 40;
		if (plain * 100 >= n * 90) {
			closed++;
			spare = k;
		}
	}
	if (closed >= 2) {
		// Surrounded by darkness, like a cave or a house: no reflections anywhere.
		for (int k = 0; k < 4; k++) {
			if (!w->flat[k]) {
				w->flat[k] = true;
				w->flatX[k] = w->flatX[spare];
				w->flatY[k] = w->flatY[spare];
			}
		}
	}
}

static void aimSprites(DuoWide* w);
static void watchLocals(DuoWide* w, bool newRoom);

static void setMargins(DuoWide* w, int left, int top) {
	if (left == w->left && top == w->top && w->right == 2 * w->side - left && w->bottom == 2 * w->tall - top) {
		return;
	}
	w->left = left;
	w->right = 2 * w->side - left;
	w->top = top;
	w->bottom = 2 * w->tall - top;
	aimSprites(w);
}

static int within(int v, int min, int max) {
	return v < min ? min : (v > max ? max : v);
}

/** Where the view should start so it stays within the room, along one direction. */
static int viewStart(int cam, int screen, int margin, int min, int max) {
	int size = screen + 2 * margin;
	int start = max - min <= size ? (min + max - size) / 2 // everything fits: stand still
			: within(cam - margin, min, max - size);
	return within(start, cam - 2 * margin, cam); // the game's own screen always stays in view
}

/** Stops the view at the room's edges; the party walks on towards the side of the picture. */
static void aimView(DuoWide* w) {
	bool steady = w->sinceJump > 24;
	if (w->own.shaking && steady) {
		w->shook = true;
		// Everything shakes, so the added parts have to as well.
		w->startX = w->camX - w->left;
		w->startY = w->camY - w->top;
		return;
	}
	int x = viewStart(w->camX, 240, w->side, w->minX, w->maxX);
	int y = viewStart(w->camY, LINES, w->tall, w->minY, w->maxY);
	if (steady) {
		// Limits can change along the way. Only make up for it while the picture moves anyway, a bit at a time.
		int step = w->moved + (w->shook ? 3 : (w->moved + 1) / 2);
		w->shook = w->shook && (abs(x - w->startX) > step || abs(y - w->startY) > step);
		x = within(within(x, w->startX - step, w->startX + step), w->camX - 2 * w->side, w->camX);
		y = within(within(y, w->startY - step, w->startY + step), w->camY - 2 * w->tall, w->camY);
	}
	w->startX = x;
	w->startY = y;
	setMargins(w, w->camX - x, w->camY - y);
}

static int reflectInto(int at, int min, int max) {
	int size = max - min;
	int d = at - min;
	d = ((d % (2 * size)) + 2 * size) % (2 * size);
	return min + (d < size ? d : 2 * size - 1 - d);
}

/**
 * Past a room's own edge, memory holds other rooms. Carry this one on instead: a side that borders on
 * darkness goes on dark, and scenery is reflected, which keeps trees, cliffs and water whole.
 */
static void mapPastEdges(DuoWide* w, int y, int from, int to) {
	int ry = w->camY + y;
	bool rowOut = ry < w->minY || ry >= w->maxY;
	w->remapped = w->mode == 1 && w->bounded && !w->full
			&& (rowOut || w->camX + from < w->minX || w->camX + to > w->maxX);
	if (!w->remapped) {
		return;
	}
	int rowSide = !rowOut ? -1 : (ry < w->minY ? 2 : 3);
	int flipY = reflectInto(ry, w->minY, w->maxY);
	for (int x = from; x < to; x++) {
		int rx = w->camX + x;
		int side = rx < w->minX ? 0 : (rx >= w->maxX ? 1 : -1);
		int pastX = rx < w->minX ? w->minX - rx : (rx >= w->maxX ? rx - w->maxX + 1 : 0);
		int pastY = ry < w->minY ? w->minY - ry : (ry >= w->maxY ? ry - w->maxY + 1 : 0);
		int past = pastX > pastY ? pastX : pastY;
		w->rowPast[x - from] = (uint8_t) (past > 255 ? 255 : past);
		int k = side >= 0 && w->flat[side] ? side : (rowSide >= 0 && w->flat[rowSide] ? rowSide : -1);
		if (k >= 0) {
			w->rowX[x - from] = (int16_t) (w->flatX[k] - w->camX);
			w->rowY[x - from] = (int16_t) (w->flatY[k] - w->camY);
			w->rowPast[x - from] = 0;
		} else {
			w->rowX[x - from] = (int16_t) (reflectInto(rx, w->minX, w->maxX) - w->camX);
			w->rowY[x - from] = (int16_t) (flipY - w->camY);
		}
	}
}

/** Position on a backdrop that moves on its own, turned back at the end of its artwork. */
static int withinOwn(const struct Edges* e, int first, int at) {
	if (e->known[first] && at < e->at[first]) {
		return 2 * e->at[first] - 1 - at;
	}
	if (e->known[first + 1] && at >= e->at[first + 1]) {
		return 2 * e->at[first + 1] - 1 - at;
	}
	return at;
}

static const uint16_t* settingsFor(const DuoWide* w, int y);

/** Text layer pixels for columns from..to of line y, into line[0...]. */
static void textLine(const DuoWide* w, int bg, int y, int from, int to, uint16_t* line) {
	const struct Layer* l = &w->layer[bg];
	uint16_t cnt = io(w, 0x08 + bg * 2);
	int sx = io(w, 0x10 + bg * 4) & 0x1FF;
	int sy = io(w, 0x12 + bg * 4) & 0x1FF;
	bool room = w->mode == 1 && bg != 0 && !(l->haze && !l->known);
	if ((bg == 0 && (y < 0 || y > 159)) || (room && !l->known)) {
		memset(line, 0, (size_t) (to - from) * sizeof(*line));
		return;
	}
	int waveX = 0;
	int waveY = 0;
	if (room && w->ripples >> bg & 1) {
		// Beyond the real screen's lines, the waves run back again.
		int line = y < 0 ? -y : (y >= LINES ? 2 * LINES - 1 - y : y);
		const uint16_t* regs = w->lineRegs[!line && w->wildRipples ? 1 : line];
		waveX = ((regs[(0x10 + bg * 4) >> 1] - l->x + 256) & 511) - 256;
		waveY = ((regs[(0x12 + bg * 4) >> 1] - l->y + 256) & 511) - 256;
		int most = l->follows ? 8 : 96;
		if (abs(waveX) > most || abs(waveY) > most) {
			waveX = 0;
			waveY = 0;
		}
	}
	bool loose = false; // this line of the layer shows its tilemap as it is, joined up with itself
	if (room && w->splits >> bg & 1) {
		const uint16_t* regs = settingsFor(w, y);
		waveX = (regs[(0x10 + bg * 4) >> 1] - l->x) & 255;
		waveY = (int8_t) (regs[(0x12 + bg * 4) >> 1] - l->y);
		loose = waveX > 8 && waveX < 248;
		if (!loose) {
			waveX = (int8_t) waveX;
		}
	}
	int lastTile = INT32_MIN;
	int lastRow = INT32_MIN;
	uint16_t entry = 0;
	bool remap = room && w->remapped && l->follows;
	const struct Edges* own = room && w->bounded && (!l->follows || drifts(l)) && !w->full ? &w->ownEdge[bg] : NULL;
	int ownX = l->x - (l->follows ? 0 : l->offX);
	int ownY = l->y - (l->follows ? 0 : l->offY);
	for (int x = from; x < to; x++) {
		uint16_t* out = &line[x - from];
		if (bg == 0 && (x < 0 || x > 239)) {
			*out = 0; // menus and text boxes belong to the original screen
			continue;
		}
		int px, py;
		if (room) {
			int sideways = remap ? w->rowX[x - from] : x;
			int down = remap ? w->rowY[x - from] : y;
			if (own) {
				sideways = withinOwn(own, 0, ownX + sideways) - ownX;
				down = withinOwn(own, 2, ownY + down) - ownY;
			}
			px = layerX(l, loose ? ((x + waveX + (l->x & 7)) & 255) - (l->x & 7) : sideways + waveX);
			py = layerY(l, down + waveY);
			if ((px >> 3) != lastTile || (py >> 3) != lastRow) {
				lastTile = px >> 3;
				lastRow = py >> 3;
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

/** One world map pixel at absolute map position (px, py), from the game's own map or an unpacked piece. */
static uint16_t worldPixel(DuoWide* w, uint16_t cnt, int px, int py, const uint32_t** cells, int* piece) {
	int cx = (px >> 8) & 31;
	int cy = (py >> 8) & 31;
	int layer = (((cnt >> 8) & 31) - 8) >> 1;
	int want = layer << 10 | cy << 5 | cx;
	if (want != *piece) {
		*piece = want;
		*cells = worldChunk(w, layer, cx, cy);
	}
	if (!*cells) {
		return affinePixel(w, cnt, px, py);
	}
	uint32_t cell = (*cells)[((py >> 4) & 15) * 16 + ((px >> 4) & 15)] & 0xFFFF;
	uint32_t tile = ((const uint8_t*) w->gba->memory.wram)[(ROOM_MAP + cell * 4 + ((py >> 3) & 1) * 2 + ((px >> 3) & 1)) & 0x3FFFF];
	uint32_t base = ((cnt >> 2) & 3) * 0x4000;
	int idx = vr8(w, (base + tile * 64 + (py & 7) * 8 + (px & 7)) & 0xFFFF);
	return idx ? w->gba->video.palette[idx] | SOLID : 0;
}

static void affineLine(DuoWide* w, int bg, const int32_t a[4], int from, int to, uint16_t* line) {
	uint16_t cnt = io(w, 0x08 + bg * 2);
	bool reflect = w->mode == 3 && !w->wraps[bg];
	if (w->mode == 2 && w->world.ready) {
		const uint32_t* cells = NULL;
		int piece = -1;
		for (int x = from; x < to; x++) {
			line[x - from] = worldPixel(w, cnt, (a[0] + (int16_t) a[2] * x) >> 8, (a[1] + (int16_t) a[3] * x) >> 8,
					&cells, &piece);
		}
		return;
	}
	for (int x = from; x < to; x++) {
		int at = reflect ? mirrored(x) : x;
		line[x - from] = affinePixel(w, cnt, (a[0] + (int16_t) a[2] * at) >> 8, (a[1] + (int16_t) a[3] * at) >> 8);
	}
}

/** The last position the game gave a sprite now at x (9 bits) and y (8 bits), or NULL. */
static const struct Placed* placedAt(const DuoWide* w, int x, int y) {
	uint32_t now = w->gba->video.frameCounter;
	for (unsigned i = 1; i <= PLACED; i++) {
		const struct Placed* p = &w->placed[(w->placedNext - i) & (PLACED - 1)];
		if (now - p->frame > 4) {
			return NULL;
		}
		if ((p->x & 0x1FF) == x && (p->y & 0xFF) == y) {
			return p;
		}
	}
	return NULL;
}

/** True if a sprite that looks like it's near the bottom was meant to be just past the top. */
static bool placedAbove(const DuoWide* w, int x, int y) {
	const struct Placed* p = placedAt(w, x, y);
	return p && p->y < 0;
}

/** Snow is a crowd of small see-through sprites that all look the same. */
static void findWeather(DuoWide* w) {
	const uint16_t* oam = w->gba->video.oam.raw;
	uint32_t looks[128];
	int n = 0;
	for (int i = 0; i < 128; i++) {
		uint16_t a = oam[i * 4];
		uint16_t b = oam[i * 4 + 1];
		if ((a & 0x0F00) == 0x0400) {
			looks[n++] = (uint32_t) (b >> 14) << 24 | (uint32_t) (a >> 8) << 16 | oam[i * 4 + 2];
		}
	}
	for (int i = 0; i + FLAKES <= n; i++) {
		int equal = 0;
		for (int k = i; k < n; k++) {
			equal += looks[k] == looks[i];
		}
		if (equal >= FLAKES) {
			w->weather = looks[i];
			w->weatherAt = w->gba->video.frameCounter;
			return;
		}
	}
	if (w->gba->video.frameCounter - w->weatherAt > 60) {
		w->weather = 0;
	}
}

/**
 * A sprite far above or below the real screen comes around on its other end, as the console sees only 8 bits
 * of y. Finds the lines where that can happen, so they can be drawn here instead.
 */
static void findGhosts(DuoWide* w) {
	static const uint8_t H[3][4] = {{8, 16, 32, 64}, {8, 8, 16, 32}, {16, 32, 32, 64}};
	const uint16_t* oam = w->gba->video.oam.raw;
	w->ghostsUntil = 0;
	w->ghostsFrom = LINES;
	findWeather(w);
	for (int i = 0; i < 128; i++) {
		uint16_t a = oam[i * 4];
		uint16_t b = oam[i * 4 + 1];
		int oy = a & 0xFF;
		w->objY[i] = oy;
		if ((a & 0x300) == 0x200 || a >> 14 == 3) {
			continue;
		}
		const struct Placed* p = placedAt(w, b & 0x1FF, oy);
		// Anything else keeps the game's own limits, which end at line 192.
		oy = p ? p->y : (oy >= 192 ? oy - 256 : oy);
		w->objY[i] = oy;
		int h = H[a >> 14][b >> 14] << ((a & 0x300) == 0x300 ? 1 : 0);
		if (oy < -96 && oy + 256 < w->ghostsFrom) {
			w->ghostsFrom = oy + 256;
		} else if (oy + h > 256 && oy + h - 256 > w->ghostsUntil) {
			w->ghostsUntil = oy + h - 256;
		}
	}
}

/** Fills in the sprite pixels for the columns from..to (exclusive) of line y. */
/** True for one of the many equal sprites that make up falling snow. */
static inline bool isWeather(const DuoWide* w, uint16_t a, uint16_t b, uint16_t c) {
	return (a >> 8) == (w->weather >> 16 & 0xFF) && (b >> 14) == w->weather >> 24 && c == (w->weather & 0xFFFF);
}

static void objLine(const DuoWide* w, int y, int from, int to, struct ObjPixel* line) {
	static const uint8_t W[3][4] = {{8, 16, 32, 64}, {16, 32, 32, 64}, {8, 8, 16, 32}};
	static const uint8_t H[3][4] = {{8, 16, 32, 64}, {8, 8, 16, 32}, {16, 32, 32, 64}};
	// Weather only fills the real screen: the same flakes again around it, the sides staggered so it doesn't show.
	static const int16_t shiftX[COPIES] = {0, 0, 0, -200, -200, -200, 200, 200, 200};
	static const int16_t shiftY[COPIES] = {0, -150, 150, -90, 60, 210, -210, -60, 90};
	uint16_t dispcnt = io(w, 0);
	const uint16_t* oam = w->gba->video.oam.raw;
	bool linear = dispcnt & 0x40;
	bool bitmap = (dispcnt & 7) >= 3;
	int copies = w->weather && w->mode == 1 ? COPIES : 1;
	for (int n = 0; n < 128 * copies; n++) {
		int i = n / copies;
		int copy = n % copies;
		uint16_t a = oam[i * 4];
		uint16_t b = oam[i * 4 + 1];
		uint16_t c = oam[i * 4 + 2];
		if (a == 0xC0 && b == 0xC0 && c == 0xC0) {
			continue; // unused entry, parked just below the real screen
		}
		bool weather = copies > 1 && isWeather(w, a, b, c);
		if (copy && !weather) {
			n += copies - 1 - copy;
			continue;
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
		int ox = b & 0x1FF;
		if (w->mode == 1 || w->mode == 2) {
			oy = w->objY[i];
		} else if (oy >= 160 + w->bottom || (oy > 128 && placedAbove(w, ox, oy))) {
			oy -= 256;
		}
		if (ox >= 240 + w->right) {
			ox -= 512;
		}
		if (copy) {
			ox += shiftX[copy];
			oy += shiftY[copy];
		}
		int row = y - oy;
		if (row < 0 || row >= bh) {
			continue;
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
				// On the console, a see-through pixel lifts the sprite under it to its own priority. The game counts
				// on that: an empty sprite over a torch brings the flame out in front of the doorway behind it.
				if (o->set) {
					o->prio = (uint8_t) prio;
					o->semi = kind == 1;
				}
				continue;
			}
			o->set = true;
			o->prio = (uint8_t) prio;
			o->semi = kind == 1;
			o->flake = weather;
			o->color = w->gba->video.palette[256 + idx];
		}
	}
}

static bool insideWindow(uint16_t range, int v, int limit) {
	int start = range >> 8;
	int end = range & 0xFF;
	if (start == end || (start >= limit && end >= limit)) {
		return false;
	}
	if (end > limit) {
		end = limit;
	}
	if (start > end) {
		return v >= start || v < end;
	}
	return v >= start && v < end;
}

/**
 * True for a circle of light around someone (Reveal), which belongs where it is. The game closes the lines above
 * and below the circle at its middle, while a wipe always closes at the side of the screen.
 */
static bool spotlight(const DuoWide* w, int* middle) {
	for (int y = 0; y < LINES; y++) {
		uint16_t range = w->lineRegs[y][0x40 >> 1];
		int start = range >> 8;
		if ((w->lineRegs[y][0] & 0x2000) && start == (range & 0xFF) && start > 0 && start < 240) {
			*middle = start;
			return true;
		}
	}
	return false;
}

/** How far the circle reaches from its middle on line y of the real screen, 0 = not at all. */
static int lightReach(const DuoWide* w, int y, int middle) {
	uint16_t range = w->lineRegs[y][0x40 >> 1];
	int left = middle - (range >> 8);
	int right = (range & 0xFF) - middle;
	return left > right ? left : right;
}

/** The line of the real screen where the circle is as wide as it should be on row y, just above or below it. */
static int lightLine(const DuoWide* w, int y, int middle) {
	int edge = y < 0 ? 0 : LINES - 1;
	int step = y < 0 ? -1 : 1;
	int reach = lightReach(w, edge, middle);
	if (reach <= 0) {
		return edge; // it ends before the edge
	}
	// The circle is as wide again at its other end: from there on, follow it outwards.
	int other = LINES - 1 - edge;
	while (other != edge && lightReach(w, other, middle) < reach) {
		other += step;
	}
	int line = other - (y - edge);
	return line < 0 ? 0 : (line >= LINES ? LINES - 1 : line);
}

/** Which layers may show at (x, y). Beyond the real screen the nearest real column decides. */
static int windowMask(const DuoWide* w, int x, int y) {
	uint16_t dispcnt = io(w, 0);
	if (!(dispcnt & 0xE000)) {
		return 0x3F;
	}
	int nearest = x < 0 ? 0 : (x > 239 ? 239 : x);
	for (int n = 0; n < 2; n++) {
		uint16_t range = n == 0 && w->light ? w->light[0x40 >> 1] : io(w, 0x40 + n * 2);
		int across = nearest;
		if (n == 0 && w->light && x != nearest) {
			across = 2 * w->lightX - x; // the circle reaches as far here as it does on its other side
			across = across < 0 ? 0 : (across > 239 ? 239 : across);
		}
		if ((dispcnt & (0x2000 << n)) && insideWindow(range, nearest, 240) && insideWindow(range, across, 240)
				&& insideWindow(io(w, 0x44 + n * 2), y, 228)) {
			return (io(w, 0x48) >> (n * 8)) & 0x3F;
		}
	}
	return io(w, 0x4A) & 0x3F;
}

/** Blends like the emulator's own renderer: full 8-bit colours, cut to whole steps per channel. */
static uint32_t mix(uint32_t a, uint32_t b, int ea, int eb) {
	return mColorMix5Bit(ea, a & 0xFFFFFF, eb, b & 0xFFFFFF);
}

static uint32_t brighten(uint32_t c, int y) {
	uint32_t out = 0;
	for (uint32_t m = 0xFF; m != 0xFF000000; m <<= 8) {
		uint32_t a = c & m;
		out |= (a + (uint32_t) (((uint64_t) (m - a) * y) / 16)) & m;
	}
	return out;
}

static uint32_t darken(uint32_t c, int y) {
	uint32_t out = 0;
	for (uint32_t m = 0xFF; m != 0xFF000000; m <<= 8) {
		uint32_t a = c & m;
		out |= (a - (a * y) / 16) & m;
	}
	return out;
}

static bool pastRoom(const DuoWide* w, int x, int y) {
	if (w->mode == 1 && !w->bounded) {
		return false;
	}
	if (w->mode != 1 || !w->bounded || w->full) {
		return false;
	}
	return w->camX + x < w->minX || w->camX + x >= w->maxX || w->camY + y < w->minY || w->camY + y >= w->maxY;
}

/** Puts the layers of one pixel together the way the console does. */
static uint32_t compose(const DuoWide* w, const uint16_t rows[4][MAX_COLUMNS], const int* order, const int* prios,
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
	uint32_t c = mColorFrom555(color[0] & 0x7FFF);
	uint32_t under = mColorFrom555(color[1] & 0x7FFF);
	if (semi && second) {
		return mix(c, under, eva, evb);
	}
	if ((mask & 0x20) && first) {
		if (effect == 1 && second) {
			return mix(c, under, eva, evb);
		}
		if (effect == 2) {
			return brighten(c, evy);
		}
		if (effect == 3) {
			return darken(c, evy);
		}
	}
	return c;
}

/**
 * Draws columns from..to of row y (which may be above or below the real screen). In battle, rows above the
 * scenery's top edge pass the reflected line in `scenery`, while sprites and menus stay on row y.
 */
static void drawRow(DuoWide* w, int y, int scenery, int from, int to, const int32_t aff[4][4], int window) {
	uint32_t* out = &w->out[(y + w->top) * (240 + 2 * w->side) + w->left];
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
	mapPastEdges(w, y, from, to);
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
		if (pastRoom(w, x, y) && !(objs[i].flake && w->remapped && !w->rowPast[i])) {
			objs[i].set = false; // but snow falls beside the room as well
		}
		uint32_t c = compose(w, rows, order, prios, count, &objs[i], i, mask, 0);
		if (loose && !w->full) {
			int past = x < 0 ? -x : (x > 239 ? x - 239 : 0);
			past = past > above / 2 ? past : above / 2;
			if (past > 0) {
				int keep = past >= FADE ? 0 : 16 - past * 16 / FADE;
				c = mix(c, compose(w, rows, order, prios, count, &objs[i], i, mask, loose), keep, 16 - keep);
			}
		}
		if (w->remapped && w->rowPast[i]) {
			// A map smaller than the picture: let the reflection sink into the dark, so it can't be mistaken for
			// a place to go.
			uint32_t keep = w->rowPast[i] < 48 ? 144 - w->rowPast[i] * 3 : 0;
			c = ((((c & 0xFF00FF) * keep) >> 8) & 0xFF00FF) | ((((c & 0xFF00) * keep) >> 8) & 0xFF00);
		}
		out[x] = (c & 0xFFFFFF) | 0xFF000000;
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

/** Sees which layers get a new position on every line, by a copy that the game set up to run at each line's end. */
static void findRipples(DuoWide* w) {
	const uint16_t* regs = w->gba->memory.io;
	w->ripples = 0;
	w->splits = 0;
	w->hurried = false;
	w->wildRipples = false;
	for (int i = 0; i < 4; i++) {
		const uint16_t* dma = &regs[(0xB0 + i * 12) >> 1];
		uint16_t how = dma[5];
		if ((how & 0xB200) != 0xA200) {
			continue;
		}
		int from = dma[2];
		int until = from + dma[4] * (how & 0x400 ? 4 : 2);
		for (int bg = 1; bg < 4; bg++) {
			if (from < 0x14 + bg * 4 && until > 0x10 + bg * 4) {
				w->ripples |= 1 << bg;
			}
		}
	}
}

/** Decides what kind of picture this frame is. Called on its first line. */
static void startFrame(DuoWide* w) {
	uint16_t dispcnt = io(w, 0);
	w->mode = 0;
	watchLocals(w, false);
	findRipples(w);
	if (!(dispcnt & 0x80)) {
		if ((dispcnt & 7) == 0 && findRoom(w)) {
			w->mode = 1;
			if (w->menu && w->haveKept) {
				// The kept scenery was drawn from where the view is now.
			} else if (w->bounded) {
				studyRoom(w);
				aimView(w);
			} else {
				setMargins(w, w->side, w->tall);
			}
		} else if ((dispcnt & 7) == 2) {
			w->mode = 2;
			readWorld(w, w->lineAff[0][3]);
		} else if ((dispcnt & 7) == 1) {
			w->mode = 3;
		}
	}
	if (w->mode != 1 && (w->mode || !w->haveKept || w->keptMode != 1 || w->plainFor > 1)) {
		setMargins(w, w->side, w->tall);
	}
	if (w->mode == 1 || w->mode == 2) {
		findGhosts(w);
	} else {
		w->ghostsUntil = 0;
		w->ghostsFrom = LINES;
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
	memset(&w->out[(y + w->top) * width], 0, (size_t) width * sizeof(uint32_t));
}

/** Darkens the reflected scenery towards the top, so it reads as a backdrop. The status box stays bright. */
static void dimReflection(DuoWide* w, int y, int up) {
	int width = 240 + 2 * w->side;
	uint32_t* row = &w->out[(y + w->top) * width];
	uint16_t box[240] = {0};
	if (y >= 0) {
		w->regs = w->lineRegs[y];
		textLine(w, 0, y, 0, 240, box);
	}
	int keep = 256 - up * 3;
	for (int i = 0; i < width; i++) {
		int x = i - w->left;
		if (x >= 0 && x < 240 && (box[x] & SOLID)) {
			continue;
		}
		uint32_t c = row[i];
		row[i] = 0xFF000000 | ((((c & 0xFF00FF) * keep) >> 8) & 0xFF00FF) | ((((c & 0xFF00) * keep) >> 8) & 0xFF00);
	}
}

/** True while the opening or closing shutter of a battle covers line y (the status box sits further right). */
static bool shut(const DuoWide* w, int y) {
	const uint32_t* row = &w->out[(y + w->top) * (240 + 2 * w->side) + w->left];
	for (int x = 0; x < 72; x++) {
		if (row[x < 32 ? x : x + 68] & 0xFFFFFF) {
			return false;
		}
	}
	return true;
}

/** Everything above and below the real screen, once all of its lines are known. */
static void finishFrame(DuoWide* w) {
	int from = -w->left;
	int to = 240 + w->right;
	if (w->mode != 3) {
		int middle = 0;
		bool lit = w->mode == 1 && spotlight(w, &middle);
		w->lastLightX = lit ? middle : 0;
		for (int y = -w->top; y < 160 + w->bottom; y++) {
			if (y == 0) {
				y = 160;
			}
			if (y >= 160 + w->bottom) {
				break;
			}
			if (!w->mode) {
				blackRow(w, y);
				continue;
			}
			int32_t aff[4][4] = {{0}};
			w->regs = settingsFor(w, y);
			if (w->mode == 2) {
				mapLine(w, y, 2, aff[2]);
				mapLine(w, y, 3, aff[3]);
			}
			w->lightX = middle;
			w->light = lit ? w->lineRegs[lightLine(w, y, middle)] : NULL;
			drawRow(w, y, y, from, to, (const int32_t (*)[4]) aff, -1);
		}
		w->light = NULL;
		return;
	}
	// Battle: the scenery sits in a window, with black above it. Extend it to the top of the picture and
	// leave the message area at the bottom black.
	for (int y = 160; y < 160 + w->bottom; y++) {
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
		for (int y = -w->top; y < 0; y++) {
			blackRow(w, y); // the scene is opening or closing
		}
		return;
	}
	if (top > 24) {
		for (int y = -w->top; y < 0; y++) {
			blackRow(w, y);
		}
		return;
	}
	if (shut(w, top + 8)) {
		for (int y = -w->top; y < 0; y++) {
			blackRow(w, y); // still opening
		}
		return;
	}
	for (int y = -w->top; y < top; y++) {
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

/** False while the game has other things in the place of its world map data. */
static bool worldSound(DuoWide* w) {
	const uint8_t* now = (const uint8_t*) w->gba->memory.wram + ROOM_MAP;
	uint32_t frame = (uint32_t) w->gba->video.frameCounter;
	if (w->haveBlocks && memcmp(w->blocks, now, BLOCK_BYTES)) {
		if (!w->strangeFrom || frame - w->strangeLast > 20) {
			w->strangeFrom = frame;
		}
		w->strangeLast = frame;
		if (frame - w->strangeFrom < 40) {
			return false;
		}
		w->haveBlocks = false; // it stays like this, so it's simply another map
	}
	w->strangeFrom = 0;
	if (!w->haveBlocks) {
		memcpy(w->blocks, now, BLOCK_BYTES);
		w->haveBlocks = true;
	}
	return !w->world.unpack || w->world.ready;
}

/** How much of the screen is what the map's data at hand say should be there, in percent. */
static int worldAgrees(DuoWide* w) {
	int right = 0;
	int count = 0;
	uint16_t line[240];
	for (int y = 6; y < LINES; y += 12) {
		w->regs = w->lineRegs[y];
		const int32_t* a = w->lineAff[y][3];
		affineLine(w, 3, a, 0, 240, line);
		uint16_t cnt = io(w, 0x0E);
		for (int x = 0; x < 240; x += 6) {
			right += line[x] == affinePixel(w, cnt, (a[0] + (int16_t) a[2] * x) >> 8, (a[1] + (int16_t) a[3] * x) >> 8);
			count++;
		}
	}
	return right * 100 / count;
}

/** True if the kept scenery isn't what's on the screen now. */
static bool keptElsewhere(const DuoWide* w) {
	int width = 240 + 2 * w->side;
	int same = 0;
	for (int y = 6; y < LINES; y += 12) {
		const uint32_t* now = &w->out[(y + w->top) * width + w->left];
		const uint32_t* was = &w->kept[(y + w->top) * width + w->left];
		for (int x = 0; x < 240; x += 6) {
			same += !((now[x] ^ was[x]) & 0xF0F0F0);
		}
	}
	return !w->haveKept || w->keptMode != 2 || same < 13 * 40 / 2;
}

/** What the game does to the kept scenery while it shows a still picture of it. */
struct Still {
	bool on;
	int x, y;          // how far it's shaken
	int effect;        // as in the blend register: 1 = mixed with a veil, 2 = brightened, 3 = darkened
	int amount, under; // under: how much of the picture is left below the veil
	uint32_t veil;
};

/** How much of layer 1 is the kept picture, in percent, if that was taken so far off. */
static int stillMatch(DuoWide* w, int x, int y, int offX, int offY) {
	int width = 240 + 2 * w->side;
	uint16_t line[240];
	int same = 0;
	int count = 0;
	for (int row = STILL_OFF + 4; row < LINES - STILL_OFF; row += 8) {
		if (row + y < 0 || row + y >= LINES) {
			continue;
		}
		textLine(w, 1, row, 0, 240, line); // colours from the palette, without any effect on top
		const uint32_t* was = &w->kept[(row + y + offY + w->top) * width + w->left];
		for (int col = SHAKE + STILL_OFF; col < 240 - SHAKE - STILL_OFF; col += 5) {
			uint32_t is = line[col];
			uint32_t old = was[col + x + offX];
			same += (is & SOLID) && abs((int) (is & 31) - (int) ((old >> 3) & 31)) < 3
					&& abs((int) (is >> 5 & 31) - (int) ((old >> 11) & 31)) < 3
					&& abs((int) (is >> 10 & 31) - (int) ((old >> 19) & 31)) < 3;
			count++;
		}
	}
	return count ? same * 100 / count : 0;
}

/**
 * For scenes on the world map, the game takes a picture of the screen, shows that on layer 1 instead of the map, and
 * shakes, dims or lights up that. It's only as big as the screen, so whatever happens to it has to be done around it.
 */
static struct Still findStill(DuoWide* w) {
	struct Still s = {0};
	const uint16_t* regs = w->lineRegs[LINES - 1];
	uint16_t cnt = regs[0x0A >> 1];
	if ((regs[0] & 0x287) != 0x200 || !(cnt & 0x80) || cnt >> 14 || !w->haveKept || w->keptMode != 2) {
		return s;
	}
	w->regs = regs;
	int x = regs[0x14 >> 1] & 0xFF;
	int y = regs[0x16 >> 1] & 0xFF;
	x = x > 127 ? x - 256 : x;
	y = y > 127 ? y - 256 : y;
	if (abs(x) > SHAKE || abs(y) > SHAKE) {
		return s;
	}
	if (w->stillTries >= 0) {
		if (w->stillTries++ > 20) {
			return s; // it's something else
		}
		// Is it really what was there? The map may have been shaking when the picture was taken.
		int best = 0;
		for (int far = 0; far <= STILL_OFF && best < 90; far++) {
			for (int dy = -far; dy <= far; dy++) {
				for (int dx = -far; dx <= far; dx++) {
					if (abs(dx) != far && abs(dy) != far) {
						continue;
					}
					int now = stillMatch(w, x, y, dx, dy);
					if (now > best) {
						best = now;
						w->stillX = dx;
						w->stillY = dy;
					}
				}
			}
		}
		if (best < 55) {
			return s;
		}
		w->stillTries = -1;
	}
	s.on = true;
	s.x = x;
	s.y = y;
	uint16_t blend = regs[0x50 >> 1];
	int effect = (blend >> 6) & 3;
	if (effect > 1 && (blend & 2)) {
		s.effect = effect;
		s.amount = regs[0x54 >> 1] & 31;
	} else if (effect == 1 && (blend & 1) && (blend & 0x200)) {
		// The layer in front, over everything: in the corners it has the colour that belongs outside too.
		uint16_t corners[4];
		textLine(w, 0, 0, 0, 1, &corners[0]);
		textLine(w, 0, 0, 239, 240, &corners[1]);
		textLine(w, 0, LINES - 1, 0, 1, &corners[2]);
		textLine(w, 0, LINES - 1, 239, 240, &corners[3]);
		if ((corners[0] & SOLID) && corners[0] == corners[1] && corners[0] == corners[2] && corners[0] == corners[3]) {
			s.effect = 1;
			s.amount = regs[0x52 >> 1] & 31;
			s.under = regs[0x52 >> 1] >> 8 & 31;
			s.under = s.under > 16 ? 16 : s.under;
			s.veil = mColorFrom555(corners[0] & 0x7FFF);
		}
	}
	s.amount = s.amount > 16 ? 16 : s.amount;
	return s;
}

static uint32_t stillPixel(const DuoWide* w, const struct Still* s, int x, int y) {
	x = within(x + s->x + w->stillX, -w->left, 239 + w->right);
	y = within(y + s->y + w->stillY, -w->top, LINES - 1 + w->bottom);
	uint32_t c = w->kept[(y + w->top) * (240 + 2 * w->side) + x + w->left];
	switch (s->effect) {
	case 1: c = mix(s->veil, c, s->amount, s->under); break;
	case 2: c = s->amount ? brighten(c, s->amount) : c; break;
	case 3: c = s->amount ? darken(c, s->amount) : c; break;
	default: break;
	}
	return c | 0xFF000000;
}

/** The same, around the screen; and where the shaken picture leaves the screen's edge without one, there too. */
static void showStill(DuoWide* w, const struct Still* s) {
	int width = 240 + 2 * w->side;
	uint16_t front[240];
	for (int y = -w->top; y < LINES + w->bottom; y++) {
		uint32_t* to = &w->out[(y + w->top) * width + w->left];
		bool inside = y >= 0 && y < LINES;
		bool rowGone = y + s->y < 0 || y + s->y >= LINES;
		if (inside && (rowGone || s->x)) {
			w->regs = w->lineRegs[y];
			textLine(w, 0, y, 0, 240, front);
		}
		for (int x = -w->left; x < 240 + w->right; x++) {
			if (inside && x >= 0 && x < 240) {
				if ((!rowGone && x + s->x >= 0 && x + s->x < 240) || (s->effect != 1 && (front[x] & SOLID))) {
					continue;
				}
			}
			to[x] = stillPixel(w, s, x, y);
		}
	}
}

/** Copies the kept scenery around the screen, with the fade the game is applying now. */
static void showKept(DuoWide* w) {
	int width = 240 + 2 * w->side;
	uint16_t blend = w->lineRegs[LINES - 1][0x50 >> 1];
	int amount = w->lineRegs[LINES - 1][0x54 >> 1] & 31;
	int effect = w->mode == 2 && (blend & 0x0C) ? (blend >> 6) & 3 : 0;
	if (amount > 16) {
		amount = 16;
	}
	for (int y = -w->top; y < LINES + w->bottom; y++) {
		uint32_t* to = &w->out[(y + w->top) * width];
		const uint32_t* from = &w->kept[(y + w->top) * width];
		for (int x = 0; x < width; x++) {
			if (y >= 0 && y < LINES && x == w->left) {
				x += 240;
			}
			if (x >= width) {
				break;
			}
			to[x] = effect < 2 || !amount ? from[x]
					: (effect == 2 ? brighten(from[x], amount) : darken(from[x], amount)) | 0xFF000000;
		}
	}
}

/** Fills the surroundings with a soft, dim glow of the screen's edges (a plain colour simply carries on). */
static void showSoft(DuoWide* w, bool uniform) {
	int width = 240 + 2 * w->side;
	const uint32_t* middle = &w->out[w->top * width + w->left];
	static uint16_t soft[SOFT_H][SOFT_W][3];
	for (int cy = 0; cy < SOFT_H; cy++) {
		for (int cx = 0; cx < SOFT_W; cx++) {
			uint32_t sum[3] = {0};
			for (int i = 0; i < 64; i++) {
				uint32_t c = middle[(cy * 8 + (i >> 3)) * width + cx * 8 + (i & 7)];
				sum[0] += c & 0xFF;
				sum[1] += (c >> 8) & 0xFF;
				sum[2] += (c >> 16) & 0xFF;
			}
			for (int k = 0; k < 3; k++) {
				soft[cy][cx][k] = (uint16_t) (sum[k] / 64);
			}
		}
	}
	for (int y = -w->top; y < LINES + w->bottom; y++) {
		int my = y < 0 ? 0 : (y >= LINES ? LINES - 1 : y);
		int outY = y < 0 ? -y : (y >= LINES ? y - LINES + 1 : 0);
		int fy = my * 2 - 7; // in sixteenths of a cell, from the first cell's middle
		fy = fy < 0 ? 0 : (fy > (SOFT_H - 1) * 16 ? (SOFT_H - 1) * 16 : fy);
		int cy = fy >> 4;
		int ny = cy < SOFT_H - 1 ? cy + 1 : cy;
		fy &= 15;
		for (int x = -w->left; x < 240 + w->right; x++) {
			if (!outY && x == 0) {
				x = 240;
			}
			if (x >= 240 + w->right) {
				break;
			}
			int mx = x < 0 ? 0 : (x >= 240 ? 239 : x);
			int outX = x < 0 ? -x : (x >= 240 ? x - 239 : 0);
			int fx = mx * 2 - 7;
			fx = fx < 0 ? 0 : (fx > (SOFT_W - 1) * 16 ? (SOFT_W - 1) * 16 : fx);
			int cx = fx >> 4;
			int nx = cx < SOFT_W - 1 ? cx + 1 : cx;
			fx &= 15;
			int away = outX > outY ? outX : outY;
			int light = uniform ? 256 : 160 - away;
			uint32_t c = 0xFF000000;
			for (int k = 0; k < 3; k++) {
				uint32_t up = (uint32_t) (soft[cy][cx][k] * (16 - fx) + soft[cy][nx][k] * fx);
				uint32_t down = (uint32_t) (soft[ny][cx][k] * (16 - fx) + soft[ny][nx][k] * fx);
				c |= (((up * (uint32_t) (16 - fy) + down * (uint32_t) fy) * (uint32_t) light) >> 16) << (k * 8);
			}
			w->out[(y + w->top) * width + x + w->left] = c;
		}
	}
}

/** True while menu windows hide (nearly) the whole of the game's own screen. */
static bool menuCovers(DuoWide* w) {
	uint16_t dispcnt = w->lineRegs[LINES - 1][0];
	if ((dispcnt & 7) > 1 || !(dispcnt & 0x100)) {
		return false;
	}
	uint16_t line[240];
	int filled = 0;
	for (int y = 2; y < LINES; y += 4) {
		w->regs = w->lineRegs[y];
		textLine(w, 0, y, 0, 240, line);
		for (int x = 2; x < 240; x += 4) {
			filled += line[x] >> 15;
		}
	}
	return filled * 100 >= 40 * 60 * 88;
}

/** Row of the real screen for a row of the picture, stretched so both start and end together. */
static int stretchedRow(const DuoWide* w, int y) {
	return (y + w->top) * LINES / (LINES + 2 * w->tall);
}

/** Whether a wipe leaves the room visible here. The game uses the first window for it, the second for text boxes. */
static bool wipeShows(const DuoWide* w, int x, int y) {
	uint16_t dispcnt = io(w, 0);
	if (!(dispcnt & 0x6000)) {
		return true;
	}
	bool in = (dispcnt & 0x2000) && insideWindow(io(w, 0x40), x, 240) && insideWindow(io(w, 0x44), y, 228);
	return ((in ? io(w, 0x48) : io(w, 0x4A)) & 0x0E) != 0;
}

/** True while windows hide part of the room, which is how the game wipes it away before and after a battle. */
static bool roomWiped(DuoWide* w) {
	for (int y = 0; y < LINES; y += 4) {
		w->regs = w->lineRegs[y];
		for (int x = 4; x < 240; x += 8) {
			if (!wipeShows(w, x, y)) {
				return true;
			}
		}
	}
	return false;
}

/** Draws a wipe of the room over the whole picture, instead of just the console's part of it. */
static void showWipe(DuoWide* w) {
	int width = 240 + 2 * w->side;
	uint32_t real[240];
	uint16_t boxes[240];
	const int32_t none[4][4] = {{0}};
	for (int y = -w->top; y < LINES + w->bottom; y++) {
		uint32_t* row = &w->out[(y + w->top) * width];
		bool inside = y >= 0 && y < LINES;
		w->regs = w->lineRegs[inside ? y : (y < 0 ? 0 : LINES - 1)];
		memset(boxes, 0, sizeof(boxes));
		if (inside && (io(w, 0) & 0x100)) {
			memcpy(real, row + w->left, sizeof(real));
			textLine(w, 0, y, 0, 240, boxes);
		}
		drawRow(w, y, y, -w->left, 240 + w->right, none, 0x3F);
		int sy = stretchedRow(w, y);
		w->regs = w->lineRegs[sy];
		for (int i = 0; i < width; i++) {
			int x = i - w->left;
			if (x >= 0 && x < 240 && (boxes[x] & SOLID)) {
				row[i] = real[x];
			} else if (!wipeShows(w, i * 240 / width, sy)) {
				row[i] = 0xFF000000;
			}
		}
	}
}

/** How many lines at the top (or bottom) of the real screen are black. */
static int blackLines(const DuoWide* w, bool bottom) {
	int width = 240 + 2 * w->side;
	for (int n = 0; n < LINES; n++) {
		const uint32_t* row = &w->out[((bottom ? LINES - 1 - n : n) + w->top) * width + w->left];
		for (int x = 0; x < 240; x++) {
			if (row[x] & 0xFFFFFF) {
				return n;
			}
		}
	}
	return LINES;
}

/** Leaves only the part of the picture between two curtains, `shut` of 80 lines closed on either side. */
static void showCurtain(DuoWide* w, int shut) {
	int width = 240 + 2 * w->side;
	for (int y = -w->top; y < LINES + w->bottom; y++) {
		int at = stretchedRow(w, y);
		if (at < shut || at >= LINES - shut) {
			memset(&w->out[(y + w->top) * width], 0, (size_t) width * sizeof(uint32_t));
		}
	}
}

/** The last step of a frame: keeps good scenery, and fills in where there's none. */
static void settleFrame(DuoWide* w) {
	int width = 240 + 2 * w->side;
	const uint32_t* middle = &w->out[w->top * width + w->left];
	bool uniform = true;
	for (int y = 0; y < LINES && uniform; y++) {
		for (int x = 0; x < 240; x++) {
			if ((middle[y * width + x] ^ middle[0]) & 0xFFFFFF) {
				uniform = false;
				break;
			}
		}
	}
	bool black = uniform && !(middle[0] & 0xFFFFFF);
	bool covered = !uniform && menuCovers(w);
	w->sinceScene = w->mode && !black ? 0 : w->sinceScene + (w->sinceScene < 1000);
	if (black) {
		w->roomKey[1] = -1; // a new room may follow
		if (w->mode) {
			w->haveKept = false; // nothing here worth keeping
			w->menu = false;
			return;
		}
	}
	if (w->mode) {
		w->stillTries = 0;
	}
	if (w->mode == 3) {
		w->haveKept = false;
		w->menu = false;
		w->plainFor = black ? w->plainFor : 0;
		return;
	}
	if (w->mode == 1) {
		w->plainFor = black ? w->plainFor : 0;
		w->opening = 0;
		int middle;
		bool wiped = !black && roomWiped(w) && !spotlight(w, &middle);
		w->wipedFor = wiped ? w->wipedFor + 1 : 0;
		if (wiped && w->wipedFor < WIPE_LONG) {
			showWipe(w);
		} else if (!covered) {
			memcpy(w->kept, w->out, (size_t) (width * (LINES + 2 * w->tall)) * sizeof(uint32_t));
			w->haveKept = true;
			w->keptMode = 1;
			w->menu = false;
			w->blackFor = 0;
		} else if (w->haveKept) {
			// Full-screen menus borrow the hidden room's tiles and colours for their icons.
			w->menu = true;
			showKept(w);
		} else {
			showSoft(w, false);
		}
		return;
	}
	if (w->mode == 2) {
		w->menu = false;
		w->plainFor = black ? w->plainFor : 0;
		bool sound = worldSound(w);
		if (!sound && w->world.ready && keptElsewhere(w) && worldAgrees(w) > 97) {
			sound = true; // the data are of another place, but the right one
		}
		if (sound) {
			memcpy(w->kept, w->out, (size_t) (width * (LINES + 2 * w->tall)) * sizeof(uint32_t));
			w->haveKept = true;
			w->keptMode = 2;
			w->blackFor = 0;
		} else if (w->haveKept && w->keptMode == 2) {
			showKept(w);
		} else {
			showSoft(w, false);
		}
		if (w->opening > OPENING) {
			w->opening = OPENING;
		}
		if (w->opening > 0) {
			w->opening--;
			showCurtain(w, w->opening * (LINES / 2) / OPENING);
		}
		return;
	}
	w->blackFor = black ? w->blackFor + 1 : 0;
	if (w->blackFor > 4) {
		w->haveKept = false;
		w->menu = false;
	}
	if (w->haveKept && !w->menu) {
		// Still the same view, apart from the boxes on top?
		const uint32_t* before = &w->kept[w->top * width + w->left];
		int same = 0;
		for (int y = 1; y < LINES; y += 4) {
			for (int x = 1; x < 240; x += 4) {
				same += !((middle[y * width + x] ^ before[y * width + x]) & 0xFFFFFF);
			}
		}
		w->menu = same > 40 * 60 / 2 || covered;
	}
	int shut = black ? 0 : blackLines(w, false);
	int shutBelow = shut ? blackLines(w, true) : 0;
	bool curtain = shut && abs(shut - shutBelow) <= 3;
	struct Still still = findStill(w);
	if (still.on && !black && !curtain) {
		w->menu = true;
		w->plainFor = 0;
		showStill(w, &still);
		return;
	}
	if (w->menu && !black) {
		w->plainFor = 0;
		if (curtain) {
			// The game draws its curtain only on its own screen: close one over the whole picture instead.
			memcpy(w->out, w->kept, (size_t) (width * (LINES + 2 * w->tall)) * sizeof(uint32_t));
			showCurtain(w, shut);
		} else {
			showKept(w);
		}
		return;
	}
	if (curtain && w->sinceScene < 120) {
		w->opening = OPENING + 6;
	} else if (w->opening && !black) {
		w->opening--; // fully open there, but the surroundings should follow in a moment
	}
	if (w->opening > OPENING) {
		// It's opening on a place whose surroundings aren't known yet: open once they are.
		memset(w->out, 0, (size_t) (width * (LINES + 2 * w->tall)) * sizeof(uint32_t));
		return;
	}
	w->opening = 0;
	if (w->plainFor < PLAIN_LONG) {
		w->plainFor++;
	}
	showSoft(w, uniform);
}

/**
 * A curtain that opens or closes can leave a sliver of a room for a frame in which the room isn't known yet, or not
 * anymore. It would show up in another spot than the frames next to it, so leave it out.
 */
static void hideGlimpse(DuoWide* w) {
	if (w->mode || w->plainFor > 8) {
		return;
	}
	int lit = 0;
	for (int y = 2; y < LINES; y += 4) {
		const uint32_t* row = &w->out[(y + w->top) * (240 + 2 * w->side) + w->left];
		for (int x = 2; x < 240; x += 4) {
			lit += (row[x] & 0xE0E0E0) != 0;
		}
	}
	if (lit && lit < (LINES / 4) * (240 / 4) / 8) {
		for (int i = 0; i < (240 + 2 * w->side) * (LINES + 2 * w->tall); i++) {
			w->out[i] = 0xFF000000;
		}
	}
}

/** True where the real screen's own picture isn't good enough. */
static bool drawsMiddle(const DuoWide* w, int y) {
	return y < w->ghostsUntil || y >= w->ghostsFrom || (!y && w->wildRipples && w->mode == 1);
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
	if (y == 0 && w->mode == 1 && w->splits) {
		w->regs = w->lineRegs[1];
	}
	const int32_t (*lines)[4] = (const int32_t (*)[4]) aff;
	// The circle isn't complete yet, but its middle stays where it was.
	w->light = w->mode == 1 && w->lastLightX ? w->lineRegs[y] : NULL;
	w->lightX = w->lastLightX;
	if (w->mode == 3 && !w->full) {
		// Battle layers swap jobs from one frame to the next, so wait until the whole frame is known.
	} else if (!w->mode) {
		blackRow(w, y);
	} else if (w->full || drawsMiddle(w, y)) {
		drawRow(w, y, y, -w->left, 240 + w->right, lines, -1);
	} else {
		drawRow(w, y, y, -w->left, 0, lines, -1);
		drawRow(w, y, y, 240, 240 + w->right, lines, -1);
	}
	w->light = NULL;
	uint32_t* middle = &w->out[(y + w->top) * (240 + 2 * w->side) + w->left];
	if (!w->mode || (!w->full && !drawsMiddle(w, y))) {
		memcpy(middle, &sw->outputBuffer[sw->outputBufferStride * y], 240 * sizeof(uint32_t));
	}
	if (y == LINES - 1) {
		if (w->mode == 3) {
			judgeLayers(w);
			for (int line = 0; line < LINES && !w->full; line++) {
				w->regs = w->lineRegs[line];
				lines = (const int32_t (*)[4]) w->lineAff[line];
				if (shut(w, line)) {
					uint32_t* row = &w->out[(line + w->top) * (240 + 2 * w->side)];
					memset(row, 0, (size_t) w->left * sizeof(*row));
					memset(row + w->left + 240, 0, (size_t) w->right * sizeof(*row));
					continue;
				}
				drawRow(w, line, line, -w->left, 0, lines, -1);
				drawRow(w, line, line, 240, 240 + w->right, lines, -1);
			}
		}
		if (w->tall) {
			finishFrame(w);
		}
		if (!w->full) {
			settleFrame(w);
			hideGlimpse(w);
		}
		w->regs = w->gba->memory.io;
	}
}

// ---------------------------------------------------------------- the world map for the second screen

bool wide_world_state(DuoWide* w, int32_t out[4]) {
	struct World* m = &w->world;
	w->regs = w->gba->memory.io;
	if ((io(w, 0) & 0x87) != 2) {
		return false;
	}
	if (!m->searched) {
		findWorldLoader(w);
	}
	uint32_t x = 0, y = 0;
	if (!m->unpack || !readState(w, m->pointerAt, &m->state) || !readState(w, m->state + 0xE4, &x)
			|| !readState(w, m->state + 0xE8, &y)) {
		return false;
	}
	// The game counts two units to a map pixel.
	out[0] = (int32_t) (x >> 17);
	out[1] = (int32_t) (y >> 17);
	const int32_t at[4] = {out[0] << 8, out[1] << 8, 0, 0};
	readWorld(w, at);
	if (!m->ready || !worldSound(w)) {
		return false;
	}
	uint32_t hash = 2166136261u ^ m->table;
	for (int i = 0; i < 1024; i++) {
		hash = (hash ^ (uint32_t) chunkAt(w, i & 31, i >> 5)) * 16777619u;
	}
	out[2] = (int32_t) hash;
	return true;
}

/** One dot of a tile of layer 3 (the ground) or 2 as it looks in a climate, or as it looks on the screen if that's -1. */
static uint16_t climateDot(const DuoWide* w, int climate, int bg, uint32_t tile, int dot) {
	const struct World* m = &w->world;
	if (climate < 0) {
		uint32_t base = ((io(w, 0x08 + bg * 2) >> 2) & 3) * 0x4000;
		int idx = vr8(w, (base + tile * 64 + dot) & 0xFFFF);
		return idx ? w->gba->video.palette[idx] | SOLID : 0;
	}
	int idx = m->tiles[climate][(bg == 2 ? 0x4000 : 0) + tile * 64 + dot];
	return !idx ? 0 : ((idx < CLIMATE_COLORS ? m->colors[climate][idx] : w->gba->video.palette[idx]) | SOLID);
}

/** The average colour of each of a layer's 256 tiles, and how much of the tile is filled (0-64). */
static void averageTiles(const DuoWide* w, int climate, int bg, uint32_t* color, uint8_t* filled) {
	for (int t = 0; t < 256; t++) {
		uint32_t sum[3] = {0, 0, 0};
		int n = 0;
		for (int i = 0; i < 64; i++) {
			uint16_t dot = climateDot(w, climate, bg, t, i);
			if (dot) {
				uint32_t c = mColorFrom555(dot & 0x7FFF);
				sum[0] += c & 0xFF;
				sum[1] += (c >> 8) & 0xFF;
				sum[2] += (c >> 16) & 0xFF;
				n++;
			}
		}
		filled[t] = (uint8_t) n;
		color[t] = n ? (sum[0] / n) | ((sum[1] / n) << 8) | ((sum[2] / n) << 16) : 0;
	}
}

/** Unpacks a chunk without keeping it: the whole world would push out the ones around the party. */
static bool chunkOnce(DuoWide* w, int layer, int cx, int cy, uint32_t* cells) {
	const struct World* m = &w->world;
	uint32_t entry = (m->table & 0x1FFFFFF) + ((uint32_t) chunkAt(w, cx, cy) + (uint32_t) layer * 0x400) * 4;
	uint32_t offset = entry + 4 <= w->gba->memory.romSize ? rom32(w->gba, entry) : 0;
	memset(cells, 0, CHUNK_CELLS * sizeof(*cells));
	return !offset || unpackChunk(w, m->table + offset, cells);
}

bool wide_world_row(DuoWide* w, int cy, uint32_t* out) {
	struct World* m = &w->world;
	w->regs = w->gba->memory.io;
	if ((io(w, 0) & 0x87) != 2 || !m->ready || !climatesReady(w)) {
		return false;
	}
	static const int bgs[2] = {3, 2}; // ground, then what stands on it
	uint32_t ground[32][CHUNK_CELLS];
	uint32_t cells[CHUNK_CELLS];
	for (int cx = 0; cx < 32; cx++) {
		if (!chunkOnce(w, 0, cx, cy, ground[cx])) {
			return false;
		}
	}
	int climates = m->climateList ? CLIMATES : 1;
	for (int k = 0; k < 2; k++) {
		uint32_t color[CLIMATES][256];
		uint8_t filled[CLIMATES][256];
		for (int i = 0; i < climates; i++) {
			averageTiles(w, m->climateList ? i : -1, bgs[k], color[i], filled[i]);
		}
		for (int cx = 0; cx < 32; cx++) {
			if (k && !chunkOnce(w, 1, cx, cy, cells)) {
				return false;
			}
			for (int i = 0; i < 1024; i++) {
				int tx = i & 31;
				int ty = i >> 5;
				uint32_t under = ground[cx][(ty >> 1) * 16 + (tx >> 1)];
				uint32_t cell = (k ? cells[(ty >> 1) * 16 + (tx >> 1)] : under) & 0xFFFF;
				int t = ((const uint8_t*) w->gba->memory.wram)[(ROOM_MAP + cell * 4 + (ty & 1) * 2 + (tx & 1)) & 0x3FFFF];
				int at = m->climateList ? climateOf(under, cy * 16 + (ty >> 1)) : 0;
				uint32_t* o = &out[ty * 1024 + cx * 32 + tx];
				uint32_t below = k ? *o : 0;
				uint32_t mixed = 0;
				for (int s = 0; s < 24; s += 8) {
					mixed |= ((((below >> s) & 0xFF) * (64 - filled[at][t]) + ((color[at][t] >> s) & 0xFF) * filled[at][t]) / 64) << s;
				}
				// The top byte tells what may be left out around the world: the filler there, and spots without a climate.
				uint32_t kind = 0xFF;
				if (m->climateList) {
					uint32_t what = under & 0xFFFF;
					kind = !what || (what >= FILLER && what < FILLER + 4) ? 0x01 : (under >> 24 & 63 ? 0xFF : 0x02);
				}
				*o = mixed | kind << 24;
			}
		}
	}
	return true;
}

bool wide_world_view(DuoWide* w, int x, int y, int step, int width, int height, uint32_t* out) {
	struct World* m = &w->world;
	w->regs = w->gba->memory.io;
	if ((io(w, 0) & 0x87) != 2 || !m->ready || !climatesReady(w)) {
		return false;
	}
	static const int bgs[2] = {3, 2};
	const uint32_t* cells[2] = {NULL, NULL};
	int piece = -1;
	for (int row = 0; row < height; row++) {
		int py = y + row * step;
		for (int col = 0; col < width; col++) {
			int px = x + col * step;
			int here = (py >> 8 & 31) << 5 | (px >> 8 & 31);
			if (here != piece) {
				piece = here;
				cells[0] = worldChunk(w, 0, px >> 8, py >> 8);
				cells[1] = worldChunk(w, 1, px >> 8, py >> 8);
			}
			uint32_t color = 0xFF000000;
			int in = ((py >> 4) & 15) * 16 + ((px >> 4) & 15);
			int climate = m->climateList && cells[0] ? climateOf(cells[0][in], (py >> 4) & 511) : (m->climateList ? 0 : -1);
			for (int k = 1; k >= 0; k--) { // what's on top hides the rest
				if (!cells[k]) {
					continue;
				}
				uint32_t cell = cells[k][in] & 0xFFFF;
				uint32_t tile = ((const uint8_t*) w->gba->memory.wram)[(ROOM_MAP + cell * 4 + ((py >> 3) & 1) * 2
						+ ((px >> 3) & 1)) & 0x3FFFF];
				uint16_t c = climateDot(w, climate, bgs[k], tile, (py & 7) * 8 + (px & 7));
				if (c) {
					color = mColorFrom555(c & 0x7FFF) | 0xFF000000;
					break;
				}
			}
			out[row * width + col] = color;
		}
	}
	return true;
}

// ---------------------------------------------------------------- showing sprites past the old screen edge

static void patch16(struct GBA* gba, uint32_t off, uint16_t value) {
	int16_t old;
	GBAPatch16(gba->cpu, 0x08000000 + off, (int16_t) value, &old);
}

static void patch32(struct GBA* gba, uint32_t off, uint32_t value) {
	int32_t old;
	GBAPatch32(gba->cpu, 0x08000000 + off, (int32_t) value, &old);
}

static void remember(DuoWide* w, int x, int y) {
	struct Placed* p = &w->placed[w->placedNext++ & (PLACED - 1)];
	p->x = (int16_t) x;
	p->y = (int16_t) y;
	p->frame = w->gba->video.frameCounter;
}

/** Stands in for one instruction in the routines that draw effects (ropes, fire, vines) and single big sprites. */
static void placeOther(DuoWide* w, struct ARMCore* cpu, int i) {
	int32_t* r = cpu->gprs;
	switch (w->sites[i].kind) {
	case 6: { // effects: "cmp y, bottom limit", with a skip on "greater than" next
		int x = r[w->sites[i].regX] >> 16;
		int y = r[w->sites[i].regY] >> 16;
		bool hidden = y >= 192 + w->bottom || y <= -w->top - 32;
		cpu->cpsr.n = !hidden;
		cpu->cpsr.v = 0;
		cpu->cpsr.z = 0;
		cpu->cpsr.c = hidden;
		if (!hidden) {
			remember(w, x - w->sites[i].back, y - w->sites[i].back);
		}
		break;
	}
	case 7: // single sprites: "lsls r3, r3, #24", which cuts y to 8 bits; x is packed in r2 already
		remember(w, (r[2] >> 16) & 0x1FF, r[3]);
		r[3] = (int32_t) ((uint32_t) r[3] << 24);
		break;
	case 8: // their shadows: "adds r3, #2", with x in the sprite's record
		r[3] += 2;
		remember(w, cpu->memory.load16(cpu, r[0] + 6, NULL) & 0x1FF, r[3]);
		break;
	case 9: { // their limits: "cmp y + 32, #240", with a skip unless "lower or same"
		int y = r[3] - 32;
		bool hidden = y < -32 - w->top || y > 208 + w->bottom;
		cpu->cpsr.c = hidden;
		cpu->cpsr.z = 0;
		cpu->cpsr.n = !hidden;
		cpu->cpsr.v = 0;
		break;
	}
	}
}

// ---------------------------------------------------------------- code that belongs to an area

/*
 * Many areas bring their own code for things only they have: floating platforms, spouts, crystals. It works out
 * where each one is on the screen, skips it if that's outside, and cuts the position to the 9 and 8 bits the console
 * takes. That last step is easy to recognize, so the checks are found by following the numbers that lead to it.
 */

/** What a register holds: a known number, or something unknown plus a known number. */
struct Known {
	uint32_t from; // 0 = nothing else, just the number
	int32_t plus;
};

struct Compared {
	uint32_t off;
	struct Known left, right;
};

struct Trace {
	struct Compared compared[TRACE];
	int count;
	uint32_t mask;      // what the last instruction cut a number to, or 0
	int reg;
	struct Known value; // that number before
};

static void set16(DuoWide* w, uint32_t off, uint16_t value) {
	uint8_t* p = (uint8_t*) w->gba->memory.wram + off;
	p[0] = (uint8_t) value;
	p[1] = (uint8_t) (value >> 8);
}

/** Follows the numbers through the instructions from..last. */
static void traceNumbers(const DuoWide* w, uint32_t from, uint32_t last, struct Trace* t) {
	struct Known r[16];
	uint32_t next = 1; // names for unknown things
	for (int i = 0; i < 16; i++) {
		r[i].from = next++;
		r[i].plus = 0;
	}
	t->count = 0;
	t->mask = 0;
	for (uint32_t at = from; at <= last; at += 2) {
		uint16_t op = ew16(w, at);
		int d = op & 7;
		int s = (op >> 3) & 7;
		int m = (op >> 8) & 7;
		int imm = op & 0xFF;
		struct Known fresh = {next++, 0};
		t->mask = 0;
		if ((op & 0xF800) == 0x4800) {
			uint32_t pool = ((at + 4) & ~3u) + (uint32_t) imm * 4;
			r[m].from = 0;
			r[m].plus = (int32_t) ew32(w, pool);
		} else if ((op & 0xFC00) == 0x1C00) { // small number added or taken
			int32_t n = (op >> 6) & 7;
			r[d].from = r[s].from;
			r[d].plus = r[s].plus + (op & 0x200 ? -n : n);
		} else if ((op & 0xFC00) == 0x1800) {
			struct Known a = r[s];
			struct Known b = r[(op >> 6) & 7];
			bool minus = op & 0x200;
			if (!b.from) {
				r[d].from = a.from;
				r[d].plus = (int32_t) ((uint32_t) a.plus + (uint32_t) (minus ? -b.plus : b.plus));
			} else if (!a.from && !minus) {
				r[d].from = b.from;
				r[d].plus = (int32_t) ((uint32_t) a.plus + (uint32_t) b.plus);
			} else {
				r[d] = fresh;
			}
		} else if ((op & 0xE000) == 0) { // shifts
			int n = (op >> 6) & 31;
			if (!r[s].from) {
				uint32_t v = (uint32_t) r[s].plus;
				r[d].from = 0;
				r[d].plus = (int32_t) ((op & 0xF800) == 0 ? v << n : v >> n);
			} else {
				r[d] = fresh;
			}
		} else if ((op & 0xF800) == 0x2000) {
			r[m].from = 0;
			r[m].plus = imm;
		} else if ((op & 0xF800) == 0x2800) {
			struct Known number = {0, imm};
			t->compared[t->count].off = at;
			t->compared[t->count].left = r[m];
			t->compared[t->count++].right = number;
		} else if ((op & 0xF000) == 0x3000) {
			r[m].plus = (int32_t) ((uint32_t) r[m].plus + (uint32_t) (op & 0x800 ? -imm : imm));
		} else if ((op & 0xFC00) == 0x4000) {
			int what = (op >> 6) & 15;
			if (what == 0) { // and
				bool other = !r[s].from && (r[s].plus == 0xFF || r[s].plus == 0x1FF);
				if (other || (!r[d].from && (r[d].plus == 0xFF || r[d].plus == 0x1FF))) {
					t->mask = (uint32_t) (other ? r[s].plus : r[d].plus);
					t->reg = other ? d : s;
					t->value = other ? r[d] : r[s];
				}
				r[d] = fresh;
			} else if (what == 9) { // negative
				if (r[s].from) {
					r[d] = fresh;
				} else {
					r[d].from = 0;
					r[d].plus = -r[s].plus;
				}
			} else if (what == 10) {
				t->compared[t->count].off = at;
				t->compared[t->count].left = r[d];
				t->compared[t->count++].right = r[s];
			} else if (what != 8 && what != 11) {
				r[d] = fresh;
			}
		} else if ((op & 0xFC00) == 0x4400) { // any of the 16 registers
			int to = d | ((op >> 4) & 8);
			struct Known a = r[(op >> 3) & 15];
			if (((op >> 8) & 3) == 2) {
				r[to] = a;
			} else if (((op >> 8) & 3) == 0) {
				if (a.from) {
					r[to] = fresh;
				} else {
					r[to].plus = (int32_t) ((uint32_t) r[to].plus + (uint32_t) a.plus);
				}
			} else if (((op >> 8) & 3) == 1) {
				t->compared[t->count].off = at;
				t->compared[t->count].left = r[to];
				t->compared[t->count++].right = a;
			}
		} else if ((op & 0xF000) == 0x5000) {
			if ((op & 0x0E00) >= 0x0600) {
				r[d] = fresh;
			}
		} else if ((op & 0xF000) == 0x6000 || (op & 0xF000) == 0x7000 || (op & 0xF000) == 0x8000) {
			if (op & 0x800) {
				r[d] = fresh;
			}
		} else if ((op & 0xF800) == 0x9800 || (op & 0xF000) == 0xA000) {
			r[m] = fresh;
		} else if ((op & 0xF800) == 0xC800 || (op & 0xFE00) == 0xBC00) {
			for (int i = 0; i < 8; i++) {
				if (op >> i & 1) {
					r[i].from = next++;
					r[i].plus = 0;
				}
			}
		} else if ((op & 0xF800) == 0xF800) { // calls leave the first four registers with anything
			for (int i = 0; i < 4; i++) {
				r[i].from = next++;
				r[i].plus = 0;
			}
		}
	}
}

/** Puts the area's own instructions back. */
static void restoreLocals(DuoWide* w) {
	for (int i = 0; i < w->localCount; i++) {
		if (ew16(w, w->locals[i].off) == (0xBE00 | SPRITE_MARK)) {
			set16(w, w->locals[i].off, w->locals[i].op);
		}
	}
}

static void applyLocals(DuoWide* w) {
	for (int i = 0; i < w->localCount; i++) {
		set16(w, w->locals[i].off, 0xBE00 | SPRITE_MARK);
	}
}

/** Finds the routine that switches a layer over at a certain line, which begins with "is this line before that one?" */
static void findSplit(DuoWide* w) {
	static const uint16_t start[] = {0xB500, 0x2380, 0x04DB, 0x3306, 0x881A, 0x4B00, 0x681B, 0x429A};
	w->splitAt = 0;
	for (uint32_t at = LOCAL_FROM; at < LOCAL_TO; at += 2) {
		unsigned i = 0;
		while (i < 8 && (i == 5 ? ew16(w, at + 10) & 0xFF00 : ew16(w, at + i * 2)) == start[i]) {
			i++;
		}
		if (i == 8) {
			uint32_t where = ew32(w, ((at + 14) & ~3u) + (ew16(w, at + 10) & 0xFF) * 4);
			w->splitAt = where >> 18 == 0x02000000 >> 18 ? where & (EWRAM_SIZE - 1) & ~3u : 0;
			return;
		}
	}
}

/** The line whose settings fit a row above or below the real screen. */
static const uint16_t* settingsFor(const DuoWide* w, int y) {
	if (w->mode == 1 && w->splits) {
		int last = w->splitAt ? (int32_t) ew32(w, w->splitAt) : LINES;
		// Past the screen's end the lower part's settings are still there when the next picture begins.
		return w->lineRegs[y < 1 ? 1 : (y < LINES ? y : (last >= LINES - 1 && y > last ? 0 : LINES - 1))];
	}
	return w->lineRegs[y < 0 ? 0 : (y < LINES ? y : LINES - 1)];
}

/** Finds where the area's code draws sprites of its own. */
static void findLocals(DuoWide* w) {
	restoreLocals(w);
	w->localCount = 0;
	findSplit(w);
	uint32_t cutX = 0; // the last place where an x was cut to 9 bits
	int regX = 0;
	struct Trace t;
	for (uint32_t at = LOCAL_FROM + TRACE * 2; at < LOCAL_TO; at += 2) {
		if ((ew16(w, at) & 0xFFC0) != 0x4000) {
			continue;
		}
		traceNumbers(w, at - TRACE * 2 + 2, at, &t);
		if (t.mask == 0x1FF) {
			cutX = at;
			regX = t.reg;
			continue;
		}
		if (t.mask != 0xFF || !cutX || at - cutX > 24 || w->localCount + 8 > MAX_LOCALS) {
			continue;
		}
		// Look again up to x, from the same place, so that both use the same names.
		struct Trace x;
		traceNumbers(w, at - TRACE * 2 + 2, cutX, &x);
		if (x.mask != 0x1FF) {
			continue;
		}
		for (int i = 0; i < t.count && w->localCount < MAX_LOCALS - 1; i++) {
			const struct Compared* c = &t.compared[i];
			uint16_t branch = ew16(w, c->off + 2);
			int cond = (branch >> 8) & 15;
			bool isX = c->left.from && c->left.from == x.value.from;
			bool isY = c->left.from && c->left.from == t.value.from;
			if (branch >> 12 != 0xD || cond < 8 || cond > 13 || (!isX && !isY) || c->right.from) {
				continue;
			}
			uint32_t target = c->off + 6 + (uint32_t) (int8_t) (branch & 0xFF) * 2;
			w->locals[w->localCount].off = c->off;
			w->locals[w->localCount].op = ew16(w, c->off);
			w->locals[w->localCount].cond = (uint8_t) cond;
			w->locals[w->localCount].hides = target > at || target < c->off;
			w->locals[w->localCount].check = true;
			w->locals[w->localCount].down = isY;
			w->locals[w->localCount].off0 = c->left.plus - (isY ? t.value.plus : x.value.plus);
			w->locals[w->localCount++].limit = c->right.plus;
		}
		w->locals[w->localCount].off = at;
		w->locals[w->localCount].op = ew16(w, at);
		w->locals[w->localCount].check = false;
		w->locals[w->localCount].down = true;
		w->locals[w->localCount++].regX = (uint8_t) regX;
	}
	applyLocals(w);
}

/** Keeps up with the area's code: the game loads it anew with every room. */
/** False while an area's code is being written: more of it changed since the last look than its few variables. */
static bool codeStill(DuoWide* w) {
	const uint16_t* now = (const uint16_t*) &w->gba->memory.wram[LOCAL_FROM >> 2];
	const uint16_t* before = (const uint16_t*) w->code;
	int changed = 0;
	for (int i = 0; i < (LOCAL_TO - LOCAL_FROM) / 2; i++) {
		changed += now[i] != before[i];
	}
	if (changed) {
		memcpy(w->code, now, sizeof(w->code));
	}
	return changed <= 64;
}

static void watchLocals(DuoWide* w, bool newRoom) {
	if (!w->side) {
		return;
	}
	bool lost = false;
	for (int i = 0; i < w->localCount && !lost; i++) {
		lost = ew16(w, w->locals[i].off) != (0xBE00 | SPRITE_MARK);
	}
	uint32_t now = (uint32_t) w->gba->video.frameCounter;
	if (lost) {
		// The game is unpacking an area's code over the old one: another area's, or the same one's after a battle.
		// Unpacking copies from what it has just written, so a breakpoint put in now would be copied to places
		// where nothing ever takes it out again, and the game would crash on it.
		restoreLocals(w);
		w->localCount = 0;
		w->unpackedAt = now;
		w->unpacking = true;
	}
	if (lost || newRoom) {
		w->localScans = 3;
		w->localWait = 1;
	}
	if (!w->localScans) {
		return;
	}
	bool still = codeStill(w);
	if (w->unpacking && now - w->unpackedAt >= UNPACK_FRAMES) {
		w->unpacking = false;
	}
	if (w->unpacking || !still || w->shownMode == 3) {
		return;
	}
	if (--w->localWait <= 0) {
		findLocals(w);
		memcpy(w->code, &w->gba->memory.wram[LOCAL_FROM >> 2], sizeof(w->code));
		w->localScans--;
		w->localWait = 20;
	}
}

/** Stands in for one of those instructions. */
static void placeLocal(DuoWide* w, struct ARMCore* cpu, int i) {
	int32_t* r = cpu->gprs;
	uint16_t op = w->locals[i].op;
	if (!w->locals[i].check) { // "ands y, #0xFF"
		int y = op & 7;
		int from = r[y] == 0xFF && r[(op >> 3) & 7] != 0xFF ? (op >> 3) & 7 : y;
		remember(w, r[w->locals[i].regX], r[from]);
		r[y] &= r[(op >> 3) & 7];
		cpu->cpsr.n = 0;
		cpu->cpsr.z = !r[y];
		return;
	}
	int left = (op & 0xF800) == 0x2800 ? (op >> 8) & 7 : ((op & 0xFF00) == 0x4500 ? (op & 7) | ((op >> 4) & 8) : op & 7);
	int at = r[left] - w->locals[i].off0;
	int limit = w->locals[i].limit - w->locals[i].off0;
	int before = w->locals[i].down ? w->top : w->left;
	int size = w->locals[i].down ? LINES + w->bottom : 240 + w->right;
	int cond = w->locals[i].cond;
	bool hidden;
	if (cond == 8 || cond == 9) {
		hidden = at < -w->locals[i].off0 - before || at >= size; // one check for both ends
	} else if (limit > 32) {
		hidden = at >= size;
	} else {
		// "at most" and "more than" hide the limit itself as well.
		hidden = at < limit + (cond == 12 || cond == 13 ? 1 : 0) - before;
	}
	bool taken = hidden == w->locals[i].hides;
	switch (cond) {
	case 8: // higher
		cpu->cpsr.c = taken;
		break;
	case 9: // lower or same
		cpu->cpsr.c = !taken;
		break;
	case 10: // at least
	case 12: // more than
		cpu->cpsr.n = !taken;
		break;
	default: // less than; at most
		cpu->cpsr.n = taken;
		break;
	}
	cpu->cpsr.z = 0;
	cpu->cpsr.v = 0;
}

void wide_before_save(DuoWide* w) {
	if (w) {
		restoreLocals(w);
	}
}

void wide_after_save(DuoWide* w) {
	if (w) {
		applyLocals(w);
	}
}

/**
 * Stands in for the game's "y > 159: skip this sprite", whose branch comes next. Checks against the bigger
 * picture on all sides, and remembers the position.
 */
static void placeSprite(struct ARMCore* cpu, int immediate) {
	DuoWide* w = s_wide;
	if (!w || w->gba->cpu != cpu || immediate != SPRITE_MARK) {
		if (w) {
			w->breakpoint(cpu, immediate);
		}
		return;
	}
	uint32_t pc = (uint32_t) cpu->gprs[ARM_PC] - 4;
	if (pc >> 24 == 2) {
		for (int i = 0; i < w->localCount; i++) {
			if (w->locals[i].off == (pc & (EWRAM_SIZE - 1))) {
				placeLocal(w, cpu, i);
				return;
			}
		}
		return;
	}
	uint32_t at = pc & 0x1FFFFFF;
	for (int i = 0; i < w->siteCount; i++) {
		int x, y;
		if (w->sites[i].kind >= 6 && w->sites[i].off == at) {
			placeOther(w, cpu, i);
			return;
		}
		if (w->sites[i].kind == 3 && w->sites[i].off + 4 == at) {
			x = cpu->gprs[(rom16(w->gba, at - 4) >> 8) & 7];
			y = cpu->gprs[(w->sites[i].compare >> 8) & 7];
		} else if (w->sites[i].kind == 5 && w->sites[i].off == at) {
			x = ((int32_t) cpu->memory.load32(cpu, cpu->gprs[ARM_SP] + 12, NULL) >> 16) - 8;
			y = cpu->gprs[(w->sites[i].skip >> 8) & 7];
		} else {
			continue;
		}
		if (w->mode != 1 && w->mode != 2) {
			// Battle scenes build big creatures out of pieces whose positions already went once around the
			// console's 256 lines (or 512 columns): -245 stands for 11.
			if (y <= -64) {
				y += 256;
			}
			if (x <= -w->left - 64) {
				x += 512;
			}
		}
		bool hidden = x >= 240 + w->right || x <= -w->left - 64 || y >= 160 + w->bottom || y <= -w->top - 64;
		cpu->cpsr.n = !hidden; // "greater than" is taken when hidden
		cpu->cpsr.v = 0;
		cpu->cpsr.z = 0;
		cpu->cpsr.c = hidden;
		if (!hidden) {
			remember(w, x, y);
		}
		return;
	}
}

/** The number a Thumb "ldr r, [pc, #n]" at off loads. */
static uint32_t literal(struct GBA* gba, uint32_t off) {
	uint16_t op = rom16(gba, off);
	return (op & 0xF800) == 0x4800 ? rom32(gba, ((off + 4) & ~3u) + (op & 0xFF) * 4) : 0;
}

/** Fills in how an effect routine holds its position: "adds t, x, limit" before, "subs x, #back" after. */
static int findEffect(DuoWide* w, uint32_t off) {
	struct GBA* gba = w->gba;
	int regX = -1;
	int back = -1;
	for (uint32_t at = off - 12; at > off - 40 && regX < 0; at -= 2) {
		uint16_t op = rom16(gba, at);
		if ((op & 0xFE00) == 0x1800 && (literal(gba, at + 2) == 0x012FFFFE || literal(gba, at + 4) == 0x012FFFFE)) {
			regX = (op >> 3) & 7;
		}
	}
	for (uint32_t at = off + 4; at < off + 28 && back < 0; at += 2) {
		uint16_t op = rom16(gba, at);
		if ((op & 0xF800) == 0x3800 && (op & 0xFF) <= 32) {
			back = op & 0xFF;
		}
	}
	if (regX < 0 || back < 0) {
		return 0;
	}
	w->sites[w->siteCount].regX = (uint8_t) regX;
	w->sites[w->siteCount].regY = rom16(gba, off) & 7;
	w->sites[w->siteCount].back = (uint8_t) back;
	return 6;
}

/** The places in the single sprite routine that starts at off where its height is checked and cut short. */
static void findSingles(DuoWide* w, uint32_t off) {
	struct GBA* gba = w->gba;
	for (uint32_t at = off; at < off + 0x200 && w->siteCount < MAX_SITES; at += 2) {
		uint16_t op = rom16(gba, at);
		int kind = 0;
		if (op == 0x2BF0 && at < off + 0x20) {
			kind = 9;
		} else if (op == 0x061B && rom16(gba, at + 2) == 0x0E1B && rom16(gba, at + 4) == 0x431A) {
			kind = 7;
		} else if (op == 0x3302 && rom16(gba, at + 2) == 0x7103) {
			kind = 8;
		}
		if (kind) {
			w->sites[w->siteCount].off = at;
			w->sites[w->siteCount].kind = kind;
			w->sites[w->siteCount++].skip = op;
		}
	}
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
			} else if ((op & 0xF8FF) == 0x289F && (rom16(gba, off + 2) & 0xFF00) == 0xDC00
					&& rom16(gba, off + 4) == 0x1C38 && rom16(gba, off + 6) == 0x301C && rom16(gba, off + 18) == 0x9903) {
				kind = 5; // Shadows: "y > 159: skip", with x kept on the stack
			} else if ((op & 0xF8FF) == 0x2098 && (rom16(gba, off + 2) & 0xF8FF) == 0x3020
					&& (rom16(gba, off + 4) & 0xFFC0) == 0x0040 && (rom16(gba, off + 6) & 0xFFC0) == 0x4280) {
				kind = 4; // Single sprites: x + 32 must be at most 304, then y + 32 at most 240
			}
			if (!kind && (op & 0xFFC0) == 0x4280 && (rom16(gba, off + 2) & 0xFF00) == 0xDC00
					&& (rom16(gba, off - 2) & 0xF800) == 0x4800 && (rom16(gba, off - 4) & 0xFF00) == 0xDD00
					&& literal(gba, off - 2) == 0x00DFFFFF && literal(gba, off - 8) == 0xFFE00000) {
				kind = findEffect(w, off);
			}
			if (kind) {
				w->sites[w->siteCount].off = off;
				w->sites[w->siteCount].kind = kind;
				w->sites[w->siteCount].compare = rom16(gba, off + 4);
				w->sites[w->siteCount++].skip = rom16(gba, kind >= 5 ? off : off + 2);
				if (kind == 4) {
					findSingles(w, off);
				}
			}
		}
	}
	setMargins(w, side, tall);
	aimSprites(w);
	for (int i = 0; i < w->siteCount; i++) {
		uint32_t off = w->sites[i].off;
		if (w->sites[i].kind == 3) {
			// Both checks happen in placeSprite, which also notes the full position.
			patch16(gba, off + 2, side ? 0x46C0 : w->sites[i].skip); // nop, or the original branch
			patch16(gba, off + 4, side ? 0xBE00 | SPRITE_MARK : w->sites[i].compare);
		} else if (w->sites[i].kind >= 5) {
			patch16(gba, off, side ? 0xBE00 | SPRITE_MARK : w->sites[i].skip);
		}
	}
}

/** Sets the game's limits for showing people and things to the current margins. */
static void aimSprites(DuoWide* w) {
	struct GBA* gba = w->gba;
	for (int i = 0; i < w->siteCount; i++) {
		uint32_t off = w->sites[i].off;
		switch (w->sites[i].kind) {
		case 2:
			patch32(gba, off + 8, (uint32_t) -((32 + w->top) << 16));
			patch32(gba, off + 12, ((uint32_t) (224 + w->bottom) << 16) - 1);
			// Fall through
		case 1:
			patch32(gba, off, ((uint32_t) (32 + w->left) << 16) - 1);
			patch32(gba, off + 4, ((uint32_t) (304 + w->left + w->right) << 16) - 2);
			break;
		case 4:
			patch16(gba, off, (uint16_t) ((rom16(gba, off) & 0xFF00) | (152 + (w->left + w->right) / 2)));
			patch16(gba, off + 2, (uint16_t) ((rom16(gba, off + 2) & 0xFF00) | (32 + w->left)));
			break;
		}
	}
}

// ---------------------------------------------------------------- setup

DuoWide* wide_open(struct GBA* gba, struct mCore* (*openHelper)(void*), void* with) {
	if (!gba || !gba->video.renderer) {
		return NULL;
	}
	DuoWide* w = calloc(1, sizeof(*w));
	w->gba = gba;
	w->openHelper = openHelper;
	w->openWith = with;
	w->regs = gba->memory.io;
	w->renderer = gba->video.renderer;
	w->draw = w->renderer->drawScanline;
	w->renderer->drawScanline = drawLine;
	w->breakpoint = gba->cpu->irqh.bkpt16;
	gba->cpu->irqh.bkpt16 = placeSprite;
	s_wide = w;
	return w;
}

void wide_close(DuoWide* w) {
	if (!w) {
		return;
	}
	restoreLocals(w);
	w->renderer->drawScanline = w->draw;
	w->gba->cpu->irqh.bkpt16 = w->breakpoint;
	if (w->world.helper) {
		w->world.helper->unloadROM(w->world.helper);
		w->world.helper->deinit(w->world.helper);
	}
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
	restoreLocals(w);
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
	w->localCount = 0; // the memory they were in is another now
	w->localScans = 3;
	w->localWait = 1;
	w->structAt = 0;
	w->rescanIn = 0;
	w->scanAt = 0;
	w->mode = 0;
	w->shownMode = 0;
	w->haveBlocks = false;
	w->strangeFrom = 0;
	w->haveKept = false;
	w->menu = false;
	w->plainFor = PLAIN_LONG;
	w->opening = 0;
	w->sinceScene = 1000;
	w->wipedFor = 0;
}

const uint32_t* wide_frame(DuoWide* w) {
	return w->out;
}

bool wide_plain(DuoWide* w) {
	return w && w->plainFor >= PLAIN_LONG;
}

int wide_mode(DuoWide* w) {
	return w ? w->shownMode : 0;
}

#ifdef DUO_WIDE_TEST
bool wide_test_cells(int layer, int cx, int cy, uint32_t* out) {
	const uint32_t* cells = worldChunk(s_wide, layer, cx, cy);
	if (cells) {
		memcpy(out, cells, CHUNK_CELLS * 4);
	}
	return cells != NULL;
}

void wide_test_objs(int* o) {
	memcpy(o, s_wide->objY, sizeof(s_wide->objY));
}

void wide_test_settle(int* o) {
	DuoWide* w = s_wide;
	int v[8] = {w->mode, w->opening, w->haveKept, w->keptMode, w->menu, w->plainFor, w->blackFor, w->sinceScene};
	memcpy(o, v, sizeof(v));
}

void wide_test_regs(int y, uint16_t* o) {
	memcpy(o, s_wide->lineRegs[y], sizeof(s_wide->lineRegs[y]));
}

void wide_test_lines(int bg, int from, int to, int* o) {
	for (int y = from; y < to; y++, o += 4) {
		if (y >= 0 && y < 160) {
			memcpy(o, s_wide->lineAff[y][bg], 16);
		} else {
			mapLine(s_wide, y, bg, (int32_t*) o);
		}
	}
}

// sprites on screen whose place the game didn't tell us: index, x, y, attribute 2
int wide_test_unplaced(int* o) {
	DuoWide* w = s_wide;
	const uint16_t* oam = w->gba->video.oam.raw;
	int n = 0;
	for (int i = 0; i < 128; i++) {
		uint16_t a = oam[i * 4], b = oam[i * 4 + 1], c = oam[i * 4 + 2];
		if ((a == 0xC0 && b == 0xC0 && c == 0xC0) || (a & 0x300) == 0x200) {
			continue;
		}
		bool found = false;
		for (int k = 0; k < PLACED; k++) {
			const struct Placed* p = &w->placed[k];
			found |= (uint32_t) w->gba->video.frameCounter - p->frame <= 4 && (p->x & 0x1FF) == (b & 0x1FF) && (p->y & 0xFF) == (a & 0xFF);
		}
		if (!found) {
			o[n * 4] = i;
			o[n * 4 + 1] = b & 0x1FF;
			o[n * 4 + 2] = a & 0xFF;
			o[n++ * 4 + 3] = c;
		}
	}
	return n;
}

void wide_test_margins(int* o) {
	o[0] = s_wide->left;
	o[1] = s_wide->top;
}

void wide_test_flat(int* o) {
	for (int k = 0; k < 4; k++) {
		o[k * 3] = s_wide->flat[k];
		o[k * 3 + 1] = s_wide->flatX[k];
		o[k * 3 + 2] = s_wide->flatY[k];
	}
	o[12] = s_wide->studied;
}

void wide_test_side(int k, int* out) {
	DuoWide* w = s_wide;
	for (int bg = 1; bg < 4; bg++) {
		const struct Layer* l = &w->layer[bg];
		int from = k < 2 ? w->minY : w->minX, to = k < 2 ? w->maxY : w->maxX;
		int fixed = k == 0 ? w->minX : (k == 1 ? w->maxX - 1 : (k == 2 ? w->minY : w->maxY - 1));
		for (int i = from + 4; i < to; i += 8) {
			int px = k < 2 ? fixed : i, py = k < 2 ? i : fixed;
			out[bg * 3 - 3 + tileKind(w, bg, layerX(l, px - w->camX), layerY(l, py - w->camY))]++;
		}
	}
}

void wide_test_room(int* o) {
	DuoWide* w = s_wide;
	int v[8] = {w->structAt, w->bounded, w->camX, w->minX, w->maxX, w->camY, w->minY, w->maxY};
	memcpy(o, v, sizeof(v));
	for (int b = 1; b < 4; b++) {
		struct Layer* l = &w->layer[b];
		int q[8] = {l->known, l->follows, l->x, l->y, l->offX, l->offY, l->maskX, l->maskY};
		memcpy(o + b * 8, q, sizeof(q));
	}
}

void wide_test_full(DuoWide* w, bool on) {
	w->full = on;
}
#endif
