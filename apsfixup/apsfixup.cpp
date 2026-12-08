// libapsfixup.so — runtime fix for the dodge APS turbo P010 chroma / green-frame bug.
//
// Root cause: the port's gralloc reports a wrong plane layout for the 12.5MP P010
// capture output, so ArcSoft/Algo compute a garbage chroma pointer, a zero chroma
// stride, and run p010LSB2MSBNeon with an uninitialized source stride.
//
// Corrections (same arithmetic as docs/frida/op_chroma_repair.js):
//   (1) At every ARC_Turbo_*_Process entry: plane[1] = luma + Ysize (2/3 of the
//       mapping), pitch[1] = pitch[0].
//   (2) p010LSB2MSBNeon: set w5 so w4*w5*1.5 == buffer (full Y+UV).
//
// GOT redirection only -- no code patching, no execmem/execmod.
// All buffer rewrites are skipped on APS's Java HEIF route (see fix_on()).
//
// Durable across firmware bumps:
//   * JUMP_SLOT offsets are discovered by walking the in-memory ELF (dynsym +
//     JMPREL). No pinned BuildId / P010_FUNC_OFF / DLSYM_GOT_OFF.
//   * wrap_dlsym interposes ARC_Turbo_RAW/HDR/HDR_Bokeh and ARC_DCIR_Process
//     (portrait dual-cam stills). A.01+ routes stills through TURBOHDR;
//     hooking only RAW left those frames uncorrected (OpenCL then ION-failed
//     and the JPEG was green).
//   * RAW_Bokeh is wrapped for chroma repair, but TFRSN is bypassed while it
//     is loaded so close-up fusion cannot wedge DeferJob / CapThread.
//   * Portrait stills have main+aux snapshot planes in one struct. Do not
//     treat a live aux Y pointer as UV or the JPEG flickers blue/green.
//   * Unknown ARC_Turbo_*_Process names are passed through. Aliasing them
//     onto the HDR trampoline overwrote aps_real_hdr.
//   * A first-try GOT miss is retried, not latched as "blob drift". BIND_NOW
//     may not have filled the slot yet when our constructor runs.
//
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <inttypes.h>
#include <link.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <jpeglib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <time.h>
#include <unistd.h>

#include <string>
#include <vector>

#define TAG "apsfixup"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#ifndef R_AARCH64_JUMP_SLOT
#define R_AARCH64_JUMP_SLOT 1026
#endif

static const uint64_t MIN_SNAPSHOT = 0x400000;

// One /proc/self/maps read costs ~9 ms in the camera (~6k mappings) and holds
// mmap_lock. The Quick JPEG walks look up ~1000 pointers per encode, which
// stalled APS's quick thread 5-14 s per shot. Hooks read maps once instead.
struct MapRange {
    uint64_t lo, hi;
    char perms[5];
};

static __thread std::vector<MapRange>* g_maps_snap = nullptr;

static uint64_t hexval(char c) {
    return c <= '9' ? c - '0' : (c & 0xDF) - 'A' + 10;
}

static bool maps_snap_read(std::vector<MapRange>* out) {
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[8192];
    ssize_t bytes;
    MapRange r{};
    int state = 0, pn = 0;
    while ((bytes = read(fd, buf, sizeof(buf))) > 0) {
        for (ssize_t i = 0; i < bytes; i++) {
            char c = buf[i];
            if (state == 0) {
                if (c == '-') state = 1;
                else r.lo = (r.lo << 4) | hexval(c);
            } else if (state == 1) {
                if (c == ' ') {
                    state = 2;
                    pn = 0;
                } else {
                    r.hi = (r.hi << 4) | hexval(c);
                }
            } else if (state == 2) {
                r.perms[pn++] = c;
                if (pn == 4) {
                    out->push_back(r);
                    state = 3;
                }
            } else if (c == '\n') {
                state = 0;
                r = MapRange{};
            }
        }
    }
    close(fd);
    return !out->empty();
}

// Maps are sorted and disjoint: first range ending past addr.
static bool maps_snap_find(const std::vector<MapRange>& v, uint64_t addr, uint64_t* out_base,
                           uint64_t* out_size, char* out_perms) {
    size_t lo = 0, hi = v.size();
    while (lo < hi) {
        size_t mid = lo + (hi - lo) / 2;
        if (v[mid].hi <= addr) lo = mid + 1;
        else hi = mid;
    }
    if (lo == v.size() || addr < v[lo].lo) return false;
    *out_base = v[lo].lo;
    *out_size = v[lo].hi - v[lo].lo;
    if (out_perms) memcpy(out_perms, v[lo].perms, 5);
    return true;
}

// range_of*() answers from this thread's snapshot while one is in scope.
// Staleness is covered by QJ_GUARDED, as with a per-lookup read.
class MapsSnapScope {
  public:
    MapsSnapScope() {
        if (g_maps_snap) return;
        snap_.reserve(8192);
        if (maps_snap_read(&snap_)) {
            g_maps_snap = &snap_;
            owner_ = true;
        }
    }
    ~MapsSnapScope() {
        if (owner_) g_maps_snap = nullptr;
    }
    MapsSnapScope(const MapsSnapScope&) = delete;
    MapsSnapScope& operator=(const MapsSnapScope&) = delete;

  private:
    std::vector<MapRange> snap_;
    bool owner_ = false;
};

static bool range_of_perms(uint64_t addr, uint64_t* out_base, uint64_t* out_size,
                           char* out_perms) {
    if (g_maps_snap) return maps_snap_find(*g_maps_snap, addr, out_base, out_size, out_perms);
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;

    char buf[8192];
    ssize_t bytes;
    uint64_t lo = 0, hi = 0;
    int state = 0;
    char perms[5] = {0};
    int pn = 0;

    while ((bytes = read(fd, buf, sizeof(buf))) > 0) {
        for (ssize_t i = 0; i < bytes; i++) {
            char c = buf[i];
            if (state == 0) {
                if (c == '-') state = 1;
                else lo = (lo << 4) | (c <= '9' ? c - '0' : (c & 0xDF) - 'A' + 10);
            } else if (state == 1) {
                if (c == ' ') {
                    if (addr >= lo && addr < hi) {
                        state = 3;
                        pn = 0;
                    } else {
                        state = 2;
                    }
                } else {
                    hi = (hi << 4) | (c <= '9' ? c - '0' : (c & 0xDF) - 'A' + 10);
                }
            } else if (state == 2) {
                if (c == '\n') {
                    state = 0;
                    lo = 0;
                    hi = 0;
                }
            } else {
                perms[pn++] = c;
                if (pn == 4) {
                    *out_base = lo;
                    *out_size = hi - lo;
                    if (out_perms) memcpy(out_perms, perms, 5);
                    close(fd);
                    return true;
                }
            }
        }
    }
    close(fd);
    return false;
}

static bool range_of(uint64_t addr, uint64_t* out_base, uint64_t* out_size) {
    return range_of_perms(addr, out_base, out_size, nullptr);
}

static bool module_base(const char* name, uint64_t* out_base) {
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return false;
    char line[512];
    uint64_t best = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, name)) {
            uint64_t lo;
            if (sscanf(line, "%" SCNx64, &lo) == 1)
                if (best == 0 || lo < best) best = lo;
        }
    }
    fclose(f);
    if (best) {
        *out_base = best;
        return true;
    }
    return false;
}

static bool got_redirect(uint64_t slot, void* newval, void** old) {
    void** got = (void**)slot;
    uintptr_t page = slot & ~(uintptr_t)0xfff;
    if (mprotect((void*)page, 0x1000, PROT_READ | PROT_WRITE) != 0) {
        LOGW("mprotect GOT %p failed", (void*)slot);
        return false;
    }
    if (old) *old = *got;
    *got = newval;
    mprotect((void*)page, 0x1000, PROT_READ);
    return true;
}

static bool plane_ok(uint64_t v, uint64_t* base, uint64_t* avail) {
    uint64_t b, s;
    if (!v || !range_of(v, &b, &s)) return false;
    uint64_t a = (b + s) - v;
    if (a < MIN_SNAPSHOT) return false;
    if (base) *base = b;
    if (avail) *avail = a;
    return true;
}

static int g_dumped = 0;
static void dump_struct_once(uint8_t* b, uint64_t lim) {
    if (g_dumped >= 3) return;
    g_dumped++;
    for (uint64_t off = 0; off < 0x80 && (uint64_t)(b + off + 8) <= lim; off += 8) {
        uint64_t v = *(uint64_t*)(b + off), vb, vs;
        if (range_of(v, &vb, &vs))
            LOGI("struct +0x%02x = 0x%016llx  [mapped base=0x%llx size=0x%llx avail=0x%llx]",
                 (unsigned)off, (unsigned long long)v, (unsigned long long)vb,
                 (unsigned long long)vs, (unsigned long long)((vb + vs) - v));
        else
            LOGI("struct +0x%02x = 0x%016llx", (unsigned)off, (unsigned long long)v);
    }
}

// The buffer rewrites were tuned on APS's dlsym HEIF/buffer route and misfire on
// stock's Java route (g_HeifWinBufReflectJavaFlag set), so they only run on the
// dlsym route. The Quick JPEG un-swap and the HEIF result label are needed on
// the Java route too; the ref bitmap chroma fix only on the Java route.
// debug.apsfixup.<name>=1/0 forces one on or off.
static bool fix_on(const char* name) {
    char key[PROP_NAME_MAX], v[PROP_VALUE_MAX] = "";
    snprintf(key, sizeof(key), "debug.apsfixup.%s", name);
    if (__system_property_get(key, v) > 0) return v[0] == '1';
    static const uint8_t* java_flag = nullptr;
    if (!java_flag) {
        void* h = dlopen("libAlgoProcess.so", RTLD_NOLOAD);
        if (h) java_flag = (const uint8_t*)dlsym(h, "g_HeifWinBufReflectJavaFlag");
    }
    int java = java_flag && *java_flag;
    static int logged = -1;
    if (logged != java) {
        logged = java;
        LOGI("APS route: %s, buffer rewrites %s", java ? "java" : "dlsym",
             java ? "off except qj" : "on");
    }
    if (!strcmp(name, "qj") || !strcmp(name, "heiftype")) return true;
    if (!strcmp(name, "rgbuv")) return java;
    return !java;
}

