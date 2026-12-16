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

#endif
