#pragma once

#include "annex_b.h"
#include <va/va.h>

namespace video {

// AV1 OBU payloads are MSB first, with no Annex B escaping. Reserve a
// fixed-length leb128 for the final size; tile bytes never need moving.
class Obu {
    Packet &out;
    unsigned used = 0;
    bool valid;

public:
    unsigned payload;
    Obu(Packet &packet, unsigned type) : out(packet) {
        uint8_t prefix[5] = {uint8_t((type << 3) | 2)};
        valid = out.append(prefix, sizeof(prefix));
        payload = out.size;
    }

    void bits(unsigned value, unsigned n = 1) {
        while (n) {
            if (!used) {
                uint8_t zero = 0;
                if (!valid || !out.append(&zero, 1)) { valid = false; return; }
            }
            out.data[out.size - 1] |= ((value >> --n) & 1) << (7 - used);
            used = (used + 1) % 8;
        }
    }
    unsigned position() const { return out.size * 8 - ((8 - used) % 8); }
    void align() { used = 0; }
    bool ok() const { return valid; }
    static void finish(Packet &out, unsigned start) {
        unsigned bytes = out.size - start;
        for (unsigned i = 0; i < 4; i++) {
            out.data[start - 4 + i] = (bytes & 127) | (i == 3 ? 0 : 128);
            bytes >>= 7;
        }
    }

    void ns(unsigned v, unsigned n) {
        if (!n || v >= n) { valid = false; return; }
        unsigned w = 32 - __builtin_clz(n);
        unsigned m = (1u << w) - n;
        if (v < m) bits(v, w - 1);
        else bits(v + m, w);
    }

    // Inverse of decode_signed_subexp_with_ref for global motion.
    void motion(int value, int reference, int mx) {
        if (value < -mx || value > mx || reference < -mx || reference > mx) {
            valid = false;
            return;
        }
        if (reference > 0) { reference = -reference; value = -value; }
        int r = reference + mx, v = value + mx;
        int code = v > 2 * r ? v : v >= r ? 2 * (v - r) : 2 * (r - v) - 1;
        int remaining = 2 * mx + 1;
        for (unsigned i = 0; ; ++i) {
            unsigned width = i ? i + 2 : 3;
            int group = 1 << width;
            if (remaining <= 3 * group) { ns(code, remaining); return; }
            bits(code >= group);
            if (code < group) { bits(code, width); return; }
            remaining -= group;
            code -= group;
        }
    }
};

struct Av1 {
    using Picture = VADecPictureParameterBufferAV1;
    using Slice = VASliceParameterBufferAV1;
    struct Reference {
        VASurfaceID id = VA_INVALID_ID;
        unsigned hint = 0;
        int32_t motion[7][6]{};
    };
    Reference refs[8];
    Picture picture{};
    unsigned payload = 0, refresh_bit = 0, tiles = 0;

    static unsigned log2_up(unsigned n) {
        return n <= 1 ? 0 : 32 - __builtin_clz(n - 1);
    }
    bool sequence(Packet &out, unsigned w, unsigned h) const {
        auto s = picture.seq_info_fields.fields;
        Obu b(out, 1);
        b.bits(0, 12); // profile 0, video, no timing, one operating point
        b.bits(0, 12);
        b.bits(w * h > 1920 * 1088 ? 13 : 9, 5); b.bits(0);
        unsigned x = log2_up(w), y = log2_up(h);
        b.bits(x - 1, 4); b.bits(y - 1, 4);
        b.bits(w - 1, x); b.bits(h - 1, y);
        b.bits(0);
        b.bits(s.use_128x128_superblock);
        b.bits(s.enable_filter_intra); b.bits(s.enable_intra_edge_filter);
        b.bits(s.enable_interintra_compound); b.bits(s.enable_masked_compound);
        b.bits(1); // warped motion selection signalled per picture
        b.bits(s.enable_dual_filter); b.bits(s.enable_order_hint);
        if (s.enable_order_hint) { b.bits(s.enable_jnt_comp); b.bits(1); }
        b.bits(1); b.bits(1); // per-frame screen tools and integer motion
        if (s.enable_order_hint) b.bits(picture.order_hint_bits_minus_1, 3);
        b.bits(0); b.bits(s.enable_cdef); b.bits(1); // no superres, explicit restoration
        b.bits(0, 3); b.bits(s.color_range); b.bits(0, 2);
        b.bits(1); b.bits(0); // separate UV deltas, no grain synthesis
        b.bits(1); // trailing one
        if (!b.ok()) return false;
        Obu::finish(out, b.payload);
        return true;
    }