// cmd-jni's dlsym-route readers look HEIF params up by the names from before
// libAlgoProcess added _BASIC_, so every lookup misses: 0x0 geometry, no fd,
// JPEG bytes in the .heic. Retry those misses under the new name rather than
// renaming the map: convertNMap2JMap turns the same map back into Java by key
// name, and an old-style _BYTEARRAY_ key makes it DeleteLocalRef the raw plane
// pointer, which ART aborts on.
//
// The 3A debug pair is left out on purpose. cmd-jni hands heifProcess the map
// string's own buffer and heifProcess free()s it; a miss gives NULL/0, which it
// skips.
static const char* const kHeifKeys[][2] = {
    {"attachBufQParam_consumerPtr_LONG_", "attachBufQParam_consumerPtr_LONG_BASIC_"},
    {"attachBufQParam_imageBuffer_LONG_", "attachBufQParam_imageBuffer_LONG_BASIC_"},
    {"exifData_bufferPlanesColstride_INT_", "exifData_bufferPlanesColstride_INT_BASIC_"},
    {"exifData_bufferPlanesData_BYTEARRAY_", "exifData_bufferPlanesData_BYTE_BASIC_ARRAY_"},
    {"exifData_bufferPlanesHeight_INT_", "exifData_bufferPlanesHeight_INT_BASIC_"},
    {"exifData_bufferPlanesRowstride_INT_", "exifData_bufferPlanesRowstride_INT_BASIC_"},
    {"exifData_bufferPlanesWidth_INT_", "exifData_bufferPlanesWidth_INT_BASIC_"},
    {"exifData_callBackImgHeifExifBuffer_STRING_",
     "exifData_callBackImgHeifExifBuffer_STRING_BASIC_"},
    {"exifData_callBackImgHeifExifSize_INT_", "exifData_callBackImgHeifExifSize_INT_BASIC_"},
    {"exifData_callBackImgHeifFd_INT_", "exifData_callBackImgHeifFd_INT_BASIC_"},
    {"exifData_callBackImgRotation_INT_", "exifData_callBackImgRotation_INT_BASIC_"},
    {"exifData_heifEncodeFormat_INT_", "exifData_heifEncodeFormat_INT_BASIC_"},
};

// std::map<std::string, std::vector<std::string>>::find in cmd-jni (NDK libc++,
// same layout as ours). Returns the iterator's node pointer.
typedef void* (*mapfind_t)(void* tree, const std::string* key);
static mapfind_t g_real_mapfind = nullptr;
static int g_mapfind_logged = 0;

static void* wrap_mapfind(void* tree, const std::string* key) {
    void* it = g_real_mapfind(tree, key);
    // libc++ __tree: the end node sits right after __begin_node_.
    if (it != (char*)tree + sizeof(void*)) return it;
    for (const auto& k : kHeifKeys) {
        if (*key != k[0]) continue;
        if (!fix_on("heifkeys")) return it;
        std::string alt(k[1]);
        void* hit = g_real_mapfind(tree, &alt);
        if (g_mapfind_logged < 24) {
            g_mapfind_logged++;
            LOGI("heif key %s -> %s", k[0], hit != it ? "_BASIC_" : "missing");
        }
        return hit;
    }
    return it;
}

// Portrait dual-cam stills put main Y and aux Y next to each other, both
// live 4MB+ mappings. Treating the aux pointer as UV (the photo-mode
// green-frame heuristic) smashes disparity and the JPEG comes out blue
// or green at random, depending on which pair the scan hit first.
//
// Only rewrite UV when it is not itself a second snapshot plane. Pick the
// largest live plane as luma so we don't "repair" the UV half (avail ~1/3)
// as if it were Y.
static void repair_struct(void* p) {
    if (!p) return;
    uint64_t mb, ms;
    if (!range_of((uint64_t)p, &mb, &ms)) return;
    uint8_t* b = (uint8_t*)p;
    uint64_t lim = mb + ms;
    dump_struct_once(b, lim);

    int best_off = -1;
    uint64_t best_luma = 0, best_lb = 0, best_avail = 0;
    for (int off = 0; off + 16 <= 0x80 && (uint64_t)(b + off + 16) <= lim; off += 8) {
        uint64_t luma = *(uint64_t*)(b + off);
        uint64_t lb, avail;
        if (!plane_ok(luma, &lb, &avail)) continue;
        if (avail > best_avail) {
            best_avail = avail;
            best_luma = luma;
            best_lb = lb;
            best_off = off;
        }
    }
    if (best_off < 0) return;

    uint64_t chroma = *(uint64_t*)(b + best_off + 8);
    if (chroma && chroma < 0x10000ull && best_off < 0x20) return;

    uint64_t ysize = (best_avail * 2 / 3) & ~0xfffULL;
    uint64_t expected = best_luma + ysize;

    uint64_t cb, cavail;
    if (chroma && plane_ok(chroma, &cb, &cavail)) {
        if (cb != best_lb) {
            // Different mapping. A real aux/stereo plane sits at the start
            // of its own dmabuf and is about the same size as luma. Garbage
            // UV from the P010 bug is a random offset into a huge ION.
            uint64_t chroma_off = chroma - cb;
            uint64_t lo = best_avail < cavail ? best_avail : cavail;
            uint64_t hi = best_avail < cavail ? cavail : best_avail;
            if (chroma_off < 0x2000 && lo > 0 && hi / lo <= 2) return;
        } else {
            int64_t d = (int64_t)chroma - (int64_t)expected;
            if (d < 0) d = -d;
            if (d < 0x2000) {
                // Already at the 4:2:0 plane. Still fix a zero chroma pitch.
                if ((uint64_t)(b + best_off + 0x28) <= lim) {
                    uint32_t yp = *(uint32_t*)(b + best_off + 0x20);
                    uint32_t cp = *(uint32_t*)(b + best_off + 0x24);
                    if (yp >= 256 && yp <= 16384 && cp == 0)
                        *(uint32_t*)(b + best_off + 0x24) = yp;
                }
                return;
            }
        }
    }

    *(uint64_t*)(b + best_off + 8) = expected;
    uint32_t yp = 0;
    if ((uint64_t)(b + best_off + 0x28) <= lim) {
        yp = *(uint32_t*)(b + best_off + 0x20);
        uint32_t cp = *(uint32_t*)(b + best_off + 0x24);
        if (yp >= 256 && yp <= 16384 && (cp == 0 || cp != yp))
            *(uint32_t*)(b + best_off + 0x24) = yp;
    }
    LOGI("chroma fix @+0x%x: luma=%p chroma=%p -> %p (avail=0x%llx ysize=0x%llx pitch=%u)",
         best_off, (void*)best_luma, (void*)chroma, (void*)expected,
         (unsigned long long)best_avail, (unsigned long long)ysize, yp);
}

extern "C" __attribute__((visibility("hidden"))) void aps_repair_structs(void* a1, void* a2,
                                                                        void* a3, void* a4) {
    if (!fix_on("chroma")) return;
    repair_struct(a1);
    repair_struct(a2);
    repair_struct(a3);
    repair_struct(a4);
}

// In-camera review / Quick JPEG is a 960x1280 buffer with Cb/Cr swapped vs the
// APS final on *photo* mode. Portrait stills do not have that swap: after the
// chroma repair the Quick JPEG is already correct, so swapping it makes the
// in-app thumbnail (and the shutter flash) look wrong while Gallery, which
// reads the APS JPEG, looks fine. Skip the swap for a few seconds after a
// bokeh/DCIR still.
static uint64_t g_portrait_until_ns = 0;

static uint64_t aps_now_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

extern "C" void aps_mark_portrait() {
    g_portrait_until_ns = aps_now_ns() + 4000000000ull;
    LOGI("portrait still: bokeh/DCIR seen");
}

// Portrait needs the swap too. The skip was written while the scan was still
// swapping every same-sized mapping, so what it measured was the carpet-bomb,
// not this buffer -- with the swap gated off, portrait comes out tinted.
// Kept as a marker only; g_portrait_until_ns still drives the logs.
static bool qj_skip_portrait() {
    return false;
}

// Each ARC_Turbo_*_Process keeps its own real pointer + trampoline so RAW and
// HDR can be live at the same time. The trampoline is naked asm because these
// functions take x0-x7 plus stack args -- a C wrapper would drop the stack.
#define ARC_TRAMP(tag)                                                            \
    extern "C" __attribute__((visibility("hidden"))) void* aps_real_##tag;        \
    extern "C" void wrap_arc_##tag();                                             \
    __asm__(                                                                      \
        "    .text\n"                                                             \
        "    .balign 4\n"                                                         \
        "    .global wrap_arc_" #tag "\n"                                         \
        "    .type wrap_arc_" #tag ", %function\n"                                \
        "wrap_arc_" #tag ":\n"                                                    \
        "    stp x29, x30, [sp, #-0x60]!\n"                                       \
        "    mov x29, sp\n"                                                       \
        "    stp x0, x1, [sp, #0x10]\n"                                           \
        "    stp x2, x3, [sp, #0x20]\n"                                           \
        "    stp x4, x5, [sp, #0x30]\n"                                           \
        "    stp x6, x7, [sp, #0x40]\n"                                           \
        "    str x8, [sp, #0x50]\n"                                               \
        "    ldr x0, [sp, #0x18]\n"                                               \
        "    ldr x1, [sp, #0x20]\n"                                               \
        "    ldr x2, [sp, #0x28]\n"                                               \
        "    ldr x3, [sp, #0x30]\n"                                               \
        "    bl  aps_repair_structs\n"                                            \
        "    ldp x0, x1, [sp, #0x10]\n"                                           \
        "    ldp x2, x3, [sp, #0x20]\n"                                           \
        "    ldp x4, x5, [sp, #0x30]\n"                                           \
        "    ldp x6, x7, [sp, #0x40]\n"                                           \
        "    ldr x8, [sp, #0x50]\n"                                               \
        "    ldp x29, x30, [sp], #0x60\n"                                         \
        "    adrp x16, aps_real_" #tag "\n"                                       \
        "    add  x16, x16, #:lo12:aps_real_" #tag "\n"                           \
        "    ldr  x16, [x16]\n"                                                   \
        "    br   x16\n");

#define ARC_TRAMP_PORTRAIT(tag)                                                   \
    extern "C" __attribute__((visibility("hidden"))) void* aps_real_##tag;        \
    extern "C" void wrap_arc_##tag();                                             \
    __asm__(                                                                      \
        "    .text\n"                                                             \
        "    .balign 4\n"                                                         \
        "    .global wrap_arc_" #tag "\n"                                         \
        "    .type wrap_arc_" #tag ", %function\n"                                \
        "wrap_arc_" #tag ":\n"                                                    \
        "    stp x29, x30, [sp, #-0x60]!\n"                                       \
        "    mov x29, sp\n"                                                       \
        "    stp x0, x1, [sp, #0x10]\n"                                           \
        "    stp x2, x3, [sp, #0x20]\n"                                           \
        "    stp x4, x5, [sp, #0x30]\n"                                           \
        "    stp x6, x7, [sp, #0x40]\n"                                           \
        "    str x8, [sp, #0x50]\n"                                               \
        "    bl  aps_mark_portrait\n"                                             \
        "    ldr x0, [sp, #0x18]\n"                                               \
        "    ldr x1, [sp, #0x20]\n"                                               \
        "    ldr x2, [sp, #0x28]\n"                                               \
        "    ldr x3, [sp, #0x30]\n"                                               \
        "    bl  aps_repair_structs\n"                                            \
        "    ldp x0, x1, [sp, #0x10]\n"                                           \
        "    ldp x2, x3, [sp, #0x20]\n"                                           \
        "    ldp x4, x5, [sp, #0x30]\n"                                           \
        "    ldp x6, x7, [sp, #0x40]\n"                                           \
        "    ldr x8, [sp, #0x50]\n"                                               \
        "    ldp x29, x30, [sp], #0x60\n"                                         \
        "    adrp x16, aps_real_" #tag "\n"                                       \
        "    add  x16, x16, #:lo12:aps_real_" #tag "\n"                           \
        "    ldr  x16, [x16]\n"                                                   \
        "    br   x16\n");

