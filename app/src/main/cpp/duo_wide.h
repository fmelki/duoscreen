// Wider picture: draws extra columns on both sides of the GBA's 240-pixel screen.
#ifndef DUO_WIDE_H
#define DUO_WIDE_H

#include <stdbool.h>
#include <stdint.h>

#define WIDE_SIDE 22
#define WIDE_WIDTH (240 + 2 * WIDE_SIDE)
#define WIDE_HEIGHT 160

struct GBA;
typedef struct DuoWide DuoWide;

// Hooks the core's renderer. The normal 240x160 picture is left exactly as it was.
DuoWide* wide_open(struct GBA* gba);
void wide_close(DuoWide*);
void wide_set_enabled(DuoWide*, bool on);
bool wide_enabled(DuoWide*);
// Forget what was learned about the current room (after loading a state or resetting).
void wide_forget(DuoWide*);

// Builds the wide picture from the last frame. center = the core's 240x160 picture.
const uint32_t* wide_frame(DuoWide*, const uint32_t* center);
// 0 = plain black sides, 1 = town/dungeon, 2 = affine scene (world map).
int wide_mode(DuoWide*);

#ifdef DUO_WIDE_TEST
void wide_test_full(DuoWide*, bool on); // draw the middle with our own code too, to compare with the core
#endif

#endif
