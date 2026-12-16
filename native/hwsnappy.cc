// The one exported symbol: raw-block decompression into a caller-sized buffer. Returns 0 on
// success, 1 when the block is corrupt or does not decode to exactly out_len bytes.
//
// The library links no C++ runtime, so a build from a recent distribution loads on older ones too:
// the decompression path needs only the runtime functions defined below, and libc.
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include "snappy.h"

extern "C" __attribute__((visibility("default")))
int hw_snappy_decompress(const char* in, size_t in_len, char* out, size_t out_len) {
  size_t n;
  if (!snappy::GetUncompressedLength(in, in_len, &n) || n != out_len) {
    return 1;
  }
  return snappy::RawUncompress(in, in_len, out) ? 0 : 1;
}

// Itanium C++ ABI guards for Snappy's one function-local static initialised at run time.
// Byte 0 of the guard: initialised. Byte 1: initialisation in progress.
extern "C" __attribute__((visibility("hidden"))) int __cxa_guard_acquire(int64_t* guard) {
  unsigned char* g = reinterpret_cast<unsigned char*>(guard);
  for (;;) {
    if (__atomic_load_n(&g[0], __ATOMIC_ACQUIRE)) {
      return 0;
    }
    if (!__atomic_exchange_n(&g[1], 1, __ATOMIC_ACQUIRE)) {
      if (__atomic_load_n(&g[0], __ATOMIC_ACQUIRE)) {
        __atomic_store_n(&g[1], 0, __ATOMIC_RELEASE);
        return 0;
      }
      return 1;
    }
  }
}

extern "C" __attribute__((visibility("hidden"))) void __cxa_guard_release(int64_t* guard) {
  unsigned char* g = reinterpret_cast<unsigned char*>(guard);
  __atomic_store_n(&g[0], 1, __ATOMIC_RELEASE);
  __atomic_store_n(&g[1], 0, __ATOMIC_RELEASE);
}

extern "C" __attribute__((visibility("hidden"))) void __cxa_guard_abort(int64_t* guard) {
  __atomic_store_n(&reinterpret_cast<unsigned char*>(guard)[1], 0, __ATOMIC_RELEASE);
}

// Referenced from virtual destructors that the decompression path never runs.
void operator delete(void* p, size_t) noexcept {
  std::free(p);
}
void operator delete(void* p) noexcept {
  std::free(p);
}