ARC_TRAMP(raw)
ARC_TRAMP_PORTRAIT(raw_bokeh)
ARC_TRAMP(hdr)
ARC_TRAMP_PORTRAIT(hdr_bokeh)
ARC_TRAMP_PORTRAIT(dcir)

extern "C" __attribute__((visibility("hidden"))) void* aps_real_raw = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_raw_bokeh = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_hdr = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_hdr_bokeh = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_dcir = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_tfrsn_pre = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_tfrsn_proc = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_tfrsn_post = nullptr;
extern "C" __attribute__((visibility("hidden"))) void* aps_real_tfrsn_bokeh = nullptr;

// Set when close-up dlsyms RAW_Bokeh. Cleared when HDR_Process is looked
// up again (back to normal stills). TFRSN trampolines read this at call
// time because AlgoInterface caches the first dlsym.
extern "C" __attribute__((visibility("hidden"))) unsigned char aps_raw_bokeh_loaded = 0;

#define TFRSN_TRAMP(tag)                                                          \
    extern "C" void wrap_tfrsn_##tag();                                           \
    __asm__(                                                                      \
        "    .text\n"                                                             \
        "    .balign 4\n"                                                         \
        "    .global wrap_tfrsn_" #tag "\n"                                       \
        "    .type wrap_tfrsn_" #tag ", %function\n"                              \
        "wrap_tfrsn_" #tag ":\n"                                                  \
        "    adrp x16, aps_raw_bokeh_loaded\n"                                    \
        "    add  x16, x16, #:lo12:aps_raw_bokeh_loaded\n"                        \
        "    ldrb w16, [x16]\n"                                                   \
        "    cbz  w16, 1f\n"                                                      \
        "    mov  w0, #-1\n"                                                      \
        "    ret\n"                                                               \
        "1:\n"                                                                    \
        "    adrp x16, aps_real_tfrsn_" #tag "\n"                                 \
        "    add  x16, x16, #:lo12:aps_real_tfrsn_" #tag "\n"                      \
        "    ldr  x16, [x16]\n"                                                   \
        "    br   x16\n");

TFRSN_TRAMP(pre)
TFRSN_TRAMP(proc)
TFRSN_TRAMP(post)
TFRSN_TRAMP(bokeh)

static bool is_arc_process(const char* s) {
    if (!s) return false;
    if (strncmp(s, "ARC_Turbo_", 10) != 0) return false;
    size_t n = strlen(s);
    if (n < 8 || strcmp(s + n - 8, "_Process") != 0) return false;
    if (strstr(s, "PreProcess") || strstr(s, "PostProcess") || strstr(s, "preProcess"))
        return false;
    return true;
}

typedef void* (*dlsym_t)(void*, const char*);
static dlsym_t g_real_dlsym = nullptr;
static void patch_cached_tfrsn();

static void* wrap_dlsym(void* handle, const char* symbol) {
    void* res = g_real_dlsym(handle, symbol);

    if (res && symbol && !strcmp(symbol, "ARC_DCIR_Process")) {
        aps_real_dcir = res;
        LOGI("interposing ARC_DCIR_Process (real=%p)", res);
        return (void*)wrap_arc_dcir;
    }

    if (res && symbol && !strcmp(symbol, "ARC_Turbo_RAW_Bokeh_Process")) {
        aps_raw_bokeh_loaded = 1;
        __system_property_set("vendor.camera.arcsoft.tfrsn.bypass", "1");
        aps_real_raw_bokeh = res;
        patch_cached_tfrsn();
        LOGI("interposing RAW_Bokeh (real=%p) TFRSN bypass=1", res);
        return (void*)wrap_arc_raw_bokeh;
    }

    if (res && symbol && !strncmp(symbol, "ARC_TFRSN_", 10)) {
        void** slot = nullptr;
        void (*tramp)() = nullptr;
        if (!strcmp(symbol, "ARC_TFRSN_PreProcess")) {
            slot = &aps_real_tfrsn_pre;
            tramp = wrap_tfrsn_pre;
        } else if (!strcmp(symbol, "ARC_TFRSN_Process")) {
            slot = &aps_real_tfrsn_proc;
            tramp = wrap_tfrsn_proc;
        } else if (!strcmp(symbol, "ARC_TFRSN_PostProcess")) {
            slot = &aps_real_tfrsn_post;
            tramp = wrap_tfrsn_post;
        } else if (!strcmp(symbol, "ARC_TFRSN_Bokeh_Process")) {
            slot = &aps_real_tfrsn_bokeh;
            tramp = wrap_tfrsn_bokeh;
        }
        if (slot) {
            *slot = res;
            LOGI("interposing %s (real=%p) close-up-skip=%u", symbol, res,
                 (unsigned)aps_raw_bokeh_loaded);
            return (void*)tramp;
        }
    }

    if (!res || !is_arc_process(symbol)) return res;

    void** slot = nullptr;
    void (*tramp)() = nullptr;
    if (!strcmp(symbol, "ARC_Turbo_RAW_Process")) {
        slot = &aps_real_raw;
        tramp = wrap_arc_raw;
    } else if (!strcmp(symbol, "ARC_Turbo_HDR_Process")) {
        aps_raw_bokeh_loaded = 0;
        __system_property_set("vendor.camera.arcsoft.tfrsn.bypass", "0");
        slot = &aps_real_hdr;
        tramp = wrap_arc_hdr;
    } else if (!strcmp(symbol, "ARC_Turbo_HDR_Bokeh_Process")) {
        aps_raw_bokeh_loaded = 0;
        __system_property_set("vendor.camera.arcsoft.tfrsn.bypass", "0");
        slot = &aps_real_hdr_bokeh;
        tramp = wrap_arc_hdr_bokeh;
    } else {
        // Unknown *Process (MoonLight, renamed siblings, ...). Pass through.
        // Do not alias onto the HDR trampoline -- that overwrites aps_real_hdr.
        LOGI("not interposing %s (real=%p)", symbol, res);
        return res;
    }
    *slot = res;
    LOGI("interposing %s (real=%p)", symbol, res);
    return (void*)tramp;
}

typedef void (*p010_t)(uint16_t*, uint16_t*, uint32_t, uint32_t, uint32_t, uint32_t);
static p010_t g_real_p010 = nullptr;
static void wrap_p010(uint16_t* dst, uint16_t* src, uint32_t w2, uint32_t w3, uint32_t w4,
                      uint32_t w5) {
    if (w4 > 0 && fix_on("p010")) {
        uint64_t sb, ss;
        if (range_of((uint64_t)src, &sb, &ss)) {
            uint64_t avail = (sb + ss) - (uint64_t)src;
            uint32_t new_w5 = (uint32_t)((avail * 2 / 3) / w4);
            // A huge ION mapping would compute a gigantic height and look like
            // a hang inside p010LSB2MSBNeon. Never grow w5 past 2x the stated
            // height (w3) or 16384.
            uint32_t cap = w3 > 0 ? w3 * 2 : 16384u;
            if (cap > 16384u) cap = 16384u;
            if (new_w5 > cap) new_w5 = cap;
            if (new_w5 > 0 && new_w5 != w5) {
                LOGI("p010 fix: avail=0x%llx w4=%u w5 %u->%u", (unsigned long long)avail, w4, w5,
                     new_w5);
                w5 = new_w5;
            }
        }
    }
    g_real_p010(dst, src, w2, w3, w4, w5);
}

// ---- ELF JUMP_SLOT discovery (no pinned offsets) ----

static bool elf_ok(const Elf64_Ehdr* eh, uint64_t map_size) {
    if (map_size < sizeof(Elf64_Ehdr)) return false;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0) return false;
    if (eh->e_ident[EI_CLASS] != ELFCLASS64) return false;
    if (eh->e_machine != EM_AARCH64) return false;
    if (eh->e_phoff == 0 || eh->e_phentsize != sizeof(Elf64_Phdr)) return false;
    return true;
}

// Walk PT_DYNAMIC / JMPREL of the mapped ELF at `base`. Returns file-relative
// GOT offset and (for defined symbols) st_value. `want` is matched exactly
// unless `substr` is true.
static bool elf_find_jmpslot(uint64_t base, uint64_t map_hint, const char* want, bool substr,
                             uint64_t* out_got_off, uint64_t* out_sym_val) {
    uint64_t mb, ms;
    if (!range_of(base, &mb, &ms)) return false;
    // First mapping may be just the ELF header + rodata; dynamic/rela can live
    // in later segments. Use the hint, then fall back to a generous window.
    uint64_t span = ms;
    if (map_hint > span) span = map_hint;

    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)base;
    if (!elf_ok(eh, span)) return false;

    const Elf64_Phdr* ph = (const Elf64_Phdr*)(base + eh->e_phoff);
    const Elf64_Dyn* dyn = nullptr;
    uint64_t load0 = 0;
    bool have_load0 = false;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && !have_load0) {
            load0 = ph[i].p_vaddr;
            have_load0 = true;
        }
        if (ph[i].p_type == PT_DYNAMIC) dyn = (const Elf64_Dyn*)(base + ph[i].p_vaddr - load0);
    }
    if (!dyn) return false;
    uint64_t bias = base - load0;

    const char* strtab = nullptr;
    const Elf64_Sym* symtab = nullptr;
    const Elf64_Rela* jmprel = nullptr;
    uint64_t jmprel_sz = 0;
    const Elf64_Rela* rela = nullptr;
    uint64_t rela_sz = 0;
    for (const Elf64_Dyn* d = dyn; d->d_tag != DT_NULL; d++) {
        switch (d->d_tag) {
            case DT_STRTAB:
                strtab = (const char*)(bias + d->d_un.d_ptr);
                break;
            case DT_SYMTAB:
                symtab = (const Elf64_Sym*)(bias + d->d_un.d_ptr);
                break;
            case DT_JMPREL:
                jmprel = (const Elf64_Rela*)(bias + d->d_un.d_ptr);
                break;
            case DT_PLTRELSZ:
                jmprel_sz = d->d_un.d_val;
                break;
            case DT_RELA:
                rela = (const Elf64_Rela*)(bias + d->d_un.d_ptr);
                break;
            case DT_RELASZ:
                rela_sz = d->d_un.d_val;
                break;
            default:
                break;
        }
    }
    if (!strtab || !symtab) return false;

    auto scan = [&](const Elf64_Rela* rel, uint64_t bytes) -> bool {
        if (!rel || !bytes) return false;
        size_t n = bytes / sizeof(Elf64_Rela);
        for (size_t i = 0; i < n; i++) {
            if (ELF64_R_TYPE(rel[i].r_info) != R_AARCH64_JUMP_SLOT) continue;
            uint32_t si = (uint32_t)ELF64_R_SYM(rel[i].r_info);
            const char* nm = strtab + symtab[si].st_name;
            bool hit = substr ? (strstr(nm, want) != nullptr) : (strcmp(nm, want) == 0);
            if (!hit) continue;
            *out_got_off = rel[i].r_offset - load0;
            if (out_sym_val) *out_sym_val = symtab[si].st_value - load0;
            return true;
        }
        return false;
    };

    if (scan(jmprel, jmprel_sz)) return true;
    if (scan(rela, rela_sz)) return true;
    return false;
}

