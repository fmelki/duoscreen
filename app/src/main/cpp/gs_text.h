#ifndef GS_TEXT_H
#define GS_TEXT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct GsText GsText;

// Finds the text tables in a Golden Sun ROM image. Returns NULL if they aren't found.
// The ROM buffer must stay valid while the decoder is open.
GsText* gs_text_open(const uint8_t* rom, size_t size);
void gs_text_close(GsText*);

// Decodes string `index` as printable ASCII into out. Returns its length, or -1 on failure.
int gs_text_get(GsText*, int index, char* out, size_t outSize);

// Finds the game's menu lettering. For each of the letters from the space (32) up to 255, out gets eight rows of
// pixels (bit 0 = leftmost) and then the letter's width. Returns false if there's none like that in the ROM.
#define GS_FONT_LETTERS 224
bool gs_text_font(GsText*, uint8_t* out);

#endif
