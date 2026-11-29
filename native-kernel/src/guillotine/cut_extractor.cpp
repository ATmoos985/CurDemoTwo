#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>

namespace cutkernel::guillotine {

namespace {

struct ExtractedStack {
    int64_t u2Prev = 0;
    int64_t u2Curr = 0;
    int64_t s2U0 = 0;
    int64_t s2U1 = 0;
    std::vector<PlacedAction> pieces;
};

struct ExtractedPlate {
    int64_t v1Prev = 0;
    int64_t v1Curr = 0;
    int64_t s1V0 = 0;
    int64_t s1V1 = 0;
    std::vector<ExtractedStack> stacks;
};

void emitCutUV(const ProblemContext& ctx,
               bool alongU,
               int64_t pos,
               int64_t start,
               int64_t end,
               int stage,
               std::vector<CutLineOut>& cuts) {
    if (end <= start) return;
    int64_t posMax = alongU ? ctx.V : ctx.U;
    int64_t spanMax = alongU ? ctx.U : ctx.V;
    if (pos <= 0 || pos >= posMax) return;
    int64_t s = std::max<int64_t>(0, start);
    int64_t e = std::min(spanMax, end);
    if (e <= s) return;

    // alongU == true means cut spans U at fixed V: horizontal when !transposed, vertical when transposed
    bool horizontal = ctx.transposed ? !alongU : alongU;
    cuts.push_back({horizontal, pos, s, e, stage});
}

void emitRemnantUV(const ProblemContext& ctx,
                   int64_t u0,
                   int64_t v0,
                   int64_t u1,
                   int64_t v1,
                   std::vector<RemnantOut>& remnants) {
    u0 = std::max<int64_t>(0, u0);
    v0 = std::max<int64_t>(0, v0);
    u1 = std::min(ctx.U, u1);
    v1 = std::min(ctx.V, v1);
    if (u1 <= u0 || v1 <= v0) return;

    int64_t x = ctx.transposed ? v0 : u0;
    int64_t y = ctx.transposed ? u0 : v0;
    int64_t w = ctx.transposed ? (v1 - v0) : (u1 - u0);
    int64_t h = ctx.transposed ? (u1 - u0) : (v1 - v0);

    if (w <= 0 || h <= 0) return;
    if (w < ctx.req.minReusableW || h < ctx.req.minReusableH) return;
    remnants.push_back({x, y, w, h});
}

} // namespace

void extractSolution(const ProblemContext& ctx,
                     const std::vector<PlacedAction>& actions,
                     SolveResponse& res) {
    res.pieces.clear();
    res.cuts.clear();
    res.remnants.clear();

    if (actions.empty()) {
        emitRemnantUV(ctx, 0, 0, ctx.U, ctx.V, res.remnants);
        return;
    }

    // 1. Rebuild 3-stage plate/stack tree
    std::vector<ExtractedPlate> plates;
    for (const auto& a : actions) {
        if (a.depth == 1 || plates.empty()) {
            ExtractedPlate pl;
            pl.v1Prev = plates.empty() ? ctx.vTrimLo : (plates.back().v1Curr + ctx.effSep);
            pl.v1Curr = a.pv + a.dv;
            ExtractedStack st;
            st.u2Prev = a.pu;
            st.u2Curr = a.pu + a.du;
            st.pieces.push_back(a);
            pl.stacks.push_back(std::move(st));
            plates.push_back(std::move(pl));
        } else if (a.depth == 2) {
            auto& pl = plates.back();
            pl.v1Curr = std::max(pl.v1Curr, a.pv + a.dv);
            ExtractedStack st;
            st.u2Prev = a.pu;
            st.u2Curr = a.pu + a.du;
            st.pieces.push_back(a);
            pl.stacks.push_back(std::move(st));
        } else {
            auto& pl = plates.back();
            auto& st = pl.stacks.back();
            pl.v1Curr = std::max(pl.v1Curr, a.pv + a.dv);
            st.u2Curr = std::max(st.u2Curr, a.pu + a.du);
            st.pieces.push_back(a);
        }

        const auto& item = ctx.items[a.itemIdx];
        int64_t lx = ctx.transposed ? a.pv : a.pu;
        int64_t ly = ctx.transposed ? a.pu : a.pv;
        int64_t lw = ctx.transposed ? a.dv : a.du;
        int64_t lh = ctx.transposed ? a.du : a.dv;
        res.pieces.push_back({item.typeId, lx, ly, lw, lh, a.rotated});
    }

    // 2. Stage 1 cuts (along U at fixed V)
    plates[0].s1V0 = 0;
    if (plates[0].v1Prev > std::max<int64_t>(1, ctx.halfKerfCeil)) {
        int64_t pad = std::max<int64_t>(1, std::max(ctx.halfKerfCeil, ctx.effSep / 2));
        int64_t cutPos = plates[0].v1Prev - pad;
        if (cutPos <= 0) cutPos = plates[0].v1Prev - ctx.halfKerfCeil;
        if (cutPos > 0 && cutPos + ctx.halfKerfCeil <= plates[0].v1Prev) {
            emitCutUV(ctx, true, cutPos, 0, ctx.U, 1, res.cuts);
            plates[0].s1V0 = cutPos;
        }
    }
    for (size_t i = 0; i + 1 < plates.size(); ++i) {
        int64_t vEnd = plates[i].v1Curr;
        int64_t vNext = plates[i + 1].v1Prev;
        int64_t gap = vNext - vEnd;
        int64_t pad = std::max(ctx.halfKerfCeil, ctx.effSep / 2);

        if (gap >= 2 * ctx.effSep) {
            int64_t c1 = vEnd + pad;
            int64_t c2 = vNext - pad;
            int64_t remV0 = std::max(vEnd + ctx.effSep, c1 + ctx.halfKerfCeil);
            int64_t remV1 = std::min(vNext - ctx.effSep, c2 - ctx.halfKerfCeil);
            int64_t remW = ctx.transposed ? (remV1 - remV0) : ctx.U;
            int64_t remH = ctx.transposed ? ctx.U : (remV1 - remV0);
            if (remW >= ctx.req.minReusableW && remH >= ctx.req.minReusableH && c2 > c1) {
                emitCutUV(ctx, true, c1, 0, ctx.U, 1, res.cuts);
                emitCutUV(ctx, true, c2, 0, ctx.U, 1, res.cuts);
                emitRemnantUV(ctx, 0, remV0, ctx.U, remV1, res.remnants);
                plates[i].s1V1 = c1;
                plates[i + 1].s1V0 = c2;
                continue;
            }
        }
        int64_t cutPos = (vEnd + vNext) / 2;
        emitCutUV(ctx, true, cutPos, 0, ctx.U, 1, res.cuts);
        plates[i].s1V1 = cutPos;
        plates[i + 1].s1V0 = cutPos;
    }

    // Tail after last plate
    {
        auto& lastPl = plates.back();
        int64_t vEnd = lastPl.v1Curr;
        int64_t tailGap = ctx.V - vEnd;
        int64_t pad = std::max<int64_t>(1, std::max(ctx.halfKerfCeil, ctx.effSep / 2));
        if (tailGap > std::max<int64_t>(1, ctx.halfKerfCeil) && vEnd + pad < ctx.V) {
            int64_t cutPos = vEnd + pad;
            emitCutUV(ctx, true, cutPos, 0, ctx.U, 1, res.cuts);
            lastPl.s1V1 = cutPos;
            int64_t remV0 = std::max(vEnd + ctx.effSep, cutPos + ctx.halfKerfCeil);
            emitRemnantUV(ctx, 0, remV0, ctx.U, ctx.V, res.remnants);
        } else {
            lastPl.s1V1 = ctx.V;
        }
    }

    // 3. Stage 2, Stage 3, Stage 4 cuts inside each plate
    for (auto& pl : plates) {
        if (ctx.maxStages < 2) continue;

        int64_t pad = std::max<int64_t>(1, std::max(ctx.halfKerfCeil, ctx.effSep / 2));

        // Left of first stack
        if (pl.stacks[0].u2Prev > std::max<int64_t>(1, ctx.halfKerfCeil)) {
            int64_t uNext = pl.stacks[0].u2Prev;
            int64_t cutPos = uNext - pad;
            if (cutPos > 0) {
                emitCutUV(ctx, false, cutPos, pl.s1V0, pl.s1V1, 2, res.cuts);
                pl.stacks[0].s2U0 = cutPos;
                int64_t remU1 = std::min(uNext - ctx.effSep, cutPos - ctx.halfKerfCeil);
                emitRemnantUV(ctx, 0, pl.v1Prev, remU1, pl.v1Curr, res.remnants);
            } else {
                pl.stacks[0].s2U0 = 0;
            }
        } else {
            pl.stacks[0].s2U0 = 0;
        }

        // Between stacks
        for (size_t si = 0; si + 1 < pl.stacks.size(); ++si) {
            int64_t uEnd = pl.stacks[si].u2Curr;
            int64_t uNext = pl.stacks[si + 1].u2Prev;
            int64_t gap = uNext - uEnd;

            if (gap >= 2 * ctx.effSep) {
                int64_t c1 = uEnd + pad;
                int64_t c2 = uNext - pad;
                int64_t remU0 = std::max(uEnd + ctx.effSep, c1 + ctx.halfKerfCeil);
                int64_t remU1 = std::min(uNext - ctx.effSep, c2 - ctx.halfKerfCeil);
                int64_t spanV = pl.v1Curr - pl.v1Prev;
                int64_t remW = ctx.transposed ? spanV : (remU1 - remU0);
                int64_t remH = ctx.transposed ? (remU1 - remU0) : spanV;
                if (remW >= ctx.req.minReusableW && remH >= ctx.req.minReusableH && c2 > c1) {
                    emitCutUV(ctx, false, c1, pl.s1V0, pl.s1V1, 2, res.cuts);
                    emitCutUV(ctx, false, c2, pl.s1V0, pl.s1V1, 2, res.cuts);
                    emitRemnantUV(ctx, remU0, pl.v1Prev, remU1, pl.v1Curr, res.remnants);
                    pl.stacks[si].s2U1 = c1;
                    pl.stacks[si + 1].s2U0 = c2;
                    continue;
                }
            }
            int64_t cutPos = (uEnd + uNext) / 2;
            emitCutUV(ctx, false, cutPos, pl.s1V0, pl.s1V1, 2, res.cuts);
            pl.stacks[si].s2U1 = cutPos;
            pl.stacks[si + 1].s2U0 = cutPos;
        }

        // Right of last stack
        {
            auto& lastSt = pl.stacks.back();
            int64_t uEnd = lastSt.u2Curr;
            if (ctx.U - uEnd > std::max<int64_t>(1, ctx.halfKerfCeil) && uEnd + pad < ctx.U) {
                int64_t cutPos = uEnd + pad;
                emitCutUV(ctx, false, cutPos, pl.s1V0, pl.s1V1, 2, res.cuts);
                lastSt.s2U1 = cutPos;
                int64_t remU0 = std::max(uEnd + ctx.effSep, cutPos + ctx.halfKerfCeil);
                emitRemnantUV(ctx, remU0, pl.v1Prev, ctx.U, pl.v1Curr, res.remnants);
            } else {
                lastSt.s2U1 = ctx.U;
            }
        }

        // Stage 3 & Stage 4 inside each stack
        if (ctx.maxStages < 3) continue;

        for (auto& st : pl.stacks) {
            size_t m = st.pieces.size();
            std::vector<int64_t> pV0(m, pl.s1V0);
            std::vector<int64_t> pV1(m, pl.s1V1);

            // Below first piece
            if (st.pieces[0].pv > pl.v1Prev + std::max<int64_t>(1, ctx.halfKerfCeil)) {
                int64_t vNext = st.pieces[0].pv;
                int64_t cutPos = vNext - pad;
                if (cutPos > pl.s1V0) {
                    emitCutUV(ctx, true, cutPos, st.s2U0, st.s2U1, 3, res.cuts);
                    pV0[0] = cutPos;
                    int64_t remV1 = std::min(vNext - ctx.effSep, cutPos - ctx.halfKerfCeil);
                    emitRemnantUV(ctx, st.u2Prev, pl.v1Prev, st.u2Curr, remV1, res.remnants);
                }
            }

            // Between pieces in stack
            for (size_t k = 0; k + 1 < m; ++k) {
                int64_t vEnd = st.pieces[k].pv + st.pieces[k].dv;
                int64_t vNext = st.pieces[k + 1].pv;
                int64_t gap = vNext - vEnd;

                if (gap >= 2 * ctx.effSep) {
                    int64_t c1 = vEnd + pad;
                    int64_t c2 = vNext - pad;
                    int64_t remV0 = std::max(vEnd + ctx.effSep, c1 + ctx.halfKerfCeil);
                    int64_t remV1 = std::min(vNext - ctx.effSep, c2 - ctx.halfKerfCeil);
                    int64_t spanU = st.u2Curr - st.u2Prev;
                    int64_t remW = ctx.transposed ? (remV1 - remV0) : spanU;
                    int64_t remH = ctx.transposed ? spanU : (remV1 - remV0);
                    if (remW >= ctx.req.minReusableW && remH >= ctx.req.minReusableH && c2 > c1) {
                        emitCutUV(ctx, true, c1, st.s2U0, st.s2U1, 3, res.cuts);
                        emitCutUV(ctx, true, c2, st.s2U0, st.s2U1, 3, res.cuts);
                        emitRemnantUV(ctx, st.u2Prev, remV0, st.u2Curr, remV1, res.remnants);
                        pV1[k] = c1;
                        pV0[k + 1] = c2;
                        continue;
                    }
                }
                int64_t cutPos = (vEnd + vNext) / 2;
                emitCutUV(ctx, true, cutPos, st.s2U0, st.s2U1, 3, res.cuts);
                pV1[k] = cutPos;
                pV0[k + 1] = cutPos;
            }

            // Above last piece in stack
            {
                int64_t vEnd = st.pieces.back().pv + st.pieces.back().dv;
                if (pl.v1Curr - vEnd > std::max<int64_t>(1, ctx.halfKerfCeil) && vEnd + pad < pl.s1V1) {
                    int64_t cutPos = vEnd + pad;
                    emitCutUV(ctx, true, cutPos, st.s2U0, st.s2U1, 3, res.cuts);
                    pV1.back() = cutPos;
                    int64_t remV0 = std::max(vEnd + ctx.effSep, cutPos + ctx.halfKerfCeil);
                    emitRemnantUV(ctx, st.u2Prev, remV0, st.u2Curr, pl.v1Curr, res.remnants);
                }
            }

            // Stage 4 trimming inside each 3-cut slice
            if (ctx.maxStages < 4) continue;
            for (size_t k = 0; k < m; ++k) {
                const auto& pc = st.pieces[k];
                if (pc.pu > st.u2Prev + std::max<int64_t>(1, ctx.halfKerfCeil)) {
                    int64_t cutPos = pc.pu - pad;
                    if (cutPos > st.s2U0) {
                        emitCutUV(ctx, false, cutPos, pV0[k], pV1[k], 4, res.cuts);
                    }
                }
                if (pc.pu + pc.du + std::max<int64_t>(1, ctx.halfKerfCeil) < st.u2Curr) {
                    int64_t cutPos = pc.pu + pc.du + pad;
                    if (cutPos < st.s2U1) {
                        emitCutUV(ctx, false, cutPos, pV0[k], pV1[k], 4, res.cuts);
                        int64_t remU0 = std::max(pc.pu + pc.du + ctx.effSep, cutPos + ctx.halfKerfCeil);
                        emitRemnantUV(ctx, remU0, pc.pv, st.u2Curr, pc.pv + pc.dv, res.remnants);
                    }
                }
            }
        }
    }
}

} // namespace cutkernel::guillotine