    bool geometry(Obu &b, unsigned w, unsigned h) const {
        const auto &p = picture;
        unsigned sb = p.seq_info_fields.fields.use_128x128_superblock ? 128 : 64;
        unsigned cols = (w + sb - 1) / sb, rows = (h + sb - 1) / sb;
        unsigned area = 4096 * 2304 / (sb * sb);
        unsigned min_cols = log2_up((cols + 4096 / sb - 1) / (4096 / sb));
        unsigned min_tiles = log2_up((cols * rows + area - 1) / area);
        if (min_tiles < min_cols) min_tiles = min_cols;
        if (!p.tile_cols || !p.tile_rows || p.tile_cols > 64 || p.tile_rows > 64 ||
            p.tile_cols * p.tile_rows > 512 || p.context_update_tile_id >= p.tile_cols * p.tile_rows)
            return false;
        unsigned x = log2_up(p.tile_cols), y = log2_up(p.tile_rows);
        auto uniform = p.pic_info_fields.bits.uniform_tile_spacing_flag;
        b.bits(uniform);
        if (uniform) {
            auto partition = [&](unsigned count, unsigned size, unsigned shift, unsigned min) {
                if (shift < min || shift > log2_up(size)) return false;
                unsigned step = (size + (1u << shift) - 1) >> shift;
                if ((size + step - 1) / step != count) return false;
                for (unsigned i = min; i < shift; ++i) b.bits(1);
                if (shift < log2_up(size)) b.bits(0);
                return true;
            };
            if (!partition(p.tile_cols, cols, x, min_cols) ||
                !partition(p.tile_rows, rows, y, min_tiles > x ? min_tiles - x : 0)) return false;
        } else {
            unsigned widest = 0, remaining = cols;
            for (int i = 0; i < p.tile_cols; ++i) {
                unsigned n = i + 1 == p.tile_cols ? remaining : p.width_in_sbs_minus_1[i] + 1;
                if (!n || n > remaining) return false;
                b.ns(n - 1, remaining);
                if (n > widest) widest = n;
                remaining -= n;
            }
            unsigned limit = (min_tiles ? (cols * rows) >> (min_tiles + 1) : cols * rows) / widest;
            if (!limit) limit = 1;
            remaining = rows;
            for (int i = 0; i < p.tile_rows; ++i) {
                unsigned n = i + 1 == p.tile_rows ? remaining : p.height_in_sbs_minus_1[i] + 1;
                if (!n || n > remaining || n > limit) return false;
                b.ns(n - 1, remaining < limit ? remaining : limit);
                remaining -= n;
            }
        }
        if (x + y) { b.bits(p.context_update_tile_id, x + y); b.bits(3, 2); }
        return true;
    }

