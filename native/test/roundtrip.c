/*
 * Loads a finished library the way Java does and uses it: roundtrip <path of the library>. Runs on every system the library is for.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#define OPEN(path) ((void *)LoadLibraryA(path))
#define FIND(lib, name) ((void *)GetProcAddress((HMODULE)(lib), name))
#else
#include <dlfcn.h>
#define OPEN(path) dlopen(path, RTLD_NOW | RTLD_LOCAL)
#define FIND(lib, name) dlsym(lib, name)
#endif

#define CHECK(ok) do { if (!(ok)) { printf("FAIL line %d: %s\n", __LINE__, #ok); return 1; } checks++; } while (0)
#define MAX 1048576

static int64_t bound(int64_t n)
{
	int64_t blocks = (n + 4999) / 5000;

	return n + 5 * (blocks > 1 ? blocks : 1) + 6;
}

int main(int argc, char **argv)
{
	static const int64_t sizes[] = {0, 1, 2, 63, 255, 256, 5000, 5001, 65535, 65536, 300000, MAX};
	int checks = 0;
	void *lib = argc == 2 ? OPEN(argv[1]) : NULL;

	if (lib == NULL) {
		printf("FAIL cannot load %s\n", argc == 2 ? argv[1] : "(no path given)");
		return 1;
	}

	int32_t (*abi)(void) = (int32_t (*)(void))FIND(lib, "aegis_deflate_abi");
	int64_t (*new_c)(int32_t) = (int64_t (*)(int32_t))FIND(lib, "aegis_deflate_new_compressor");
	int64_t (*new_d)(void) = (int64_t (*)(void))FIND(lib, "aegis_deflate_new_decompressor");
	void (*free_c)(int64_t) = (void (*)(int64_t))FIND(lib, "aegis_deflate_free_compressor");
	void (*free_d)(int64_t) = (void (*)(int64_t))FIND(lib, "aegis_deflate_free_decompressor");
	int64_t (*comp)(int64_t, const void *, int64_t, void *, int64_t) =
		(int64_t (*)(int64_t, const void *, int64_t, void *, int64_t))FIND(lib, "aegis_deflate_zlib_compress");
	int64_t (*decomp)(int64_t, const void *, int64_t, void *, int64_t) =
		(int64_t (*)(int64_t, const void *, int64_t, void *, int64_t))FIND(lib, "aegis_deflate_zlib_decompress");

	CHECK(abi && new_c && new_d && free_c && free_d && comp && decomp);
	CHECK(abi() == 1);
	CHECK(FIND(lib, "libdeflate_zlib_compress") == NULL);

	unsigned char *data = malloc(MAX), *packed = malloc(bound(MAX) + 100), *back = malloc(MAX + 1);
	int64_t d = new_d();

	CHECK(data && packed && back && d != 0);
	for (int level = 0; level <= 12; level++) {
		int64_t c = new_c(level);

		CHECK(c != 0);
		for (int kind = 0; kind < 2; kind++) {
			uint32_t x = 12345;

			for (int i = 0; i < MAX; i++) {
				x = x * 1103515245u + 12345u;
				data[i] = kind || x >> 28 == 0 ? x >> 20 : "minecraft:stone[facing=north] "[i % 30];
			}
			for (size_t s = 0; s < sizeof(sizes) / sizeof(*sizes); s++) {
				int64_t n = sizes[s], size = comp(c, data, n, packed, bound(n));

				CHECK(size > 0 && size <= bound(n));
				CHECK(comp(c, data, n, back, size - 1 < MAX ? size - 1 : 0) == 0);
				memset(packed + size, 0x5A, 100);
				memset(back, 0x5A, n + 1);
				CHECK(decomp(d, packed, size + 100, back, n) == size); /* more bytes behind the stream */
				CHECK(memcmp(data, back, n) == 0 && back[n] == 0x5A);
				CHECK(decomp(d, packed, size - 1, back, n) < 0); /* missing bytes can look like a wrong length */
				CHECK(decomp(d, packed, size, back, n + 1) == -2);
				if (n > 0)
					CHECK(decomp(d, packed, size, back, n - 1) == -3);
				packed[size - 1] ^= 1;
				CHECK(decomp(d, packed, size, back, n) == -1);
			}
		}
		free_c(c);
	}
	CHECK(comp(0, data, 1, packed, 100) == -4);
	CHECK(decomp(d, data, -1, back, 1) == -4 && decomp(d, data, 1, back, -1) == -4);
	CHECK(decomp(d, NULL, 1, back, 1) == -4 && decomp(d, data, 1, NULL, 1) == -4);
	free_d(d);
	free_c(0);
	free_d(0);
	printf("PASS %d checks\n", checks);
	return 0;
}
