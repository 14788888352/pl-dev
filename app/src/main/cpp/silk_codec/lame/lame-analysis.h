/* Minimal stub: only struct plotting_data needed for compilation.
 * All analysis code is guarded by cfg->analysis (default=0), never reached.
 * LTO removes all dead code.
 *
 * SBMAX_l=22, SBMAX_s=13 — from encoder.h (cannot include here due to circular deps)
 */
#ifndef LAME_GTKANAL_H
#define LAME_GTKANAL_H

#define SBMAX_l 22
#define SBMAX_s 13

#define READ_AHEAD 10

struct plotting_data {
    int     frameNum;
    int     frameNum123;
    int     num_samples;
    double  frametime;
    double  pcmdata[2][1600];
    double  pcmdata2[2][1152 + 1152 - 528];
    double  xr[2][2][576];
    double  mpg123xr[2][2][576];
    double  ms_ratio[2];
    double  ms_ener_ratio[2];
    double  energy_save[4][1152];
    double  energy[2][4][1152];
    double  pe[2][4];
    double  thr[2][4][SBMAX_l];
    double  en[2][4][SBMAX_l];
    double  en_s[2][4][3 * SBMAX_s];
    double  thr_s[2][4][3 * SBMAX_s];
    double  ers[2][4];
    double  ers_save[4];
    double  xfsf[2][2][SBMAX_l];
    double  xfsf_s[2][2][3 * SBMAX_s];
    double  LAMEsfb[2][4][SBMAX_l];
    double  LAMEsfb_s[2][4][3 * SBMAX_s];
    int     LAMEqss[2][4];
    int     LAMEmainbits[2][4];
    int     LAMEsfbits[2][4];
    int     over[2][4];
    double  max_noise[2][4];
    double  over_noise[2][4];
    double  tot_noise[2][4];
    int     over_SSD[2][4];
    int     blocktype[2][2];
    int     mean_bits;
    int     resvsize;
};

#endif
