#pragma once

#include "annex_b.h"
#include <va/va.h>

namespace video {
struct Avc {
    using Slice = VASliceParameterBufferH264;
    VAPictureParameterBufferH264 picture{};
    VAIQMatrixBufferH264 matrix{};
    bool has_matrix = false;
    unsigned slices = 0, pps_id = 0;

    bool sequence(Packet &out, unsigned profile, unsigned w, unsigned h) const {
        const auto &p = picture;
        auto s = p.seq_fields.bits;
        if (s.chroma_format_idc != 1 || p.bit_depth_luma_minus8 || p.bit_depth_chroma_minus8 ||
            !s.frame_mbs_only_flag || p.pic_fields.bits.field_pic_flag ||
            (w + 15) / 16 != p.picture_width_in_mbs_minus1 + 1u ||
            (h + 15) / 16 != p.picture_height_in_mbs_minus1 + 1u ||
            p.num_ref_frames > 16 || (s.pic_order_cnt_type != 0 && s.pic_order_cnt_type != 2))
            return false;
        Rbsp b(out);
        b.bits(0x67, 8);
        b.bits(profile, 8);
        b.bits(profile == 66 ? 0xc0 : 0, 8);
        b.bits(w * h > 1920 * 1088 ? 52 : 42, 8);
        b.ue(0); // seq_parameter_set_id
        if (profile == 100) {
            b.ue(1); b.ue(0); b.ue(0); // 4:2:0, eight bits
            b.bits(0); b.bits(0);
        }
        b.ue(s.log2_max_frame_num_minus4);
        b.ue(s.pic_order_cnt_type);
        if (!s.pic_order_cnt_type) b.ue(s.log2_max_pic_order_cnt_lsb_minus4);
        b.ue(p.num_ref_frames);
        b.bits(s.gaps_in_frame_num_value_allowed_flag);
        b.ue(p.picture_width_in_mbs_minus1);
        b.ue(p.picture_height_in_mbs_minus1);
        b.bits(1); b.bits(s.direct_8x8_inference_flag);
        // VA surfaces contain coded samples. The player owns display cropping.
        b.bits(0);
        // Only constrained baseline and POC type 2 guarantee decode order.
        // VA supplies no VUI reorder limit for other streams.
        bool ordered = profile == 66 || s.pic_order_cnt_type == 2;
        b.bits(ordered);
        if (!ordered) return b.finish();
        b.bits(0, 8); // no aspect ratio, overscan, colour, timing, HRD or pic_struct
        b.bits(1); b.bits(1); // bitstream restriction, motion vectors over boundaries
        b.ue(2); b.ue(1); b.ue(16); b.ue(16);
        b.ue(0); b.ue(p.num_ref_frames);
        return b.finish();
    }

    static bool scaling(Rbsp &b, const uint8_t *list, int side) {
        int previous = 8;
        for (int diagonal = 0; diagonal < 2 * side - 1; ++diagonal) {
            for (int step = 0; step < side; ++step) {
                int x = diagonal & 1 ? side - 1 - step : step;
                int y = diagonal - x;
                if (y < 0 || y >= side) continue;
                int value = list[y * side + x];
                if (!value) return false;
                b.se(((value - previous + 384) & 255) - 128);
                previous = value;
            }
        }
        return true;
    }

    bool parameters(Packet &out, unsigned profile, const VASliceParameterBufferH264 &sl) const {
        const auto &p = picture;
        auto f = p.pic_fields.bits;
        Rbsp b(out);
        b.bits(0x68, 8);
        b.ue(pps_id); b.ue(0);
        b.bits(f.entropy_coding_mode_flag);
        b.bits(f.pic_order_present_flag);
        b.ue(0); // no slice groups
        b.ue(sl.num_ref_idx_l0_active_minus1);
        b.ue(sl.num_ref_idx_l1_active_minus1);
        b.bits(f.weighted_pred_flag);
        b.bits(f.weighted_bipred_idc, 2);
        b.se(p.pic_init_qp_minus26);
        b.se(p.pic_init_qs_minus26);
        b.se(p.chroma_qp_index_offset);
        b.bits(f.deblocking_filter_control_present_flag);
        b.bits(f.constrained_intra_pred_flag);
        b.bits(f.redundant_pic_cnt_present_flag);
        if (profile == 100) {
            b.bits(f.transform_8x8_mode_flag);
            bool custom = false;
            if (has_matrix) {
                for (auto &list : matrix.ScalingList4x4)
                    for (auto value : list) custom |= value != 16;
                if (f.transform_8x8_mode_flag)
                    for (auto &list : matrix.ScalingList8x8)
                        for (auto value : list) custom |= value != 16;
            }
            b.bits(custom);
            if (custom) {
                for (auto &list : matrix.ScalingList4x4) {
                    b.bits(1);
                    if (!scaling(b, list, 4)) return false;
                }
                if (f.transform_8x8_mode_flag) {
                    for (auto &list : matrix.ScalingList8x8) {
                        b.bits(1);
                        if (!scaling(b, list, 8)) return false;
                    }
                }
            }
            b.se(p.second_chroma_qp_index_offset);
        }
        return b.finish();
    }

    bool append(Packet &out, unsigned profile, unsigned w, unsigned h,
                const Slice &sl, const uint8_t *nal) {
        if (sl.slice_data_size < 2) return false;
        unsigned kind = nal[0] & 31;
        if ((nal[0] & 128) || (kind != 1 && kind != 5)) return false;
        SliceHeader header(nal + 1, sl.slice_data_size - 1);
        unsigned mb, type, id;
        if (!header.ue(mb) || !header.ue(type) || !header.ue(id) || id > 255 ||
            mb != sl.first_mb_in_slice || type > 9 || type % 5 != sl.slice_type % 5)
            return false;
        if (!slices) {
            pps_id = id;
            if (kind == 5 && !sequence(out, profile, w, h)) return false;
            if (!parameters(out, profile, sl)) return false;
        } else if (pps_id != id) return false;
        ++slices;
        return out.start() && out.append(nal, sl.slice_data_size);
    }
};
}