    bool quantization(Obu &b, bool primary) const {
        const auto &p = picture;
        auto q = p.qmatrix_fields.bits;
        auto mode = p.mode_control_fields.bits;
        b.bits(p.base_qindex, 8);
        auto delta = [&](int v) { b.bits(v != 0); if (v) b.bits(v, 7); };
        delta(p.y_dc_delta_q);
        b.bits(1);
        delta(p.u_dc_delta_q); delta(p.u_ac_delta_q);
        delta(p.v_dc_delta_q); delta(p.v_ac_delta_q);
        b.bits(q.using_qmatrix);
        if (q.using_qmatrix) {
            b.bits(q.qm_y, 4); b.bits(q.qm_u, 4); b.bits(q.qm_v, 4);
        }
        auto seg = p.seg_info.segment_info_fields.bits;
        b.bits(seg.enabled);
        if (seg.enabled) {
            if (primary) {
                b.bits(seg.update_map);
                if (seg.update_map) b.bits(seg.temporal_update);
                b.bits(seg.update_data);
            }
            if (!primary || seg.update_data) {
                static constexpr unsigned widths[] = {9, 7, 7, 7, 7, 3, 0, 0};
                for (int i = 0; i < 8; i++) for (int j = 0; j < 8; j++) {
                    bool enabled = p.seg_info.feature_mask[i] & (1u << j);
                    b.bits(enabled);
                    if (enabled) b.bits(p.seg_info.feature_data[i][j], widths[j]);
                }
            }
        }
        if (p.base_qindex) b.bits(mode.delta_q_present_flag);
        if (mode.delta_q_present_flag) {
            b.bits(mode.log2_delta_q_res, 2);
            if (!p.pic_info_fields.bits.allow_intrabc) {
                b.bits(mode.delta_lf_present_flag);
                if (mode.delta_lf_present_flag) {
                    b.bits(mode.log2_delta_lf_res, 2);
                    b.bits(mode.delta_lf_multi);
                }
            }
        }
        if (p.y_dc_delta_q || p.u_dc_delta_q || p.u_ac_delta_q || p.v_dc_delta_q || p.v_ac_delta_q)
            return false;
        for (int i = 0; i < 8; ++i) {
            int offset = seg.enabled && (p.seg_info.feature_mask[i] & 1) ? p.seg_info.feature_data[i][0] : 0;
            if (p.base_qindex + offset > 0) return false;
        }
        return true;
    }

    void filters(Obu &b) const {
        const auto &p = picture;
        auto f = p.loop_filter_info_fields.bits;
        b.bits(p.filter_level[0], 6); b.bits(p.filter_level[1], 6);
        if (p.filter_level[0] || p.filter_level[1]) {
            b.bits(p.filter_level_u, 6); b.bits(p.filter_level_v, 6);
        }
        b.bits(f.sharpness_level, 3);
        b.bits(f.mode_ref_delta_enabled);
        if (f.mode_ref_delta_enabled) {
            b.bits(f.mode_ref_delta_update);
            if (f.mode_ref_delta_update) {
                for (int v : p.ref_deltas) { b.bits(1); b.bits(v, 7); }
                for (int v : p.mode_deltas) { b.bits(1); b.bits(v, 7); }
            }
        }
        if (p.seq_info_fields.fields.enable_cdef) {
            b.bits(p.cdef_damping_minus_3, 2); b.bits(p.cdef_bits, 2);
            for (int i = 0; i < (1 << p.cdef_bits); ++i) {
                b.bits(p.cdef_y_strengths[i], 6);
                b.bits(p.cdef_uv_strengths[i], 6);
            }
        }
        auto r = p.loop_restoration_fields.bits;
        static constexpr unsigned restoration[] = {0, 2, 3, 1};
        b.bits(restoration[r.yframe_restoration_type], 2);
        b.bits(restoration[r.cbframe_restoration_type], 2);
        b.bits(restoration[r.crframe_restoration_type], 2);
        bool chroma = r.cbframe_restoration_type || r.crframe_restoration_type;
        if (chroma || r.yframe_restoration_type) {
            if (!p.seq_info_fields.fields.use_128x128_superblock) b.bits(r.lr_unit_shift > 0);
            if (r.lr_unit_shift) b.bits(r.lr_unit_shift > 1);
            if (chroma) b.bits(r.lr_uv_shift);
        }
    }