static bool got_slot_mapped(uint64_t slot, void** cur) {
    uint64_t mb, ms;
    if (!range_of(slot, &mb, &ms) || slot + sizeof(void*) > mb + ms) return false;
    if (cur) *cur = *(void**)slot;
    return true;
}

static bool same_module(uint64_t a, uint64_t b) {
    uint64_t ab, as_, bb, bs;
    return range_of(a, &ab, &as_) && range_of(b, &bb, &bs) && ab == bb;
}

static bool g_p010_done = false;
static uint64_t g_p010_got = 0, g_p010_func = 0;
static bool g_p010_found = false;
static bool g_dlsym_iface_done = false, g_dlsym_proc_done = false;
static bool g_dlsym_iface_found = false, g_dlsym_proc_found = false;
static uint64_t g_dlsym_iface_got = 0, g_dlsym_proc_got = 0;
static bool g_dlsym_bokeh_done = false, g_dlsym_bokeh_found = false;
static uint64_t g_dlsym_bokeh_got = 0;
static bool g_tfrsn_patched = false;
static bool g_tfrsn_gaveup = false;
static int g_tfrsn_tries = 0;

static bool hook_dlsym_in(const char* mod, uint64_t hint, bool* done, bool* found,
                          uint64_t* got_off) {
    if (*done) return true;
    uint64_t base;
    if (!module_base(mod, &base)) return false;
    if (!*found) {
        uint64_t got = 0, func = 0;
        if (!elf_find_jmpslot(base, hint, "dlsym", false, &got, &func)) return false;
        *got_off = got;
        *found = true;
        LOGI("ELF dlsym GOT=+0x%llx in %s", (unsigned long long)got, mod);
    }
    uint64_t slot = base + *got_off;
    void* cur = nullptr;
    if (!got_slot_mapped(slot, &cur) || !cur ||
        !same_module((uint64_t)cur, (uint64_t)(void*)dlsym))
        return false;
    void* old = nullptr;
    if (!got_redirect(slot, (void*)wrap_dlsym, &old)) return false;
    if (!g_real_dlsym) g_real_dlsym = (dlsym_t)old;
    *done = true;
    LOGI("GOT-hooked dlsym in %s (real=%p)", mod, old);
    return true;
}

// Overwrite cached TFRSN function pointers in AlgoInterface / AlgoProcess.
// Close-up never dlsym'd those names through the Interface GOT -- they were
// already resolved (AlgoProcess dlsym, or a load before our hook) and the
// real PreProcess ran. Scanning writable mappings for the export address
// catches the cached pointers.
//
// Do NOT reuse got_redirect() here. That helper mprotects the page back to
// PROT_READ (correct for RELRO GOT). These hits live in anonymous heap /
// .so data, and flipping the page to read-only leaves preview_asd locking
// a destroyed mutex; FORTIFY then aborts the camera on user builds.
static int replace_ptrs_writable(void* from, void* to) {
    if (!from || !to || from == to) return 0;
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512];
    int n = 0;
    while (fgets(line, sizeof(line), f)) {
        // Heap-cached fn ptrs live in anon rw mappings, not the .so
        // data segment. Scan every writable mapping except the stack
        // guard / device nodes.
        if (!strchr(line, 'w') || strstr(line, "/dev/") || strstr(line, "[vvar]") ||
            strstr(line, "[stack]") || strstr(line, "stack_and_tls"))
            continue;
        uint64_t lo = 0, hi = 0;
        if (sscanf(line, "%" SCNx64 "-%" SCNx64, &lo, &hi) != 2 || hi <= lo) continue;
        if (hi - lo > 64ull * 1024 * 1024) continue;  // skip giant ashmem
        for (uint64_t p = lo; p + sizeof(void*) <= hi; p += sizeof(void*)) {
            if (*(void**)p != from) continue;
            *(void**)p = to;
            n++;
        }
    }
    fclose(f);
    return n;
}

static void patch_cached_tfrsn() {
    if (g_tfrsn_patched || g_tfrsn_gaveup || !g_real_dlsym) return;
    uint64_t fusion = 0;
    if (!module_base("libarcsoft_turbo_fusion_raw_super_night.so", &fusion)) return;

    struct Item {
        const char* name;
        void (*tramp)();
        void** slot;
    } items[] = {
        {"ARC_TFRSN_PreProcess", wrap_tfrsn_pre, &aps_real_tfrsn_pre},
        {"ARC_TFRSN_Process", wrap_tfrsn_proc, &aps_real_tfrsn_proc},
        {"ARC_TFRSN_PostProcess", wrap_tfrsn_post, &aps_real_tfrsn_post},
        {"ARC_TFRSN_Bokeh_Process", wrap_tfrsn_bokeh, &aps_real_tfrsn_bokeh},
    };
    int n = 0;
    for (Item& it : items) {
        void* real = g_real_dlsym(RTLD_DEFAULT, it.name);
        if (!real) continue;
        if (!*it.slot) *it.slot = real;
        n += replace_ptrs_writable(real, (void*)it.tramp);
    }
    if (n > 0) {
        g_tfrsn_patched = true;
        LOGI("patched %d cached TFRSN pointer(s) close-up-skip=%u", n,
             (unsigned)aps_raw_bokeh_loaded);
    } else if (++g_tfrsn_tries >= 60) {
        // Each miss rescans every writable mapping four times (~34ms) and the
        // poller has no !have_fusion escape, so an A.01 stack that never caches
        // these pointers pinned a core for the full 10 minute poll.
        g_tfrsn_gaveup = true;
        LOGW("no cached TFRSN pointers after %d scans, giving up", g_tfrsn_tries);
    }
}

// ---- fault guard ---------------------------------------------------------
// A dmabuf can be unmapped by the pipeline between the /proc/self/maps read and
// the touch, which faults SEGV_MAPERR on a page boundary and kills the capture
// thread (apsRoutine). Survive that one swap; anything outside the buffer we are
// touching goes to the handler that was installed before us.

static pthread_mutex_t g_uv_mu = PTHREAD_MUTEX_INITIALIZER;
static __thread bool g_uv_held = false;

static void qj_uv_lock() {
    pthread_mutex_lock(&g_uv_mu);
    g_uv_held = true;
}

static void qj_uv_unlock() {
    g_uv_held = false;
    pthread_mutex_unlock(&g_uv_mu);
}

struct QjGuard {
    sigjmp_buf jmp;
    uintptr_t lo, hi;
    bool armed;
};

static __thread QjGuard g_qj_guard;
static struct sigaction g_qj_old_segv, g_qj_old_bus;

static void qj_fault(int sig, siginfo_t* si, void*) {
    QjGuard* g = &g_qj_guard;
    uintptr_t a = reinterpret_cast<uintptr_t>(si->si_addr);
    if (g->armed && a >= g->lo && a < g->hi) {
        g->armed = false;
        siglongjmp(g->jmp, 1);
    }
    sigaction(sig, sig == SIGBUS ? &g_qj_old_bus : &g_qj_old_segv, nullptr);
}

// Called from try_install(). Breakpad installs its handler after we load, so
// reclaim the front of the chain instead of installing once and being buried.
static void qj_guard_refresh() {
    struct sigaction cur;
    if (sigaction(SIGSEGV, nullptr, &cur) == 0 && (cur.sa_flags & SA_SIGINFO) &&
        cur.sa_sigaction == qj_fault)
        return;
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = qj_fault;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_NODEFER;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSEGV, &sa, &g_qj_old_segv);
    sigaction(SIGBUS, &sa, &g_qj_old_bus);
}

#define QJ_GUARDED(lo_, hi_, ...)                                    \
    do {                                                             \
        QjGuard* g__ = &g_qj_guard;                                  \
        g__->lo = (uintptr_t)(lo_);                                  \
        g__->hi = (uintptr_t)(hi_);                                  \
        if (sigsetjmp(g__->jmp, 1) == 0) {                           \
            g__->armed = true;                                       \
            __VA_ARGS__;                                             \
        } else {                                                     \
            if (g_uv_held) qj_uv_unlock();                           \
            LOGW("qj-uv guarded fault in [%p,%p)", (void*)g__->lo,   \
                 (void*)g__->hi);                                    \
        }                                                            \
        g__->armed = false;                                          \
    } while (0)

// ---- Quick JPEG U/V swap -------------------------------------------------
// Photo-mode Quick JPEG 1280x960 NV12 (and the 960x1280 JPEG made from it)
// is a perfect Cb/Cr swap vs the APS final. Swap the YUV before encode, and
// swap the JPEG at the encode output / _quick.jpg if the YUV was missed.
//
// Never walk every /dmabuf looking for JPEG. GPU-only mappings are in
// /proc/self/maps as rw and SEGV_ACCERR when touched — that is the burst
// "defer job process crash". Exact-size 1280x960 YUV mappings (including
// dmabuf of 1843200 etc.) are CPU-linear and safe.

static void* qj_untag(void* p) {
    return reinterpret_cast<void*>(reinterpret_cast<uintptr_t>(p) & ((1ULL << 56) - 1));
}

static bool qj_is_quick_wh(int w, int h) {
    return (w == 960 && h == 1280) || (w == 1280 && h == 960);
}

// Quick JPEG is 1280 on the long side; the short side follows the aspect ratio
// (960 4:3, 720 16:9, 1280 1:1, 582 and 472 on the wide ones). Y scanlines are
// padded up to a multiple of 64, so UV starts at 1280*align(h,64) -- only 4:3
// has that equal to w*h, which is why the old 1280x960 path works there.
static int g_quick_h = 0;

static void qj_note_quick_h(int w, int h) {
    int lo = w < h ? w : h, hi = w < h ? h : w;
    if (hi != 1280 || lo < 256 || lo > 1280) return;
    if (lo != g_quick_h) LOGI("qj-uv quick_h=%d", lo);
    g_quick_h = lo;
}

static size_t qj_align(size_t v, size_t a) { return (v + a - 1) / a * a; }

// Wide-ratio buffers only. 4:3 keeps its existing exact-size path untouched.
static bool qj_wide_split(size_t mapsz, size_t* out_ysz) {
    int h = g_quick_h;
    if (h <= 0 || h == 960) return false;
    size_t ysz = 1280 * qj_align((size_t)h, 64);
    size_t uv_exact = 1280 * (size_t)((h + 1) / 2);
    size_t uv_pad = 1280 * qj_align((size_t)((h + 1) / 2), 64);
    if (mapsz != ysz + uv_exact && mapsz != ysz + uv_pad) return false;
    *out_ysz = ysz;
    return true;
}

