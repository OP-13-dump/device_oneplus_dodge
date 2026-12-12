/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include <cstddef>
#include <functional>
#include <string_view>

// std::__1::__hash_memory(void const*, unsigned long), exported by newer libc++ only.
// The blob only hashes the string keys of its own unordered_maps with it, so the value
// does not have to match the one from libc++.
extern "C" size_t _ZNSt3__113__hash_memoryEPKvm(const void* ptr, size_t size) {
    return std::hash<std::string_view>{}(
            std::string_view(static_cast<const char*>(ptr), size));
}
