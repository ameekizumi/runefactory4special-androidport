// Finds where the SquashFS reader and the file on disk first differ.
//   cc ... -o sqfs_cmp tests/sqfs_cmp.cpp runtime/sqfs.cpp ...zstd objects... -lz
//   sqfs_cmp <image> <reference folder> <relative path> [start offset] [length]
#include "../runtime/sqfs.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <unistd.h>
#include <vector>

int main(int argc, char** argv) {
  if (argc < 4) { fprintf(stderr, "usage: %s <image> <folder> <relpath> [start] [length]\n", argv[0]); return 2; }
  std::string err;
  if (!sqfs::mount(argv[1], err)) { fprintf(stderr, "mount: %s\n", err.c_str()); return 1; }
  std::string rel = argv[3];
  std::string ref = std::string(argv[2]) + "/" + rel;
  sqfs::File* f = sqfs::open(rel);
  if (!f) { fprintf(stderr, "open: %s\n", sqfs::lastError().c_str()); return 1; }
  int fd = open(ref.c_str(), O_RDONLY);
  if (fd < 0) { fprintf(stderr, "cannot open %s\n", ref.c_str()); return 1; }
  uint64_t fsz = sqfs::size(f);
  uint64_t start = argc > 4 ? strtoull(argv[4], nullptr, 0) : 0;
  uint64_t len = argc > 5 ? strtoull(argv[5], nullptr, 0) : fsz - start;
  if (start >= fsz) return 0;
  len = std::min(len, fsz - start);
  const uint64_t CH = 1 << 20;
  std::vector<uint8_t> a(CH), b(CH);
  uint64_t pos = start, printed = 0;
  while (pos < start + len) {
    uint64_t want = std::min(CH, start + len - pos);
    uint64_t got = sqfs::read(f, pos, a.data(), want);
    ssize_t r2 = pread(fd, b.data(), want, (off_t)pos);
    if (got != want || r2 != (ssize_t)want) { printf("size mismatch at %llu: got %llu want %llu disk %zd\n", (unsigned long long)pos, (unsigned long long)got, (unsigned long long)want, r2); return 1; }
    if (memcmp(a.data(), b.data(), want)) {
      for (uint64_t i = 0; i < want; i++) if (a[i] != b[i]) {
        printf("first difference at %llu (block %llu, in block %llu): image %02x disk %02x\n", (unsigned long long)(pos + i), (unsigned long long)((pos + i) / sqfs::blockSize()), (unsigned long long)((pos + i) % sqfs::blockSize()), a[i], b[i]);
        printf("image bytes: "); for (uint64_t j = i; j < std::min(i + 16, want); j++) printf("%02x ", a[j]); printf("\n");
        printf("disk  bytes: "); for (uint64_t j = i; j < std::min(i + 16, want); j++) printf("%02x ", b[j]); printf("\n");
        return 1;
      }
    }
    pos += want;
    if (pos >= start + len) break;
  }
  printf("no difference in %llu bytes from %llu (file size %llu)\n", (unsigned long long)len, (unsigned long long)start, (unsigned long long)fsz);
  return 0;
}