static bool qj_looks_quick_yuv(size_t sz) {
    return sz == 1843200 || sz == 1884160 || sz == 1847296 || sz == 1867776;
}

#define QJ_UV_MARK "APSFIXUP-UV1"

static uint64_t g_yuv_done[32]{};
static int g_yuv_n = 0;

static bool qj_yuv_already(uint64_t p) {
    for (int i = 0; i < g_yuv_n && i < 32; i++)
        if (g_yuv_done[i] == p) return true;
    return false;
}

static void qj_yuv_remember(uint64_t p) {
    g_yuv_done[g_yuv_n % 32] = p;
    g_yuv_n++;
}

static bool qj_swap_nv12_at(unsigned char* p, size_t ysz, size_t avail) {
    if (!p || avail < ysz + ysz / 2) return false;
    if (p[0] == 0xFF && p[1] == 0xD8) return false;
    unsigned char* c = p + ysz;
    size_t uv = ysz / 2;
    int nz = 0;
    for (size_t i = 0; i < 256 && i < uv; i++)
        if (c[i] != 0) nz++;
    if (nz < 8) return false;
    qj_uv_lock();
    if (qj_yuv_already((uint64_t)p)) {
        qj_uv_unlock();
        return false;
    }
    for (size_t i = 0; i + 1 < uv; i += 2) {
        unsigned char t = c[i];
        c[i] = c[i + 1];
        c[i + 1] = t;
    }
    qj_yuv_remember((uint64_t)p);
    qj_uv_unlock();
    LOGI("qj-uv swapped wide NV12 ysz=%zu at %p avail=%zu", ysz, p, avail);
    return true;
}

static bool qj_swap_nv12(unsigned char* p, int w, int h, size_t avail) {
    if (!p || w <= 0 || h <= 0) return false;
    if (p[0] == 0xFF && p[1] == 0xD8) return false;
    size_t ysz = (size_t)w * (size_t)h;
    size_t uv = ysz / 2;
    if (avail < ysz + uv) return false;
    unsigned char* c = p + ysz;
    int nz = 0;
    for (size_t i = 0; i < 256 && i < uv; i++)
        if (c[i] != 0) nz++;
    if (nz < 8) return false;
    qj_uv_lock();
    if (qj_yuv_already((uint64_t)p)) {
        qj_uv_unlock();
        return false;
    }
    for (size_t i = 0; i + 1 < uv; i += 2) {
        unsigned char t = c[i];
        c[i] = c[i + 1];
        c[i + 1] = t;
    }
    qj_yuv_remember((uint64_t)p);
    qj_uv_unlock();
    LOGI("qj-uv swapped NV12 %dx%d at %p avail=%zu", w, h, p, avail);
    return true;
}

struct QjJpegErr {
    jpeg_error_mgr pub;
    jmp_buf jmp;
};

static void qj_jpeg_err(j_common_ptr cinfo) {
    longjmp(reinterpret_cast<QjJpegErr*>(cinfo->err)->jmp, 1);
}

struct QjJpegApi {
    jpeg_error_mgr* (*std_error)(jpeg_error_mgr*);
    void (*CreateDecompress)(j_decompress_ptr, int, size_t);
    void (*destroy_decompress)(j_decompress_ptr);
    void (*mem_src)(j_decompress_ptr, const unsigned char*, unsigned long);
    int (*read_header)(j_decompress_ptr, boolean);
    int (*start_decompress)(j_decompress_ptr);
    JDIMENSION (*read_scanlines)(j_decompress_ptr, JSAMPARRAY, JDIMENSION);
    boolean (*finish_decompress)(j_decompress_ptr);
    void (*CreateCompress)(j_compress_ptr, int, size_t);
    void (*destroy_compress)(j_compress_ptr);
    void (*mem_dest)(j_compress_ptr, unsigned char**, unsigned long*);
    void (*set_defaults)(j_compress_ptr);
    void (*set_quality)(j_compress_ptr, int, boolean);
    void (*start_compress)(j_compress_ptr, boolean);
    JDIMENSION (*write_scanlines)(j_compress_ptr, JSAMPARRAY, JDIMENSION);
    void (*finish_compress)(j_compress_ptr);
    void (*write_marker)(j_compress_ptr, int, const JOCTET*, unsigned int);
    bool ok;
};

static QjJpegApi g_j{};

static bool qj_jpeg_bind() {
    if (g_j.ok) return true;
    void* h = dlopen("libapsjpeg.so", RTLD_NOW);
    if (!h) return false;
#define QJ_DLSYM(sym, field)                                                      \
    g_j.field = reinterpret_cast<decltype(g_j.field)>(dlsym(h, #sym));            \
    if (!g_j.field) return false;
    QJ_DLSYM(jpeg_std_error, std_error);
    QJ_DLSYM(jpeg_CreateDecompress, CreateDecompress);
    QJ_DLSYM(jpeg_destroy_decompress, destroy_decompress);
    QJ_DLSYM(jpeg_mem_src, mem_src);
    QJ_DLSYM(jpeg_read_header, read_header);
    QJ_DLSYM(jpeg_start_decompress, start_decompress);
    QJ_DLSYM(jpeg_read_scanlines, read_scanlines);
    QJ_DLSYM(jpeg_finish_decompress, finish_decompress);
    QJ_DLSYM(jpeg_CreateCompress, CreateCompress);
    QJ_DLSYM(jpeg_destroy_compress, destroy_compress);
    QJ_DLSYM(jpeg_mem_dest, mem_dest);
    QJ_DLSYM(jpeg_set_defaults, set_defaults);
    QJ_DLSYM(jpeg_set_quality, set_quality);
    QJ_DLSYM(jpeg_start_compress, start_compress);
    QJ_DLSYM(jpeg_write_scanlines, write_scanlines);
    QJ_DLSYM(jpeg_finish_compress, finish_compress);
    QJ_DLSYM(jpeg_write_marker, write_marker);
#undef QJ_DLSYM
    g_j.ok = true;
    LOGI("qj-uv: bound libapsjpeg");
    return true;
}

static bool qj_sof(const unsigned char* p, size_t n, int* w, int* h) {
    if (n < 20 || p[0] != 0xFF || p[1] != 0xD8) return false;
    size_t i = 2;
    while (i + 9 < n && p[i] == 0xFF) {
        unsigned m = p[i + 1];
        if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) {
            i += 2;
            continue;
        }
        if (m == 0xD9) break;
        size_t seg = 2 + (size_t)((p[i + 2] << 8) | p[i + 3]);
        if ((m == 0xC0 || m == 0xC1 || m == 0xC2) && i + 8 < n) {
            *h = (p[i + 5] << 8) | p[i + 6];
            *w = (p[i + 7] << 8) | p[i + 8];
            return *w > 0 && *h > 0;
        }
        if (seg < 2) break;
        i += seg;
        if (m == 0xDA) break;
    }
    return false;
}

static bool qj_has_uv_mark(const unsigned char* p, size_t n) {
    const size_t ml = sizeof(QJ_UV_MARK) - 1;
    size_t i = 2;
    while (i + 4 + ml < n && p[i] == 0xFF) {
        unsigned m = p[i + 1];
        if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) {
            i += 2;
            continue;
        }
        size_t seg = 2 + (size_t)((p[i + 2] << 8) | p[i + 3]);
        if (m == 0xFE && seg >= 2 + ml && memcmp(p + i + 4, QJ_UV_MARK, ml) == 0) return true;
        if (m == 0xDA || m == 0xD9) break;
        if (seg < 2) break;
        i += seg;
    }
    return false;
}

static size_t qj_jpeg_len(const unsigned char* p, size_t sz) {
    size_t cap = sz < (12u << 20) ? sz : (12u << 20);
    size_t i = 2;
    while (i + 3 < cap && p[i] == 0xFF) {
        unsigned m = p[i + 1];
        if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) {
            i += 2;
            continue;
        }
        size_t seg = 2 + (size_t)((p[i + 2] << 8) | p[i + 3]);
        i += seg;
        if (m == 0xDA) break;
    }
    for (; i + 1 < cap; i++)
        if (p[i] == 0xFF && p[i + 1] == 0xD9) return i + 2;
    return cap;
}

static bool qj_swap_jpeg_uv(unsigned char* p, size_t cap) {
    if (!qj_jpeg_bind()) return false;
    size_t n = qj_jpeg_len(p, cap);
    int w = 0, h = 0;
    if (!qj_sof(p, n, &w, &h) || !qj_is_quick_wh(w, h) || qj_has_uv_mark(p, n)) return false;

    jpeg_decompress_struct dinfo;
    memset(&dinfo, 0, sizeof(dinfo));
    QjJpegErr jerr;
    memset(&jerr, 0, sizeof(jerr));
    unsigned char* ycc = nullptr;
    unsigned char* out = nullptr;
    unsigned long outn = 0;

    dinfo.err = g_j.std_error(&jerr.pub);
    jerr.pub.error_exit = qj_jpeg_err;
    if (setjmp(jerr.jmp)) {
        g_j.destroy_decompress(&dinfo);
        free(ycc);
        free(out);
        return false;
    }
    g_j.CreateDecompress(&dinfo, JPEG_LIB_VERSION, sizeof(dinfo));
    g_j.mem_src(&dinfo, p, (unsigned long)n);
    g_j.read_header(&dinfo, TRUE);
    dinfo.out_color_space = JCS_YCbCr;
    g_j.start_decompress(&dinfo);
    int stride = (int)dinfo.output_width * (int)dinfo.output_components;
    ycc = (unsigned char*)malloc((size_t)stride * dinfo.output_height);
    if (!ycc) longjmp(jerr.jmp, 1);
    JSAMPROW rowptr[1];
    while (dinfo.output_scanline < dinfo.output_height) {
        rowptr[0] = ycc + (size_t)dinfo.output_scanline * (size_t)stride;
        g_j.read_scanlines(&dinfo, rowptr, 1);
    }
    g_j.finish_decompress(&dinfo);
    g_j.destroy_decompress(&dinfo);

    size_t pix = (size_t)w * (size_t)h;
    for (size_t i = 0; i < pix; i++) {
        unsigned char t = ycc[i * 3 + 1];
        ycc[i * 3 + 1] = ycc[i * 3 + 2];
        ycc[i * 3 + 2] = t;
    }

    jpeg_compress_struct cinfo;
    memset(&cinfo, 0, sizeof(cinfo));
    QjJpegErr cerr;
    memset(&cerr, 0, sizeof(cerr));
    cinfo.err = g_j.std_error(&cerr.pub);
    cerr.pub.error_exit = qj_jpeg_err;
    if (setjmp(cerr.jmp)) {
        g_j.destroy_compress(&cinfo);
        free(ycc);
        free(out);
        return false;
    }
    g_j.CreateCompress(&cinfo, JPEG_LIB_VERSION, sizeof(cinfo));
    g_j.mem_dest(&cinfo, &out, &outn);
    cinfo.image_width = (JDIMENSION)w;
    cinfo.image_height = (JDIMENSION)h;
    cinfo.input_components = 3;
    cinfo.in_color_space = JCS_YCbCr;
    g_j.set_defaults(&cinfo);
    g_j.set_quality(&cinfo, 90, TRUE);
    g_j.start_compress(&cinfo, TRUE);
    g_j.write_marker(&cinfo, JPEG_COM, reinterpret_cast<const JOCTET*>(QJ_UV_MARK),
                     sizeof(QJ_UV_MARK) - 1);
    while (cinfo.next_scanline < cinfo.image_height) {
        rowptr[0] = ycc + (size_t)cinfo.next_scanline * (size_t)stride;
        g_j.write_scanlines(&cinfo, rowptr, 1);
    }
    g_j.finish_compress(&cinfo);
    g_j.destroy_compress(&cinfo);
    free(ycc);
    if (!out || outn < 4 || outn + 2 > cap) {
        free(out);
        return false;
    }
    memcpy(p, out, outn);
    if (n > outn) memset(p + outn, 0xFF, n - outn);
    free(out);
    LOGI("qj-uv swapped %dx%d jpeg %zu -> %lu", w, h, n, outn);
    return true;
}

