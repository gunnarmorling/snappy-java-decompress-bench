// The one exported symbol: raw-block decompression into a caller-sized buffer. Returns 0 on
// success, 1 when the block is corrupt or does not decode to exactly out_len bytes.
#include <cstddef>
#include "snappy.h"

extern "C" __attribute__((visibility("default")))
int hw_snappy_decompress(const char* in, size_t in_len, char* out, size_t out_len) {
  size_t n;
  if (!snappy::GetUncompressedLength(in, in_len, &n) || n != out_len) {
    return 1;
  }
  return snappy::RawUncompress(in, in_len, out) ? 0 : 1;
}