    bool skip_allowed() const {
        const auto &p = picture;
        if (!p.seq_info_fields.fields.enable_order_hint || !p.mode_control_fields.bits.reference_select)
            return false;
        unsigned sign = 1u << p.order_hint_bits_minus_1;
        auto distance = [sign](unsigned a, unsigned b) {
            unsigned d = a - b;
            return int(d & (sign - 1)) - int(d & sign);
        };
        int forward = -1;
        bool backward = false;
        for (int i : p.ref_frame_idx) {
            int d = distance(refs[i].hint, p.order_hint);
            if (d > 0) backward = true;
            if (d < 0 && (forward < 0 || distance(refs[i].hint, refs[forward].hint) > 0)) forward = i;
        }
        if (forward < 0) return false;
        if (backward) return true;
        for (int i : p.ref_frame_idx)
            if (distance(refs[i].hint, refs[forward].hint) < 0) return true;
        return false;
    }

    bool motion(Obu &b, const Reference *primary) const {
        for (int i = 0; i < 7; ++i) {
            auto &m = picture.wm[i];
            unsigned type = m.wmtype;
            if (type > 3) return false;
            b.bits(type != 0);
            if (!type) continue;
            b.bits(type == 2);
            if (type != 2) b.bits(type == 1);
            auto write = [&](int j, unsigned ab, unsigned prec) {
                int bias = j == 2 || j == 5 ? 1 << prec : 0;
                int ref = primary ? primary->motion[i][j] >> (16 - prec) : bias;
                int v = m.wmmat[j] >> (16 - prec);
                b.motion(v - bias, ref - bias, 1 << ab);
            };
            if (type >= 2) {
                write(2, 12, 15); write(3, 12, 15);
                if (type == 3) { write(4, 12, 15); write(5, 12, 15); }
            }
            unsigned coarse = !picture.pic_info_fields.bits.allow_high_precision_mv;
            for (int j = 0; j < 2; ++j) {
                if (type == 1) write(j, 9 - coarse, 3 - coarse);
                else write(j, 12, 6);
            }
        }
        return true;
    }

    bool key() const { return picture.pic_info_fields.bits.frame_type == 0; }
    unsigned count() const { return picture.tile_cols * picture.tile_rows; }

