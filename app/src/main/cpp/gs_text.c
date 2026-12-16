// Golden Sun text decoder: reads strings (such as Psynergy names) out of the user's own ROM.
// The format is a Huffman code with one tree per previous character; see
// https://github.com/romhack/GoldenSunCompression for the reference implementation.
#include "gs_text.h"

#include <stdlib.h>
#include <string.h>

#define MAX_TREES 512

typedef struct {
	int count;      // number of nodes
	int16_t* left;  // child indices, -1 for leaves
	int16_t* right;
	int16_t* value; // character code at leaves
} Tree;

struct GsText {
	const uint8_t* rom;
	size_t size;
	uint32_t treesStart;
	uint32_t treeTable;
	int treeCount;
	uint32_t textTable;
	Tree* trees[MAX_TREES];
	bool tried[MAX_TREES];
};

static uint32_t rd32(const uint8_t* rom, size_t size, uint32_t off) {
	if (off + 4 > size) {
		return 0;
	}
	return rom[off] | (rom[off + 1] << 8) | (rom[off + 2] << 16) | ((uint32_t) rom[off + 3] << 24);
}

static uint16_t rd16(const uint8_t* rom, size_t size, uint32_t off) {
	if (off + 2 > size) {
		return 0;
	}
	return rom[off] | (rom[off + 1] << 8);
}

static bool romPtr(uint32_t v, size_t size, uint32_t* off) {
	if (v < 0x08000000 || v >= 0x08000000 + size) {
		return false;
	}
	*off = v & 0x07FFFFFF;
	return true;
}

static void freeTree(Tree* t) {
	if (!t) {
		return;
	}
	free(t->left);
	free(t->right);
	free(t->value);
	free(t);
}

// Builds the tree whose shape bitstream starts at `at`; its character table is stored backwards just before it.
static Tree* buildTree(const uint8_t* rom, size_t size, uint32_t at) {
	int cap = 1024;
	Tree* t = calloc(1, sizeof(*t));
	t->left = malloc(cap * sizeof(int16_t));
	t->right = malloc(cap * sizeof(int16_t));
	t->value = malloc(cap * sizeof(int16_t));
	int stack[1024];
	int sp = 0;
	uint32_t bit = 0;
	int leaves = 0;
	// Pre-order: 0 = inner node (left subtree then right), 1 = leaf.
	int root = -1;
	do {
		uint32_t byte = at + (bit >> 3);
		if (byte >= size || t->count >= cap) {
			freeTree(t);
			return NULL;
		}
		int b = (rom[byte] >> (bit & 7)) & 1;
		bit++;
		int node = t->count++;
		t->left[node] = -1;
		t->right[node] = -1;
		t->value[node] = 0;
		if (root < 0) {
			root = node;
		} else {
			int parent = stack[sp - 1];
			if (t->left[parent] < 0) {
				t->left[parent] = (int16_t) node;
			} else {
				t->right[parent] = (int16_t) node;
				sp--;
			}
		}
		if (b) {
			// Leaf: look up its character in the 12-bit table stored backwards before the tree.
			int i = leaves++;
			uint32_t base = (uint32_t) (i / 2) * 3;
			if (at < base + 3) {
				freeTree(t);
				return NULL;
			}
			uint8_t r0 = rom[at - 1 - base];
			uint8_t r1 = rom[at - 2 - base];
			uint8_t r2 = rom[at - 3 - base];
			t->value[node] = (i & 1) ? (int16_t) (((r1 & 0x0F) << 8) | r2) : (int16_t) ((r0 << 4) | (r1 >> 4));
			// Pop finished parents (those with both children set).
		} else {
			if (sp >= 1024) {
				freeTree(t);
				return NULL;
			}
			stack[sp++] = node;
		}
		// A node whose right child was just filled is complete; keep popping until a parent needs a right child.
		while (sp > 0 && t->right[stack[sp - 1]] >= 0) {
			sp--;
		}
	} while (sp > 0);
	return t;
}

