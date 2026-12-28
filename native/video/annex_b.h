#pragma once

#include <cstdint>
#include <cstring>

namespace video {

// Only parameter sets are rebuilt. Slice data already includes emulation
// prevention bytes, so append it verbatim after the Annex B start code.
struct Packet {
    uint8_t *data;
    unsigned capacity, size;

    bool append(const void *src, unsigned n) {
        if (n > capacity - size) return false;
        memcpy(data + size, src, n);
        size += n;
        return true;
    }

    bool start() {
        static constexpr uint8_t prefix[] = {0, 0, 0, 1};
        return append(prefix, sizeof(prefix));
    }
};

class Rbsp {
    Packet &out;
    unsigned zeros = 0, used = 0;
    uint8_t current = 0;
    bool valid;

public:
    explicit Rbsp(Packet &packet) : out(packet), valid(out.start()) {}

    void bits(unsigned value, unsigned count = 1) {
        while (count) {
            current = (current << 1) | ((value >> --count) & 1);
            if (++used < 8) continue;
            if (zeros == 2 && current <= 3) {
                uint8_t escape = 3;
                valid = valid && out.append(&escape, 1);
                zeros = 0;
            }
            valid = valid && out.append(&current, 1);
            zeros = current ? 0 : zeros + 1;
            used = current = 0;
        }
    }
    void ue(unsigned value) {
        if (value == UINT32_MAX) { valid = false; return; }
        unsigned n = 31 - __builtin_clz(value + 1);
        bits(0, n);
        bits(value + 1, n + 1);
    }
    void se(int value) { ue(value <= 0 ? 0u - 2u * value : 2u * value - 1); }
    bool finish() {
        bits(1);
        if (used) bits(0, 8 - used);
        return valid;
    }
};

// Read a bounded prefix of a slice header, skipping emulation prevention.
class SliceHeader {
    const uint8_t *data;
    unsigned length, zeros = 0, left = 0;
    uint8_t value = 0;

    bool bit(unsigned &v) {
        if (!left) {
            if (!length) return false;
            if (zeros == 2 && *data == 3) {
                if (!--length) return false;
                ++data;
                zeros = 0;
            }
            value = *data++;
            --length;
            zeros = value ? 0 : zeros + 1;
            left = 8;
        }
        v = (value >> --left) & 1;
        return true;
    }
public:
    SliceHeader(const uint8_t *p, unsigned n) : data(p), length(n) {}
    bool flag(unsigned &v) { return bit(v); }
    bool ue(unsigned &v) {
        unsigned n = 0, b;
        do {
            if (!bit(b)) return false;
            if (!b && ++n > 31) return false;
        } while (!b);
        v = 1;
        while (n--) {
            if (!bit(b)) return false;
            v = (v << 1) | b;
        }
        --v;
        return true;
    }
};
}