// qj_swap_at: this pointer only. Size-gate so we do not read GPU dmabufs
// that happen to be children of an AlgoProcess object.
static int qj_swap_at(void* p) {
    if (qj_skip_portrait()) return 0;
    p = qj_untag(p);
    if (!p) return 0;
    uint64_t b = 0, s = 0;
    char perms[5] = {0};
    if (!range_of_perms((uint64_t)p, &b, &s, perms)) return 0;
    // Never write through a PROT_NONE guard page or a read-only mapping.
    if (perms[0] != 'r' || perms[1] != 'w') return 0;
    size_t avail = (size_t)(s - ((uint64_t)p - b));
    if (avail < 64) return 0;
    auto* q = reinterpret_cast<unsigned char*>(p);
    int n = 0;
    QJ_GUARDED(b, b + s, {
        if (qj_looks_quick_yuv(avail) || qj_looks_quick_yuv(s)) {
            n = qj_swap_nv12(q, 1280, 960, avail) ? 1 : 0;
        } else if (avail <= (2u << 20) && q[0] == 0xFF && q[1] == 0xD8 && q[2] == 0xFF) {
            // Thumbnail JPEG only (not the 24MB still BLOB, not a giant GPU mapping).
            int w = 0, h = 0;
            if (qj_sof(q, avail, &w, &h)) qj_note_quick_h(w, h);
            if (w && h && qj_is_quick_wh(w, h)) {
                qj_uv_lock();
                bool ok = qj_swap_jpeg_uv(q, avail);
                qj_uv_unlock();
                n = ok ? 1 : 0;
            }
        }
    });
    return n;
}

// Wide ratios only, and only ever called after the JPEG has been encoded: the
// file comes out correct already, it is the buffer the review paints from that
// holds VU. Swapping before the encode would invert the saved Quick JPEG.
static int qj_wide_at(void* p) {
    if (qj_skip_portrait()) return 0;
    p = qj_untag(p);
    if (!p) return 0;
    uint64_t b = 0, s = 0;
    char perms[5] = {0};
    if (!range_of_perms((uint64_t)p, &b, &s, perms)) return 0;
    if (perms[0] != 'r' || perms[1] != 'w') return 0;
    size_t avail = (size_t)(s - ((uint64_t)p - b));
    size_t ysz = 0;
    if (!qj_wide_split(avail, &ysz) && !qj_wide_split(s, &ysz)) return 0;
    auto* q = reinterpret_cast<unsigned char*>(p);
    int n = 0;
    QJ_GUARDED(b, b + s, { n = qj_swap_nv12_at(q, ysz, avail) ? 1 : 0; });
    return n;
}

// The review buffer is not reachable from the encode arguments, so find it by
// shape instead: stride 1280, Y rows padded to 64, one solution per size.
static bool qj_wide_shape(size_t mapsz, size_t* out_ysz) {
    // Short side is 256..1280, so the whole buffer can only be this big.
    if (mapsz < 1280 * (256 + 128) || mapsz > 2457600) return false;
    if (mapsz % 1280) return false;
    size_t rows = mapsz / 1280, hit = 0;
    int n = 0;
    for (size_t y = 128; y + 64 <= rows; y += 64) {
        size_t uv = rows - y, half = (y + 1) / 2;
        if (uv != half && uv != qj_align(half, 64)) continue;
        hit = y;
        n++;
    }
    // 960 rows is 4:3; qj_swap_yuv_sized owns that one.
    if (n != 1 || hit == 960) return false;
    *out_ysz = 1280 * hit;
    return true;
}

// Acts only when exactly one mapping matches, same discipline as
// qj_swap_yuv_sized: with more than one there is no telling the review buffer
// from one that is on screen, and swapping them all is the post-shutter flash.
static int qj_wide_scan(const char* why) {
    if (qj_skip_portrait()) return 0;
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512];
    int n = 0;
    unsigned long long cand_lo = 0, cand_hi = 0;
    size_t cand_sz = 0, cand_ysz = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long long lo = 0, hi = 0, off = 0, ino = 0;
        char perms[8] = {0}, dev[16] = {0}, path[256] = {0};
        int nf = sscanf(line, "%llx-%llx %7s %llx %15s %llu %255s", &lo, &hi, perms, &off, dev,
                        &ino, path);
        if (nf < 6 || perms[0] != 'r' || perms[1] != 'w') continue;
        if (nf == 7 && path[0] == '/' && strncmp(path, "/dmabuf", 7) != 0 &&
            strncmp(path, "/memfd:", 7) != 0)
            continue;
        size_t sz = (size_t)(hi - lo), ysz = 0;
        if (g_quick_h > 0 && g_quick_h != 960) {
            if (!qj_wide_split(sz, &ysz)) continue;
        } else if (nf < 7 || path[0] != '/' || !qj_wide_shape(sz, &ysz)) {
            // Without dimensions from the caller, shape alone is too loose for
            // the heap -- a scudo block hits it. The review buffer is a dmabuf.
            continue;
        }
        if (!n) {
            cand_lo = lo;
            cand_hi = hi;
            cand_sz = sz;
            cand_ysz = ysz;
        }
        n++;
    }
    fclose(f);
    int done = 0;
    if (n == 1) {
        auto* p = reinterpret_cast<unsigned char*>(static_cast<uintptr_t>(cand_lo));
        QJ_GUARDED(cand_lo, cand_hi, { done = qj_swap_nv12_at(p, cand_ysz, cand_sz) ? 1 : 0; });
    }
    static int noisy = 20;
    if (n || done || noisy > 0) {
        if (!n && !done) noisy--;
        LOGI("qj-uv wide %s: h=%d cand=%d swapped=%d", why, g_quick_h, n, done);
    }
    return done;
}

// dumpQuickJpegIfNeed runs while both 16:9 buffers are still mapped, so the
// exactly-one rule cannot pick one yet. The transient twin is unmapped ~0.4s
// in and the review buffer lives to ~2.9s; retry once rather than swap both.
static bool g_wide_late_busy = false;

static void* qj_wide_late_fn(void*) {
    struct timespec ts = {0, 300L * 1000 * 1000};
    nanosleep(&ts, nullptr);
    qj_wide_scan("late");
    g_wide_late_busy = false;
    return nullptr;
}

static void qj_wide_late_arm() {
    if (g_wide_late_busy) return;
    g_wide_late_busy = true;
    pthread_t t;
    if (pthread_create(&t, nullptr, qj_wide_late_fn, nullptr) != 0) {
        g_wide_late_busy = false;
        return;
    }
    pthread_detach(t);
}

static int qj_swap_obj(void* obj, int nwords) {
    obj = qj_untag(obj);
    if (!obj || nwords <= 0) return 0;
    uint64_t b = 0, s = 0;
    if (!range_of((uint64_t)obj, &b, &s)) return 0;
    int n = qj_swap_at(obj);
    size_t max = (size_t)(s - ((uint64_t)obj - b)) / sizeof(void*);
    if (max > (size_t)nwords) max = (size_t)nwords;
    auto** w = reinterpret_cast<void**>(obj);
    for (size_t i = 0; i < max; i++) {
        void* v = nullptr;
        QJ_GUARDED(b, b + s, { v = w[i]; });
        if (v) n += qj_swap_at(v);
    }
    return n;
}

// The Quick JPEG is one allocation. Walk deeper than the old 16-word window
// but stop at the first size-gated hit, so a stray pointer to a preview
// buffer cannot turn back into the carpet-bomb below.
static int qj_swap_obj_first(void* obj, int nwords) {
    obj = qj_untag(obj);
    if (!obj || nwords <= 0) return 0;
    uint64_t b = 0, s = 0;
    if (!range_of((uint64_t)obj, &b, &s)) return 0;
    int n = qj_swap_at(obj);
    if (n) return n;
    size_t max = (size_t)(s - ((uint64_t)obj - b)) / sizeof(void*);
    if (max > (size_t)nwords) max = (size_t)nwords;
    auto** w = reinterpret_cast<void**>(obj);
    for (size_t i = 0; i < max; i++) {
        void* v = nullptr;
        QJ_GUARDED(b, b + s, { v = w[i]; });
        if (v && (n = qj_swap_at(v)) != 0) return n;
    }
    return 0;
}

// If the walk misses, say what the candidates actually are. Emit a few times,
// not once: the camera process outlives a logcat clear, so a one-shot census
// is usually already spent by the time anyone is watching.
static void qj_census_once() {
    static int left = 5;
    if (left <= 0) return;
    left--;
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return;
    char line[512];
    int anon = 0, dmabuf = 0, memfd = 0, other = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long long lo = 0, hi = 0, off = 0, ino = 0;
        char perms[8] = {0}, dev[16] = {0}, path[256] = {0};
        int nf = sscanf(line, "%llx-%llx %7s %llx %15s %llu %255s", &lo, &hi, perms, &off, dev,
                        &ino, path);
        if (nf < 6 || perms[0] != 'r' || perms[1] != 'w') continue;
        if (!qj_looks_quick_yuv((size_t)(hi - lo))) continue;
        if (nf < 7 || !path[0]) anon++;
        else if (!strncmp(path, "/dmabuf", 7)) dmabuf++;
        else if (!strncmp(path, "/memfd:", 7)) memfd++;
        else other++;
    }
    fclose(f);
    LOGW("qj-uv census: quick-sized rw maps anon=%d dmabuf=%d memfd=%d other=%d", anon, dmabuf,
         memfd, other);
}

// When the walk misses, list the image-sized mappings one word away from an
// encode argument ('*' = quick-sized, 'ro' = not writable). Capped: each word
// costs a /proc/self/maps parse.
static int g_qj_diag_left = 8;

