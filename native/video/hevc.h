#pragma once

#include "annex_b.h"
#include <va/va.h>

namespace video {
struct Hevc {
    using Slice = VASliceParameterBufferHEVC;
    VAPictureParameterBufferHEVC picture{};
    VAIQMatrixBufferHEVC matrix{};
    bool has_matrix = false;
    unsigned slices = 0, pps_id = 0;

    void profile(Rbsp &b) const {
        b.bits(1, 8); // Main, main tier
        b.bits(0x60000000, 32);
        b.bits(0x9000, 16); b.bits(0, 32); // progressive, frame only
        b.bits(picture.pic_width_in_luma_samples * picture.pic_height_in_luma_samples >
               1920 * 1088 ? 153 : 123, 8);
    }

    void ordering(Rbsp &b) const {
        b.bits(0); // one temporal layer
        unsigned dpb = picture.sps_max_dec_pic_buffering_minus1;
        b.ue(dpb);
        b.ue(picture.pic_fields.bits.NoPicReorderingFlag ? 0 : dpb);
        b.ue(0);
    }

    bool sequence(Packet &out) const {
        const auto &p = picture;
        auto f = p.pic_fields.bits;
        auto s = p.slice_parsing_fields.bits;
        Rbsp v(out);
        v.bits(0x4001, 16); // VPS
        v.bits(0x0c01, 16); v.bits(0xffff, 16);
        profile(v);
        ordering(v);
        v.bits(0, 6); v.ue(0); v.bits(0); v.bits(0);
        if (!v.finish()) return false;

        Rbsp b(out);
        b.bits(0x4201, 16); // SPS
        b.bits(1, 8);
        profile(b);
        b.ue(0); b.ue(1);
        b.ue(p.pic_width_in_luma_samples); b.ue(p.pic_height_in_luma_samples);
        b.bits(0); b.ue(0); b.ue(0);
        b.ue(p.log2_max_pic_order_cnt_lsb_minus4);
        ordering(b);
        b.ue(p.log2_min_luma_coding_block_size_minus3);
        b.ue(p.log2_diff_max_min_luma_coding_block_size);
        b.ue(p.log2_min_transform_block_size_minus2);
        b.ue(p.log2_diff_max_min_transform_block_size);
        b.ue(p.max_transform_hierarchy_depth_inter);
        b.ue(p.max_transform_hierarchy_depth_intra);
        b.bits(f.scaling_list_enabled_flag);
        if (f.scaling_list_enabled_flag) b.bits(0); // effective lists in PPS
        b.bits(f.amp_enabled_flag);
        b.bits(s.sample_adaptive_offset_enabled_flag);
        b.bits(f.pcm_enabled_flag);
        if (f.pcm_enabled_flag) {
            b.bits(p.pcm_sample_bit_depth_luma_minus1, 4);
            b.bits(p.pcm_sample_bit_depth_chroma_minus1, 4);
            b.ue(p.log2_min_pcm_luma_coding_block_size_minus3);
            b.ue(p.log2_diff_max_min_pcm_luma_coding_block_size);
            b.bits(f.pcm_loop_filter_disabled_flag);
        }
        b.ue(0); // reference picture sets carried in the slices
        b.bits(s.long_term_ref_pics_present_flag);
        if (s.long_term_ref_pics_present_flag) b.ue(0);
        b.bits(s.sps_temporal_mvp_enabled_flag);
        b.bits(f.strong_intra_smoothing_enabled_flag);
        b.bits(0); b.bits(0); // no VUI or extensions
        return b.finish();
    }

    static bool list(Rbsp &b, const uint8_t *values, int side, int dc = -1) {
        b.bits(1);
        if (!dc) return false;
        if (dc > 0) b.se(dc - 8);
        int previous = dc > 0 ? dc : 8;
        for (int diagonal = 0; diagonal < 2 * side - 1; ++diagonal) {
            for (int x = 0; x < side; ++x) {
                int y = diagonal - x;
                if (y < 0 || y >= side) continue;
                int value = values[y * side + x];
                if (!value) return false;
                b.se(((value - previous + 384) & 255) - 128);
                previous = value;
            }
        }
        return true;
    }