    bool header(Packet &out, unsigned w, unsigned h) {
        const auto &p = picture;
        auto f = p.pic_info_fields.bits;
        auto s = p.seq_info_fields.fields;
        if (p.profile || p.bit_depth_idx || s.mono_chrome || !s.subsampling_x || !s.subsampling_y ||
            p.frame_width_minus1 + 1u != w || p.frame_height_minus1 + 1u != h ||
            f.large_scale_tile || f.use_superres || f.frame_type > 1 || (key() && !f.show_frame) ||
            p.film_grain_info.film_grain_info_fields.bits.apply_grain ||
            p.cdef_bits > 3 || p.order_hint_bits_minus_1 > 7 || p.primary_ref_frame > 7)
            return false;
        if (key() && !sequence(out, w, h)) return false;
        if (!key()) for (unsigned slot : p.ref_frame_idx) {
            if (slot >= 8 || refs[slot].id == VA_INVALID_ID || refs[slot].id != p.ref_frame_map[slot])
                return false;
        }
        Obu b(out, 6);
        payload = b.payload;
        tiles = 0;
        b.bits(0); b.bits(f.frame_type, 2);
        // Materialize hidden references too. VA selects which surfaces to present.
        b.bits(1);
        if (!key()) b.bits(f.error_resilient_mode);
        b.bits(f.disable_cdf_update);
        b.bits(f.allow_screen_content_tools);
        if (f.allow_screen_content_tools) b.bits(f.force_integer_mv);
        b.bits(0);
        unsigned hints = s.enable_order_hint ? p.order_hint_bits_minus_1 + 1 : 0;
        b.bits(p.order_hint, hints);
        const Reference *primary = nullptr;
        if (!key()) {
            if (!f.error_resilient_mode) {
                b.bits(p.primary_ref_frame, 3);
                if (p.primary_ref_frame < 7) primary = &refs[p.ref_frame_idx[p.primary_ref_frame]];
            }
            refresh_bit = b.position();
            b.bits(0, 8);
            if (f.error_resilient_mode) for (const auto &ref : refs) b.bits(ref.hint, hints);
            if (hints) b.bits(0);
            for (unsigned slot : p.ref_frame_idx) b.bits(slot, 3);
        }
        b.bits(0); // render size equals coded size
        if (key()) {
            if (f.allow_screen_content_tools) b.bits(f.allow_intrabc);
        } else {
            if (!f.force_integer_mv) b.bits(f.allow_high_precision_mv);
            b.bits(p.interp_filter == 4);
            if (p.interp_filter != 4) b.bits(p.interp_filter, 2);
            b.bits(f.is_motion_mode_switchable);
            if (hints && !f.error_resilient_mode) b.bits(f.use_ref_frame_mvs);
        }
        if (!f.disable_cdf_update) b.bits(f.disable_frame_end_update_cdf);
        if (!geometry(b, w, h)) return false;
        bool lossless = quantization(b, primary != nullptr);
        if (!lossless && !f.allow_intrabc) filters(b);
        auto mode = p.mode_control_fields.bits;
        if (!lossless) b.bits(mode.tx_mode == 2);
        if (!key()) {
            b.bits(mode.reference_select);
            if (skip_allowed()) b.bits(mode.skip_mode_present);
            if (!f.error_resilient_mode) b.bits(f.allow_warped_motion);
        }
        b.bits(mode.reduced_tx_set_used);
        if (!key() && !motion(b, primary)) return false;
        b.align();
        if (count() > 1) b.bits(0, 8); // one tile group covering all tiles
        return b.ok();
    }

    bool tile(Packet &out, const Slice &sl, const uint8_t *data) {
        if (!sl.slice_data_size || tiles >= count() || sl.tile_column >= picture.tile_cols ||
            sl.tile_row * picture.tile_cols + unsigned(sl.tile_column) != tiles) return false;
        uint32_t size = sl.slice_data_size - 1;
        if (++tiles != count() && !out.append(&size, sizeof(size))) return false;
        if (!out.append(data, sl.slice_data_size)) return false;
        if (tiles == count()) Obu::finish(out, payload);
        return true;
    }

    // The VA picture has the input reference map, not refresh_frame_flags.
    // The next picture's map specifies precisely where this picture went.
    unsigned refresh(const Picture *next) const {
        if (key()) return 255;
        unsigned mask = 0;
        if (next && next->pic_info_fields.bits.frame_type != 0)
            for (int i = 0; i < 8; ++i)
                if (next->ref_frame_map[i] == picture.current_frame) mask |= 1u << i;
        return mask;
    }

    void commit(uint8_t *packet, unsigned mask) {
        if (!key()) {
            for (unsigned i = 0; i < 8; ++i) {
                unsigned pos = refresh_bit + i;
                unsigned bit = 128u >> (pos % 8);
                auto &octet = packet[pos / 8];
                octet = (octet & ~bit) | (mask & (128u >> i) ? bit : 0);
            }
        }
        for (int i = 0; i < 8; ++i) if (mask & (1u << i)) {
            auto &ref = refs[i];
            ref.id = picture.current_frame;
            ref.hint = picture.order_hint;
            for (int j = 0; j < 7; ++j) {
                if (picture.wm[j].wmtype == VAAV1TransformationIdentity) {
                    for (int k = 0; k < 6; ++k) ref.motion[j][k] = (k == 2 || k == 5) ? 65536 : 0;
                } else memcpy(ref.motion[j], picture.wm[j].wmmat, sizeof(ref.motion[j]));
            }
        }
    }
};
}
