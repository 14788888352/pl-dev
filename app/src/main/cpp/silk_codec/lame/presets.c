/*
 * Minimal preset for CBR mono — original 405-line presets.c replaced.
 * Full preset table (vbr_old_switch_map, vbr_mt_psy_switch_map, abr_switch_map)
 * removed — unused by this project.
 */
#include "lame.h"
#include "machine.h"
#include "encoder.h"
#include "util.h"
#include "set_get.h"

int
apply_preset(lame_global_flags * gfp, int preset, int enforce)
{
    (void) enforce;

    /* Generic CBR mono preset. minval is left to LAME's internal calculation. */
    (void) lame_set_quant_comp(gfp, 9);
    (void) lame_set_quant_comp_short(gfp, 9);
    (void) lame_set_sfscale(gfp, 1);
    (void) lame_set_short_threshold_lrm(gfp, 6.60);
    (void) lame_set_short_threshold_s(gfp, 145);
    lame_set_scale(gfp, lame_get_scale(gfp) * 0.95);
    (void) lame_set_maskingadjust(gfp, 0);
    (void) lame_set_maskingadjust_short(gfp, 0);
    (void) lame_set_ATHlower(gfp, -20.0);
    (void) lame_set_ATHcurve(gfp, 11);
    (void) lame_set_interChRatio(gfp, 0.0010);

    gfp->preset = preset;
    return preset;
}
