// Wider picture: draws extra columns and rows around the GBA's 240x160 screen.
#ifndef DUO_WIDE_H
#define DUO_WIDE_H

#include <stdbool.h>
#include <stdint.h>

#define WIDE_MAX_SIDE 96
#define WIDE_MAX_TALL 40

struct GBA;
struct mCore;
typedef struct DuoWide DuoWide;

// Hooks the core's renderer. The normal 240x160 picture is left exactly as it was.
// openHelper starts a second console with the same game, used to unpack parts of the world map.
DuoWide* wide_open(struct GBA* gba, struct mCore* (*openHelper)(void*), void* with);
void wide_close(DuoWide*);
// How many columns to add on each side and rows above and below. 0, 0 = off.
void wide_set_size(DuoWide*, int side, int tall);
bool wide_enabled(DuoWide*);
int wide_side(DuoWide*);
int wide_tall(DuoWide*);
// Frames that won't be shown (fast forward) can skip the extra drawing.
void wide_set_skip(DuoWide*, bool skip);
// Forget what was learned about the current room (after loading a state or resetting).
void wide_forget(DuoWide*);

// The last drawn frame: (240 + 2 * side) x (160 + 2 * tall).
const uint32_t* wide_frame(DuoWide*);
// 0 = plain black surroundings, 1 = town/dungeon, 2 = world map, 3 = battle.
int wide_mode(DuoWide*);
// True on screens with no scenery to extend (intro, title, file menus): room to show the game itself bigger.
bool wide_plain(DuoWide*);

// The world map, for drawing it on the second screen. Positions are in map pixels (8192 x 8192).
// Fills in x, y and a number that changes when the map does. False when the world map isn't on screen.
bool wide_world_state(DuoWide*, int32_t out[4]);
// One of 32 rows of the whole world at 1024x1024: writes 1024x32 pixels.
bool wide_world_row(DuoWide*, int row, uint32_t* out);
// A piece of the world in full detail, taking every step-th pixel from (x, y) on.
bool wide_world_view(DuoWide*, int x, int y, int step, int width, int height, uint32_t* out);

// Around writing a save state: takes our marks out of the game's memory, and puts them back.
void wide_before_save(DuoWide*);
void wide_after_save(DuoWide*);

#ifdef DUO_WIDE_TEST
void wide_test_full(DuoWide*, bool on); // draw the middle with our own code too, to compare with the core
#endif

#endif