static void qj_diag(const char* tag, void* obj) {
    if (g_qj_diag_left <= 0) return;
    g_qj_diag_left--;
    obj = qj_untag(obj);
    uint64_t b = 0, s = 0;
    if (!obj || !range_of((uint64_t)obj, &b, &s)) {
        LOGW("qj-diag %s %p: unmapped", tag, obj);
        return;
    }
    char out[768];
    int o = snprintf(out, sizeof(out), "qj-diag %s %p map=%llu:", tag, obj,
                     (unsigned long long)s);
    size_t max = (size_t)(s - ((uint64_t)obj - b)) / sizeof(void*);
    if (max > 64) max = 64;
    auto** w = reinterpret_cast<void**>(obj);
    for (size_t i = 0; i < max && o < (int)sizeof(out) - 48; i++) {
        void* v = nullptr;
        QJ_GUARDED(b, b + s, { v = w[i]; });
        v = qj_untag(v);
        uint64_t vb = 0, vs = 0;
        char perms[5] = {0};
        if (!v || !range_of_perms((uint64_t)v, &vb, &vs, perms) || vs < (512u << 10)) continue;
        o += snprintf(out + o, sizeof(out) - o, " [%zu]%llu%s%s", i, (unsigned long long)vs,
                      perms[1] == 'w' ? "" : "ro", qj_looks_quick_yuv((size_t)vs) ? "*" : "");
    }
    LOGW("%s", out);
}

// Exact-size 1280x960 YUV only. Those sizes are linear NV12, including dmabuf.
// Acts only when exactly one mapping matches. With more than one there is no
// way to tell the Quick JPEG from a buffer that is on screen, and swapping
// them all is the orange flash after a shot (1076 in 5s in portrait).
static int qj_swap_yuv_sized() {
    if (qj_skip_portrait()) return 0;
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512];
    int n = 0;
    unsigned long long cand_lo = 0, cand_hi = 0;
    size_t cand_sz = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long long lo = 0, hi = 0, off = 0, ino = 0;
        char perms[8] = {0}, dev[16] = {0}, path[256] = {0};
        int nf = sscanf(line, "%llx-%llx %7s %llx %15s %llu %255s", &lo, &hi, perms, &off, dev,
                        &ino, path);
        if (nf < 6) continue;
        if (perms[0] != 'r' || perms[1] != 'w') continue;
        size_t sz = (size_t)(hi - lo);
        if (!qj_looks_quick_yuv(sz)) continue;
        // Anonymous / dmabuf only. A mapped file that happens to be exactly this
        // size is not our buffer, and writing it corrupts whoever owns it.
        if (nf == 7 && path[0] == '/' && strncmp(path, "/dmabuf", 7) != 0 &&
            strncmp(path, "/memfd:", 7) != 0)
            continue;
        if (!cand_lo) { cand_lo = lo; cand_hi = hi; cand_sz = sz; }
        n++;
    }
    fclose(f);
    if (n != 1) {
        if (n) LOGW("qj-uv scan ambiguous (%d candidates), skipping", n);
        return 0;
    }
    auto* p = reinterpret_cast<unsigned char*>(static_cast<uintptr_t>(cand_lo));
    int done = 0;
    QJ_GUARDED(cand_lo, cand_hi, {
        if (qj_swap_nv12(p, 1280, 960, cand_sz)) done = 1;
    });
    return done;
}

typedef int (*proc_req_t)(void*, bool, void**, void*, int, int);
static proc_req_t g_real_proc_req = nullptr;
static bool g_proc_req_hooked = false;

static int wrap_proc_req(void* self, bool flag, void** bufs, void* a3, int w, int h) {
    int rc = g_real_proc_req(self, flag, bufs, a3, w, h);
    if (qj_skip_portrait() || !fix_on("qj")) return rc;
    qj_note_quick_h(w, h);
    if (qj_is_quick_wh(w, h)) {
        MapsSnapScope snap;
        int n = qj_swap_obj(bufs, 16) + qj_swap_obj(a3, 16);
        if (!n) n = qj_swap_obj_first(bufs, 512);
        if (!n) n = qj_swap_obj_first(a3, 512);
        if (!n) n = qj_swap_yuv_sized();
        if (!n) {
            qj_census_once();
            qj_diag("procreq.bufs", bufs);
            qj_diag("procreq.a3", a3);
        }
        LOGI(n ? "qj-uv after processOfflineRequest swapped %d"
               : "qj-uv after processOfflineRequest found no buffer",
             n);
    }
    return rc;
}

// d is NOT a reliable "quick vs final" flag (live shots log d=0 on Quick JPEG).
typedef int (*hwjpeg_t)(void*, void*, int, unsigned char, int, int);
static hwjpeg_t g_real_hwjpeg = nullptr;
static bool g_hwjpeg_hooked = false;

static int wrap_hwjpeg(void* data, void* buf, int a, unsigned char b, int c, int d) {
    if (qj_skip_portrait() || !fix_on("qj")) return g_real_hwjpeg(data, buf, a, b, c, d);
    {
        MapsSnapScope snap;
        int n = qj_swap_obj_first(buf, 512);
        if (!n) n = qj_swap_obj_first(data, 512);
        if (!n) n = qj_swap_yuv_sized();
        if (n) {
            LOGI("qj-uv before hwJpegEncodec swapped %d (d=%d)", n, d);
        } else {
            qj_census_once();
            if (g_qj_diag_left > 0) LOGW("qj-diag hwjpeg a=%d b=%u c=%d d=%d", a, b, c, d);
            qj_diag("hwjpeg.buf", buf);
            qj_diag("hwjpeg.data", data);
        }
    }
    int rc = g_real_hwjpeg(data, buf, a, b, c, d);
    // Encode output may be the 960x1280 JPEG. Swap that one pointer only.
    // Fresh snapshot: the encode can map its output.
    MapsSnapScope snap;
    int m = qj_swap_at(buf) + qj_swap_at(data);
    if (!m) m = qj_wide_at(buf) + qj_wide_at(data);
    if (m) LOGI("qj-uv after hwJpegEncodec swapped %d jpeg/yuv", m);
    return rc;
}

typedef int (*dumpqj_t)(void*, void*, int);
static dumpqj_t g_real_dumpqj = nullptr;
static bool g_dumpqj_hooked = false;

static int wrap_dumpqj(void* self, void* data, int n) {
    int rc = g_real_dumpqj(self, data, n);
    if (qj_skip_portrait() || !fix_on("qj")) return rc;
    // File only. The first on-screen frame may already have been painted
    // from YUV; this keeps the cache and any late decode in sync.
    // Use nftw-less: try the newest names via a dir fd + getdents is messy
    // without dirent.h — open common path if we can find it via maps? Skip
    // the dir walk; qj_swap_at on `data` covers the in-memory JPEG.
    {
        MapsSnapScope snap;
        qj_swap_obj(data, 16);
    }
    // 16:9 only. Every other ratio paints its review correctly already, and
    // swapping a correct buffer is what tinted them. The quick file is on disk
    // by the time this returns, so swapping here cannot invert it.
    if (g_quick_h == 720 && !qj_wide_scan("dumpqj")) qj_wide_late_arm();
    return rc;
}

// Video-snapshot stills are encoded by sw_jpeg_enc, not hwJpegEncodec. The APS
// copy of the recording frame is tagged 0x23 but its chroma is VU-ordered, and
// swJpegWriteYUVData takes the order from the tag alone (0x23 UV, 0x11 VU).
// Retag for the call; no pixels are touched.
typedef long (*swenc_t)(void*, unsigned char*, int, unsigned long*, void*, int, int);
static swenc_t g_real_swenc = nullptr;
static bool g_swenc_hooked = false;

struct ApsJpegInImageHead {
    int32_t format;
    int32_t width;
    int32_t height;
};

static bool swenc_is_video_wh(int w, int h) {
    int lo = w < h ? w : h, hi = w < h ? h : w;
    return (hi == 1280 && lo == 720) || (hi == 1920 && lo == 1080) ||
           (hi == 3840 && lo == 2160) || (hi == 7680 && lo == 4320);
}

static long wrap_swenc(void* img, unsigned char* out, int cap, unsigned long* len, void* exif,
                       int cs, int jcs) {
    auto* in = static_cast<ApsJpegInImageHead*>(img);
    if (!in || in->format != 0x23 || !swenc_is_video_wh(in->width, in->height) ||
        !fix_on("swenc"))
        return g_real_swenc(img, out, cap, len, exif, cs, jcs);
    in->format = 0x11;
    long rc = g_real_swenc(img, out, cap, len, exif, cs, jcs);
    in->format = 0x23;
    LOGI("sw-jpeg %dx%d encoded as VU", in->width, in->height);
    return rc;
}

static void write_abs_jump(void* at, void* dest) {
    uint32_t* i = (uint32_t*)at;
    i[0] = 0x58000050;
    i[1] = 0xd61f0200;
    memcpy(i + 2, &dest, sizeof(dest));
}