static Tree* treeFor(GsText* g, int c) {
	if (c < 0 || c >= g->treeCount || c >= MAX_TREES) {
		return NULL;
	}
	if (!g->tried[c]) {
		g->tried[c] = true;
		uint16_t rel = rd16(g->rom, g->size, g->treeTable + 2 * c);
		if (rel != 0x8000) {
			g->trees[c] = buildTree(g->rom, g->size, g->treesStart + rel);
		}
	}
	return g->trees[c];
}

GsText* gs_text_open(const uint8_t* rom, size_t size) {
	// Find the pair of pointers (trees, tree offset table) that sits right before the text blocks,
	// then the text pointer table whose first entry points just past that pair.
	for (uint32_t p = 0x100; p + 8 <= size; p += 4) {
		uint32_t treesStart, treeTable;
		if (!romPtr(rd32(rom, size, p), size, &treesStart) || !romPtr(rd32(rom, size, p + 4), size, &treeTable)) {
			continue;
		}
		if (!(treesStart < treeTable && treeTable < p)) {
			continue;
		}
		uint32_t span = p - treeTable;
		if (span & 1 || span < 64 || span > 2 * MAX_TREES) {
			continue;
		}
		// Look for the text table: a pointer to p + 8.
		uint32_t want = 0x08000000 + p + 8;
		for (uint32_t q = 0x100; q + 8 <= size; q += 4) {
			if (rd32(rom, size, q) != want) {
				continue;
			}
			uint32_t lengths;
			if (!romPtr(rd32(rom, size, q + 4), size, &lengths)) {
				continue;
			}
			GsText* g = calloc(1, sizeof(*g));
			g->rom = rom;
			g->size = size;
			g->treesStart = treesStart;
			g->treeTable = treeTable;
			g->treeCount = (int) (span / 2);
			g->textTable = q;
			// Sanity check: string 0 must decode to something.
			char buf[64];
			if (gs_text_get(g, 0, buf, sizeof(buf)) >= 0 && treeFor(g, 0)) {
				return g;
			}
			gs_text_close(g);
		}
	}
	return NULL;
}

void gs_text_close(GsText* g) {
	if (!g) {
		return;
	}
	for (int i = 0; i < MAX_TREES; i++) {
		freeTree(g->trees[i]);
	}
	free(g);
}

int gs_text_get(GsText* g, int index, char* out, size_t outSize) {
	if (!g || index < 0 || outSize == 0) {
		return -1;
	}
	uint32_t entry = g->textTable + (uint32_t) (index / 256) * 8;
	uint32_t start, lengths;
	if (!romPtr(rd32(g->rom, g->size, entry), g->size, &start)
			|| !romPtr(rd32(g->rom, g->size, entry + 4), g->size, &lengths)) {
		return -1;
	}
	uint32_t off = start;
	for (int k = 0; k < index % 256; k++) {
		if (lengths + k >= g->size) {
			return -1;
		}
		off += g->rom[lengths + k];
	}
	size_t len = 0;
	int prev = 0;
	uint32_t bit = 0;
	for (int guard = 0; guard < 4096; guard++) {
		Tree* t = treeFor(g, prev);
		if (!t) {
			return -1;
		}
		int node = 0;
		while (t->left[node] >= 0) {
			uint32_t byte = off + (bit >> 3);
			if (byte >= g->size) {
				return -1;
			}
			int b = (g->rom[byte] >> (bit & 7)) & 1;
			bit++;
			node = b ? t->right[node] : t->left[node];
			if (node < 0) {
				return -1;
			}
		}
		int c = t->value[node];
		if (c == 0) {
			break;
		}
		if (c >= 0x20 && c < 0x7F && len + 1 < outSize) {
			out[len++] = (char) c;
		}
		prev = c;
	}
	out[len] = 0;
	return (int) len;
}
