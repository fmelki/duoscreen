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

#ifdef DUO_WIDE_TEST
void wide_test_full(DuoWide*, bool on); // draw the middle with our own code too, to compare with the core
#endif

#endif