static bool hook_one(const char* name, void* wrap, void** real_out, bool* done) {
    if (*done) return true;
    void* h = dlopen("libAlgoProcess.so", RTLD_NOLOAD);
    if (!h) h = dlopen("libAlgoProcess.so", RTLD_NOW);
    if (!h) return false;
    void* target = dlsym(h, name);
    if (!target) {
        LOGW("%s not found", name);
        return false;
    }
    uint8_t* thunk = (uint8_t*)mmap(nullptr, 4096, PROT_READ | PROT_WRITE | PROT_EXEC,
                                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (thunk == MAP_FAILED) return false;
    memcpy(thunk, target, 16);
    write_abs_jump(thunk + 16, (char*)target + 16);
    *real_out = thunk;

    uintptr_t page = (uintptr_t)target & ~(uintptr_t)0xfff;
    if (mprotect((void*)page, 0x2000, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    write_abs_jump(target, wrap);
    __builtin___clear_cache((char*)target, (char*)target + 16);
    *done = true;
    LOGI("hooked %s (%p)", name, target);
    return true;
}

// cmd-jni defines this find itself (weak), so its own calls go through a
// JUMP_SLOT. cmd-jni loads before libAlgoProcess, so this lands first try.
static const char kMapFindSym[] =
    "_ZNSt6__ndk16__treeINS_12__value_typeINS_12basic_stringIcNS_11char_traitsIcEENS_9allocator"
    "IcEEEENS_6vectorIS7_NS5_IS7_EEEEEENS_19__map_value_compareIS7_SB_NS_4lessIS7_EELb1EEENS5_"
    "ISB_EEE4findIS7_EENS_15__tree_iteratorISB_PNS_11__tree_nodeISB_PvEElEERKT_";
static bool g_mapfind_done = false;
static bool g_mapfind_found = false;
static uint64_t g_mapfind_got = 0;
static uint64_t g_mapfind_func = 0;

static bool hook_mapfind() {
    if (g_mapfind_done) return true;
    uint64_t base;
    if (!module_base("libAPSClient-cmd-jni.so", &base)) return false;
    if (!g_mapfind_found) {
        if (!elf_find_jmpslot(base, 0x200000, kMapFindSym, false, &g_mapfind_got,
                              &g_mapfind_func))
            return false;
        g_mapfind_found = true;
        LOGI("ELF cmd-jni map find GOT=+0x%llx func=+0x%llx", (unsigned long long)g_mapfind_got,
             (unsigned long long)g_mapfind_func);
    }
    uint64_t slot = base + g_mapfind_got;
    void* cur = nullptr;
    if (!got_slot_mapped(slot, &cur) || cur != (void*)(base + g_mapfind_func)) return false;
    // Set before the redirect: a concurrent find must never see a null real.
    g_real_mapfind = (mapfind_t)cur;
    void* old = nullptr;
    if (!got_redirect(slot, (void*)wrap_mapfind, &old)) return false;
    g_mapfind_done = true;
    LOGI("GOT-hooked cmd-jni map find (real=%p)", old);
    return true;
}

// APS labels a result with its buffer's format, reading YUV formats from the
// gralloc handle at +0x2c. Our CAF snapalloc keeps a width there, so the
// HEIF-done result is labelled 0x23 instead of NV21 and the camera SDK drops
// it (onCaptureReceived only routes 17/54/0x7fa30c0a to HEIC): no rename into
// DCIM, defer job never cleared. Relabel that one result.
struct ApsKV {
    std::string key;
    std::string value;
};
typedef int (*setres_t)(void*, int, std::vector<ApsKV>*, void*);
static setres_t g_real_setres = nullptr;

// A JUMP_SLOT in libAlgoProcess for one of its own exports.
struct AlgoGot {
    const char* sym;
    const char* tag;
    void* wrap;
    void** real;
    bool done = false;
    bool found = false;
    uint64_t got = 0;
    uint64_t func = 0;
};

static bool hook_algo_got(AlgoGot* h) {
    if (h->done) return true;
    uint64_t base;
    if (!module_base("libAlgoProcess.so", &base)) return false;
    if (!h->found) {
        if (!elf_find_jmpslot(base, 0x800000, h->sym, false, &h->got, &h->func)) return false;
        h->found = true;
        LOGI("ELF %s GOT=+0x%llx func=+0x%llx", h->tag, (unsigned long long)h->got,
             (unsigned long long)h->func);
    }
    uint64_t slot = base + h->got;
    void* cur = nullptr;
    if (!got_slot_mapped(slot, &cur) || cur != (void*)(base + h->func)) return false;
    // Set before the redirect: a concurrent call must never see a null real.
    *h->real = cur;
    void* old = nullptr;
    if (!got_redirect(slot, h->wrap, &old)) return false;
    h->done = true;
    LOGI("GOT-hooked %s (real=%p)", h->tag, old);
    return true;
}

static int wrap_setres(void* cb, int type, std::vector<ApsKV>* kv, void* extra) {
    int rc = g_real_setres(cb, type, kv, extra);
    if (!kv || !fix_on("heiftype")) return rc;
    ApsKV* bt = nullptr;
    bool heif = false, done = false;
    for (auto& e : *kv) {
        if (e.key == "resultinfo_buffer_type") bt = &e;
        else if (e.key == "resultinfo_heif_encode_in_aps") heif = e.value == "true";
        else if (e.key == "resultinfo_message_type") done = e.value == "3";
    }
    if (heif && done && bt && bt->value == "35") {
        bt->value = "17";
        LOGI("heif result buffer_type 35 -> 17");
    }
    return rc;
}

static AlgoGot g_setres = {"camApsSetResultInfo", "camApsSetResultInfo", (void*)wrap_setres,
                           (void**)&g_real_setres};

// The quick bitmap the Gallery shows first is fillRefBitmap's CPU convert of
// the quick YUV. That buffer is 0x23 allocated as NV21, the converter reads
// chroma as UV (same handle misread), so the preview is Cb/Cr swapped. Hand it
// a VU->UV copy of the chroma plane; the source buffer is not written.
// ApsBufferPlanes: format +0x0, width +0x4, height +0x8, Y +0x18, UV +0x48,
// UV row stride +0x54 (0 = width).
typedef long (*yuv2rgba_t)(void*, void*);
static yuv2rgba_t g_real_yuv2rgba = nullptr;

static long wrap_yuv2rgba(void* planes, void* info) {
    auto* p = reinterpret_cast<uint8_t*>(planes);
    if (!p || !fix_on("rgbuv")) return g_real_yuv2rgba(planes, info);
    int32_t fmt = *reinterpret_cast<int32_t*>(p);
    int32_t w = *reinterpret_cast<int32_t*>(p + 0x4);
    int32_t h = *reinterpret_cast<int32_t*>(p + 0x8);
    auto** yp = reinterpret_cast<uint8_t**>(p + 0x18);
    auto** uvp = reinterpret_cast<uint8_t**>(p + 0x48);
    int32_t uvs = *reinterpret_cast<int32_t*>(p + 0x54);
    if (uvs == 0) uvs = w;
    if (fmt != 0x23 || !*uvp || w <= 0 || h <= 0 || ((w | h) & 1) || uvs < w)
        return g_real_yuv2rgba(planes, info);
    // Already flipped in place by the Quick JPEG un-swap: leave it.
    qj_uv_lock();
    bool done = qj_yuv_already((uint64_t)*yp);
    qj_uv_unlock();
    if (done) return g_real_yuv2rgba(planes, info);

    size_t rows = (size_t)h / 2;
    auto* tmp = static_cast<uint8_t*>(malloc((size_t)uvs * rows));
    if (!tmp) return g_real_yuv2rgba(planes, info);
    uint8_t* src = *uvp;
    for (size_t r = 0; r < rows; r++) {
        const uint8_t* s = src + r * (size_t)uvs;
        uint8_t* d = tmp + r * (size_t)uvs;
        for (int32_t x = 0; x + 1 < w; x += 2) {
            d[x] = s[x + 1];
            d[x + 1] = s[x];
        }
    }
    *uvp = tmp;
    long rc = g_real_yuv2rgba(planes, info);
    *uvp = src;
    free(tmp);
    static int logged = 0;
    if (logged < 3) {
        logged++;
        LOGI("ref bitmap %dx%d chroma VU->UV", w, h);
    }
    return rc;
}

static AlgoGot g_yuv2rgba = {
    "_ZN18APSFormatConverter17yuv420sp2rgbaNeonERK15ApsBufferPlanesRK13buffer_info_t",
    "yuv420sp2rgbaNeon", (void*)wrap_yuv2rgba, (void**)&g_real_yuv2rgba};

static bool hook_proc_req() {
    return hook_one(
        "_ZN6vendor3qti8hardware6camera13offlinecamera14implementation19OfflineCameraClient21"
        "processOfflineRequestEbPPvS6_ii",
        (void*)wrap_proc_req, (void**)&g_real_proc_req, &g_proc_req_hooked);
}

static bool hook_hwjpeg() {
    return hook_one("_ZN7android13hwJpegEncodecEPNS_15AlgoProcessDataEPvihii",
                    (void*)wrap_hwjpeg, (void**)&g_real_hwjpeg, &g_hwjpeg_hooked);
}

static bool hook_dumpqj() {
    return hook_one(
        "_ZN20APSRefFrameProcessor19dumpQuickJpegIfNeedEPN7android15AlgoProcessDataEi",
        (void*)wrap_dumpqj, (void**)&g_real_dumpqj, &g_dumpqj_hooked);
}

static bool hook_swenc() {
    return hook_one(
        "_ZN7android14sw_encode_dataEPNS_14APSJpegInImageEPhiPmP11APSExifData13ApsColorSpace"
        "13J_COLOR_SPACE",
        (void*)wrap_swenc, (void**)&g_real_swenc, &g_swenc_hooked);
}

static void try_install() {
    uint64_t base;

    if (!g_p010_done && module_base("libAlgoProcess.so", &base)) {
        if (!g_p010_found) {
            uint64_t got = 0, func = 0;
            if (elf_find_jmpslot(base, 0x800000, "p010LSB2MSBNeon", true, &got, &func)) {
                g_p010_got = got;
                g_p010_func = func;
                g_p010_found = true;
                LOGI("ELF p010LSB2MSBNeon GOT=+0x%llx func=+0x%llx", (unsigned long long)got,
                     (unsigned long long)func);
            }
        }
        if (g_p010_found) {
            uint64_t slot = base + g_p010_got;
            void* expect = (void*)(base + g_p010_func);
            void* cur = nullptr;
            if (got_slot_mapped(slot, &cur) && cur == expect) {
                void* old = nullptr;
                if (got_redirect(slot, (void*)wrap_p010, &old)) {
                    g_real_p010 = (p010_t)old;
                    LOGI("GOT-hooked p010 (real=%p)", old);
                    g_p010_done = true;
                }
            }
        }
    }

    hook_dlsym_in("libAlgoInterface.so", 0x2800000, &g_dlsym_iface_done, &g_dlsym_iface_found,
                  &g_dlsym_iface_got);
    hook_dlsym_in("libAlgoProcess.so", 0x800000, &g_dlsym_proc_done, &g_dlsym_proc_found,
                  &g_dlsym_proc_got);
    hook_dlsym_in("libarcsoft_dualcam_bokeh_api.so", 0x800000, &g_dlsym_bokeh_done,
                  &g_dlsym_bokeh_found, &g_dlsym_bokeh_got);
    hook_proc_req();
    hook_hwjpeg();
    hook_dumpqj();
    hook_swenc();
    hook_mapfind();
    hook_algo_got(&g_setres);
    hook_algo_got(&g_yuv2rgba);
    patch_cached_tfrsn();
    qj_guard_refresh();
}

static void* poller(void*) {
    for (int i = 0; i < 24000; i++) {
        try_install();
        uint64_t fusion = 0;
        bool have_fusion = module_base("libarcsoft_turbo_fusion_raw_super_night.so", &fusion);
        if (g_p010_done && g_dlsym_iface_done && g_dlsym_proc_done && g_proc_req_hooked &&
            g_hwjpeg_hooked && (g_mapfind_done || i > 2400) && ((g_setres.done && g_yuv2rgba.done) || i > 2400) &&
            (g_tfrsn_patched || g_tfrsn_gaveup || (!have_fusion && i > 200)))
            break;
        usleep(25 * 1000);
    }
    if (!g_p010_done || !g_dlsym_iface_done)
        LOGW("install incomplete: p010=%d iface_dlsym=%d proc_dlsym=%d tfrsn=%d", g_p010_done,
             g_dlsym_iface_done, g_dlsym_proc_done, g_tfrsn_patched);
    return nullptr;
}

// cameraserver also loads libAlgoProcess.so, and with it this library, but the
// APS pipeline we fix runs in the camera app. Most of our targets never load in
// cameraserver, so the poller never finishes early there: it rescanned
// /proc/self/maps every 25 ms for its full ~15 minutes after every boot
// (~45% of a core) and built RWX thunks that hit execmem denials.
static bool in_cameraserver() {
    char buf[64] = {};
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return false;
    const char* name = strrchr(buf, '/');
    return strcmp(name ? name + 1 : buf, "cameraserver") == 0;
}

__attribute__((constructor)) static void apsfixup_init() {
    if (in_cameraserver()) return;
    LOGI("libapsfixup loaded (pid %d) RAW/HDR/DCIR wrap, TFRSN, qj-uv", getpid());
    try_install();
    pthread_t t;
    pthread_create(&t, nullptr, poller, nullptr);
    pthread_detach(t);
}