    bool parameters(Packet &out) const {
        const auto &p = picture;
        auto f = p.pic_fields.bits;
        auto s = p.slice_parsing_fields.bits;
        Rbsp b(out);
        b.bits(0x4401, 16);
        b.ue(pps_id); b.ue(0);
        b.bits(s.dependent_slice_segments_enabled_flag);
        b.bits(s.output_flag_present_flag);
        b.bits(p.num_extra_slice_header_bits, 3);
        b.bits(f.sign_data_hiding_enabled_flag);
        b.bits(s.cabac_init_present_flag);
        b.ue(p.num_ref_idx_l0_default_active_minus1);
        b.ue(p.num_ref_idx_l1_default_active_minus1);
        b.se(p.init_qp_minus26);
        b.bits(f.constrained_intra_pred_flag);
        b.bits(f.transform_skip_enabled_flag);
        b.bits(f.cu_qp_delta_enabled_flag);
        if (f.cu_qp_delta_enabled_flag) b.ue(p.diff_cu_qp_delta_depth);
        b.se(p.pps_cb_qp_offset); b.se(p.pps_cr_qp_offset);
        b.bits(s.pps_slice_chroma_qp_offsets_present_flag);
        b.bits(f.weighted_pred_flag); b.bits(f.weighted_bipred_flag);
        b.bits(f.transquant_bypass_enabled_flag);
        b.bits(f.tiles_enabled_flag);
        b.bits(f.entropy_coding_sync_enabled_flag);
        if (f.tiles_enabled_flag) {
            if (p.num_tile_columns_minus1 > 19 || p.num_tile_rows_minus1 > 21) return false;
            b.ue(p.num_tile_columns_minus1); b.ue(p.num_tile_rows_minus1);
            b.bits(0);
            for (int i = 0; i < p.num_tile_columns_minus1; ++i) b.ue(p.column_width_minus1[i]);
            for (int i = 0; i < p.num_tile_rows_minus1; ++i) b.ue(p.row_height_minus1[i]);
            b.bits(f.loop_filter_across_tiles_enabled_flag);
        }
        b.bits(f.pps_loop_filter_across_slices_enabled_flag);
        b.bits(1); // deblocking_filter_control_present_flag
        b.bits(s.deblocking_filter_override_enabled_flag);
        b.bits(s.pps_disable_deblocking_filter_flag);
        if (!s.pps_disable_deblocking_filter_flag) {
            b.se(p.pps_beta_offset_div2); b.se(p.pps_tc_offset_div2);
        }
        b.bits(f.scaling_list_enabled_flag);
        if (f.scaling_list_enabled_flag) {
            if (!has_matrix) return false;
            for (const auto &m : matrix.ScalingList4x4) if (!list(b, m, 4)) return false;
            for (const auto &m : matrix.ScalingList8x8) if (!list(b, m, 8)) return false;
            for (int i = 0; i < 6; ++i)
                if (!list(b, matrix.ScalingList16x16[i], 8, matrix.ScalingListDC16x16[i])) return false;
            for (int i = 0; i < 2; ++i)
                if (!list(b, matrix.ScalingList32x32[i], 8, matrix.ScalingListDC32x32[i])) return false;
        }
        b.bits(s.lists_modification_present_flag);
        b.ue(p.log2_parallel_merge_level_minus2);
        b.bits(s.slice_segment_header_extension_present_flag);
        b.bits(0);
        return b.finish();
    }

    bool append(Packet &out, unsigned, unsigned w, unsigned h, const Slice &sl, const uint8_t *nal) {
        if (sl.slice_data_size < 3 || (nal[0] & 0x81) || nal[1] != 1) return false;
        unsigned type = nal[0] >> 1;
        if (type > 21 || (type > 9 && type < 16)) return false;
        SliceHeader header(nal + 2, sl.slice_data_size - 2);
        unsigned first, ignore, id;
        if (!header.flag(first) || first != !slices || (type >= 16 && !header.flag(ignore)) ||
            !header.ue(id) || id > 63) return false;
        if (!slices) {
            const auto &p = picture;
            // VA exposes the number of SPS reference sets, not their contents.
            // Do not fabricate reference lists for an indexed bitstream.
            if (p.pic_width_in_luma_samples != w || p.pic_height_in_luma_samples != h ||
                p.pic_fields.bits.chroma_format_idc != 1 || p.bit_depth_luma_minus8 ||
                p.bit_depth_chroma_minus8 || p.num_short_term_ref_pic_sets ||
                p.num_long_term_ref_pic_sps || p.sps_max_dec_pic_buffering_minus1 > 15)
                return false;
            pps_id = id;
            if (type >= 16 && !sequence(out)) return false;
            if (!parameters(out)) return false;
        } else if (id != pps_id) return false;
        ++slices;
        return out.start() && out.append(nal, sl.slice_data_size);
    }
};
}
