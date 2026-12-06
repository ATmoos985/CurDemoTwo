package com.example.cutdemotwo.algorithm.slitting;

/**
 * 温热 SciPy HiGHS Worker Python 脚本（基于原生 C++ HiGHS）。
 * <p>
 * 协议：启动完成模块加载后输出 {@code READY}，随后循环从 stdin 读取
 * {@code <req_json_path>\t<resp_json_path>}，单次求解完毕写出响应 JSON 并输出 {@code OK}，
 * 每次求解均创建全新局部随机状态与局部数据结构，保证 100% 跨请求确定性与零状态串扰。
 */
final class HighsSciPyScript {
    private HighsSciPyScript() {}

    static final String WORKER_SCRIPT = """
            import json
            import math
            import sys
            import time
            import traceback
            import numpy as np
            from scipy.sparse import csc_matrix, hstack, vstack, eye, diags
            from scipy.optimize import linprog, milp, Bounds, LinearConstraint

            def build_y_mip_constraints(A_s, U_s, d, z_star, over_star=0, strips_s=None, min_reps=1, z_cap=None):
                m, ns = A_s.shape
                z_ub = float(z_star if z_cap is None else max(z_star, z_cap))
                zeros_my = csc_matrix((m, ns))
                row_A = hstack([A_s, zeros_my], format='csc')
                row_Z = hstack([csc_matrix(np.ones((1, ns))), csc_matrix((1, ns))], format='csc')
                I_ns = eye(ns, format='csc')
                row_ub = hstack([I_ns, -diags(U_s, format='csc')], format='csc')
                row_lb = hstack([I_ns, -float(max(1, min_reps)) * I_ns], format='csc')
                A_bin = (A_s > 0).astype(np.float64)
                row_cov = hstack([csc_matrix((m, ns)), A_bin], format='csc')
                blocks = [row_A, row_Z, row_ub, row_lb, row_cov]
                if over_star == 0:
                    bl = [d, np.array([float(z_star)]), np.full(ns, -np.inf), np.zeros(ns), np.ones(m)]
                    bu = [d, np.array([z_ub]), np.zeros(ns), np.full(ns, np.inf), np.full(m, np.inf)]
                else:
                    total_target = float(np.sum(d) + over_star)
                    row_ov = hstack([csc_matrix(strips_s.reshape(1, -1)), csc_matrix((1, ns))], format='csc')
                    blocks.append(row_ov)
                    bl = [d, np.array([float(z_star)]), np.full(ns, -np.inf), np.zeros(ns), np.ones(m), np.array([total_target])]
                    bu = [np.full(m, np.inf), np.array([z_ub]), np.zeros(ns), np.full(ns, np.inf), np.full(m, np.inf), np.array([total_target])]
                M = vstack(blocks, format='csc')
                return M, np.concatenate(bl), np.concatenate(bu)

            def solve_y_mip(A_s, U_s, d, z_star, time_limit, over_star=0, strips_s=None, node_limit=None, min_reps=1, z_cap=None):
                m, ns = A_s.shape
                if ns == 0 or time_limit <= 0.05:
                    return None, -1, -1, 0
                z_ub = z_star if z_cap is None else max(z_star, z_cap)
                M, bl, bu = build_y_mip_constraints(
                    A_s, U_s, d, z_star, over_star, strips_s, min_reps=min_reps, z_cap=z_ub)
                c_obj = np.concatenate([np.zeros(ns), np.ones(ns)])
                lb_v = np.zeros(2 * ns)
                ub_v = np.concatenate([U_s, np.ones(ns)])
                integ = np.ones(2 * ns)
                opts = {'time_limit': float(time_limit), 'mip_rel_gap': 0.0, 'presolve': True}
                if node_limit is not None and node_limit > 0:
                    opts['node_limit'] = int(node_limit)
                res = milp(c=c_obj, integrality=integ, bounds=Bounds(lb_v, ub_v),
                           constraints=LinearConstraint(M, bl, bu),
                           options=opts)
                if res.x is None:
                    return None, -1, int(res.status), 0
                x = np.rint(res.x[:ns]).astype(np.int64)
                pats = int(np.sum(x > 0))
                dual = int(math.ceil(res.mip_dual_bound - 1e-6)) if res.mip_dual_bound is not None and math.isfinite(res.mip_dual_bound) else 0
                # 当放宽了总车数区间且找到多于 z_star 的解时，在极短预算内锁死组数 <= pats 尽量压回多余车数
                if z_ub > z_star and int(np.sum(x)) > z_star and time_limit > 0.6:
                    row_card = hstack([csc_matrix((1, ns)), csc_matrix(np.ones((1, ns)))], format='csc')
                    M_p = vstack([M, row_card], format='csc')
                    bl_p = np.append(bl, 1.0)
                    bu_p = np.append(bu, float(pats))
                    c_p = np.concatenate([np.ones(ns), np.zeros(ns)])
                    res_p = milp(c=c_p, integrality=integ, bounds=Bounds(lb_v, ub_v),
                                 constraints=LinearConstraint(M_p, bl_p, bu_p),
                                 options={'time_limit': min(1.2, float(time_limit) * 0.25), 'mip_rel_gap': 0.0, 'presolve': True})
                    if res_p.x is not None:
                        xp = np.rint(res_p.x[:ns]).astype(np.int64)
                        if int(np.sum(xp > 0)) <= pats and int(np.sum(xp)) < int(np.sum(x)):
                            x = xp
                            pats = int(np.sum(x > 0))
                return x, pats, int(res.status), max(0, dual)

            def solve_zero_over_anchor(A, U, d, z_star, z_ub, pool, time_limit, relax_z=False):
                m, _ = A.shape
                ns = len(pool)
                if ns == 0 or time_limit <= 0.05:
                    return None, -1
                A_p = A[:, pool]
                ub_p = U[pool].astype(np.float64)
                if not relax_z:
                    A_c = vstack([A_p, csc_matrix(np.ones((1, ns)))], format='csc')
                    bl_c = np.append(d, float(z_star))
                    bu_c = np.append(d, float(max(z_star, z_ub)))
                    c_c = np.zeros(ns, dtype=np.float64)
                    opts = {'time_limit': float(time_limit), 'presolve': True}
                else:
                    A_c = vstack([A_p, csc_matrix(np.ones((1, ns)))], format='csc')
                    bl_c = np.append(d, float(z_star))
                    bu_c = np.append(d, float(np.sum(d)))
                    c_c = np.ones(ns, dtype=np.float64)
                    opts = {'time_limit': float(time_limit), 'mip_rel_gap': 0.0, 'presolve': True}
                res = milp(c=c_c, integrality=np.ones(ns), bounds=Bounds(np.zeros(ns), ub_p),
                           constraints=LinearConstraint(A_c, bl_c, bu_c), options=opts)
                if res.x is None:
                    return None, int(res.status)
                return np.rint(res.x).astype(np.int64), int(res.status)

            def run_irl1_family(A_ub, b_ub, A_eq, b_eq, bounds_lp, U, starts, anti_overlap_rounds, rng, n, deadline):
                col_score = np.zeros(n, dtype=np.float64)
                col_hits = np.zeros(n, dtype=np.int32)
                final_supp = set()
                all_supp = set()
                rc_accum = np.full(n, np.inf)
                lp_calls = 0
                for w0, eps_list, pure_logsum in starts:
                    if time.perf_counter() >= deadline:
                        break
                    w = w0.copy()
                    prev_x = None
                    for r_idx, eps in enumerate(eps_list):
                        rem = deadline - time.perf_counter()
                        if rem <= 0.1:
                            break
                        res = linprog(w, A_ub=A_ub, b_ub=b_ub, A_eq=A_eq, b_eq=b_eq,
                                      bounds=bounds_lp, method='highs',
                                      options={'time_limit': min(3.0, rem)})
                        lp_calls += 1
                        if not res.success or res.x is None:
                            break
                        x = res.x
                        supp = np.where(x > 1e-6)[0]
                        is_last = (r_idx == len(eps_list) - 1)
                        for idx in supp:
                            ii = int(idx)
                            all_supp.add(ii)
                            col_hits[ii] += 1
                            col_score[ii] += (3.0 if is_last else 1.0) + 2.0 * (x[ii] / U[ii])
                        if is_last:
                            for idx in supp:
                                final_supp.add(int(idx))
                        if hasattr(res, 'lower') and res.lower is not None and res.lower.marginals is not None:
                            rc_accum = np.minimum(rc_accum, res.lower.marginals)
                        if prev_x is not None and np.max(np.abs(x - prev_x)) < 1e-5:
                            for idx in supp:
                                final_supp.add(int(idx))
                            break
                        prev_x = x
                        w = (1.0 / (x + eps)) if pure_logsum else (w0 / (x + eps))
                for _ in range(anti_overlap_rounds):
                    if time.perf_counter() >= deadline:
                        break
                    w_div = (1.0 / U) * (1.0 + 2.0 * col_hits) * (1.0 + rng.uniform(0.0, 0.25, size=n))
                    for eps in (0.4, 0.08, 0.01):
                        rem = deadline - time.perf_counter()
                        if rem <= 0.1:
                            break
                        res = linprog(w_div, A_ub=A_ub, b_ub=b_ub, A_eq=A_eq, b_eq=b_eq,
                                      bounds=bounds_lp, method='highs',
                                      options={'time_limit': min(3.0, rem)})
                        lp_calls += 1
                        if not res.success or res.x is None:
                            break
                        x = res.x
                        supp = np.where(x > 1e-6)[0]
                        for idx in supp:
                            ii = int(idx)
                            all_supp.add(ii)
                            col_hits[ii] += 1
                            col_score[ii] += 2.0 + (x[ii] / U[ii])
                            final_supp.add(ii)
                        w_div = 1.0 / (x + eps)
                return final_supp, all_supp, col_score, rc_accum, lp_calls

            def pick_pool(final_supp, all_supp, col_score, U, rem_rank, pool_limit, mandatory=()):
                sel = []
                sel_set = set()
                for idx in sorted(mandatory):
                    ii = int(idx)
                    if ii not in sel_set:
                        sel.append(ii)
                        sel_set.add(ii)
                cand = sorted(all_supp, key=lambda i: (-int(i in final_supp), -col_score[i], -U[i], i))
                for i in cand:
                    if len(sel) >= pool_limit:
                        break
                    if i not in sel_set:
                        sel.append(i)
                        sel_set.add(i)
                if len(sel) < pool_limit:
                    for idx in rem_rank:
                        i = int(idx)
                        if i not in sel_set:
                            sel.append(i)
                            sel_set.add(i)
                            if len(sel) >= pool_limit:
                                break
                return np.array(sorted(sel), dtype=np.int64)

            def compute_tight_ub_and_features(A0, col_ptr, row_idx, row_val, piece_w, demands, max_w, z_star, over_star, total_w_demand):
                n0 = len(piece_w)
                S_total = max(0, z_star * max_w - total_w_demand)
                U0 = np.zeros(n0, dtype=np.int64)
                slacks0 = np.zeros(n0, dtype=np.int64)
                exact_hits0 = np.zeros(n0, dtype=np.int64)
                max_ratio0 = np.zeros(n0, dtype=np.float64)
                for j in range(n0):
                    sp = max_w - int(piece_w[j])
                    slacks0[j] = sp
                    s, e = col_ptr[j], col_ptr[j + 1]
                    u_dem = z_star
                    for k in range(s, e):
                        c_ij = int(row_val[k])
                        u_dem = min(u_dem, (int(demands[row_idx[k]]) + over_star) // c_ij)
                    u_slk = (S_total // sp) if (over_star == 0 and sp > 0) else z_star
                    u = min(u_dem, u_slk, z_star)
                    U0[j] = u
                    if u > 0:
                        hits = 0
                        ratio = 0.0
                        for k in range(s, e):
                            r_i = int(row_idx[k])
                            c_ij = int(row_val[k])
                            if demands[r_i] == c_ij * u:
                                hits += 1
                            ratio += (c_ij * u) / float(demands[r_i])
                        exact_hits0[j] = hits
                        max_ratio0[j] = ratio
                return U0, slacks0, exact_hits0, max_ratio0, S_total

            def run_channel_b(A0, col_ptr, row_idx, row_val, piece_w, distinct_c, total_strips, demands, d,
                              max_w, total_w_demand, z_star, over_star, z_lb, l1_proven_flag,
                              is_fast, deadline, lp_calls, mandatory_orig=None, min_reps=1, z_cap=None, lp_supp_orig=None):
                m = len(demands)
                z_ub = z_star if z_cap is None else max(z_star, z_cap)
                U0, slacks0, exact_hits0, max_ratio0, S_total = compute_tight_ub_and_features(
                    A0, col_ptr, row_idx, row_val, piece_w, demands, max_w, z_ub, over_star, total_w_demand)
                keep = np.where(U0 >= min_reps)[0]
                if len(keep) == 0:
                    return None, lp_calls
                orig_to_keep = {int(orig): idx for idx, orig in enumerate(keep)}
                mandatory_keep = ()
                if mandatory_orig is not None and len(mandatory_orig) > 0:
                    mandatory_keep = tuple(orig_to_keep[int(o)] for o in mandatory_orig if int(o) in orig_to_keep)
                lp_supp_keep = set()
                if lp_supp_orig is not None and len(lp_supp_orig) > 0:
                    for o in lp_supp_orig:
                        if int(o) in orig_to_keep:
                            lp_supp_keep.add(orig_to_keep[int(o)])
                A = A0[:, keep]
                U = U0[keep].astype(np.float64)
                slacks = slacks0[keep].astype(np.float64)
                distinct = distinct_c[keep].astype(np.float64)
                exact_hits = exact_hits0[keep].astype(np.float64)
                max_ratio = max_ratio0[keep]
                strips_keep = total_strips[keep].astype(np.float64)
                n = len(keep)

                if over_star == 0:
                    if z_ub > z_star:
                        A_ub = csc_matrix(np.ones((1, n)))
                        b_ub = np.array([float(z_ub)])
                        A_eq = A
                        b_eq = d
                    else:
                        A_ub = None
                        b_ub = None
                        A_eq = vstack([A, csc_matrix(np.ones((1, n)))], format='csc')
                        b_eq = np.append(d, float(z_star))
                else:
                    if z_ub > z_star:
                        A_ub = vstack([-A, csc_matrix(np.ones((1, n)))], format='csc')
                        b_ub = np.append(-d, float(z_ub))
                        A_eq = csc_matrix(strips_keep.reshape(1, -1))
                        b_eq = np.array([float(np.sum(d) + over_star)])
                    else:
                        A_ub = -A
                        b_ub = -d
                        A_eq = vstack([csc_matrix(strips_keep.reshape(1, -1)), csc_matrix(np.ones((1, n)))], format='csc')
                        b_eq = np.array([float(np.sum(d) + over_star), float(z_star)])

                bounds_lp = list(zip(np.zeros(n), U))
                rng = np.random.default_rng(20260417)
                avg_slack = max(1.0, S_total / max(1, z_ub))
                slack_pen = 1.0 + slacks / (avg_slack * 4.0 + 10.0)

                total_rem = max(0.8, deadline - time.perf_counter())
                rem_rank_a = np.argsort(-((2.0 * exact_hits + max_ratio + 0.2 * distinct) / slack_pen))

                # 快捷预览使用固定两轮 LP 构造候选池；同一输入不会因机器快慢而多选一组起点。
                if is_fast and over_star == 0 and min_reps == 1:
                    fast_starts = [(1.0 / U, (0.5, 0.1), True)]
                    fin_a, all_a, sc_a, _, calls_a = run_irl1_family(
                        A_ub, b_ub, A_eq, b_eq, bounds_lp, U, fast_starts, 0, rng, n, deadline)
                    lp_calls += calls_a
                    for ii in lp_supp_keep:
                        all_a.add(ii)
                        fin_a.add(ii)
                        sc_a[ii] += 3.0

                    feas_pool = pick_pool(fin_a, all_a, sc_a, U, rem_rank_a, min(n, 400), mandatory=mandatory_keep)
                    used_pool = feas_pool
                    rem_anc = max(0.25, deadline - time.perf_counter() - 0.2)
                    anchor_x, anchor_st = solve_zero_over_anchor(
                        A, U, d, z_star, z_ub, feas_pool, min(rem_anc * 0.55, 2.5), relax_z=False)
                    if anchor_x is None and n > len(feas_pool) and (deadline - time.perf_counter() - 0.2) > 0.3:
                        feas_pool_wide = pick_pool(fin_a, all_a, sc_a, U, rem_rank_a, min(n, 800), mandatory=mandatory_keep)
                        used_pool = feas_pool_wide
                        rem_anc2 = max(0.25, deadline - time.perf_counter() - 0.2)
                        anchor_x, anchor_st = solve_zero_over_anchor(
                            A, U, d, z_star, z_ub, feas_pool_wide, min(rem_anc2 * 0.70, 2.5), relax_z=False)
                    if anchor_x is None and anchor_st == 2 and (deadline - time.perf_counter() - 0.2) > 0.35:
                        rem_anc3 = max(0.25, deadline - time.perf_counter() - 0.2)
                        anchor_x, anchor_st = solve_zero_over_anchor(
                            A, U, d, z_star, z_ub, used_pool, min(rem_anc3 * 0.85, 2.5), relax_z=True)

                    if anchor_x is None:
                        return None, lp_calls
                    # 返回首个零超产锚点；限时压刀组的中间解由 QUALITY 档继续搜索。
                    nz = np.where(anchor_x > 0)[0]
                    orig_idx = [int(keep[used_pool[i]]) for i in nz]
                    orig_rep = [int(anchor_x[i]) for i in nz]
                    tot_rolls = int(sum(orig_rep))
                    return dict(
                        status='FEASIBLE',
                        channel='CHANNEL_B',
                        rollsLowerBound=z_lb,
                        l1RollsOptimalProven=bool(l1_proven_flag and tot_rolls == z_lb),
                        patternsLowerBound=1,
                        l2PatternsOptimalProven=False,
                        totalRolls=tot_rolls,
                        totalOverproduced=0,
                        lpCalls=lp_calls,
                        poolSize=int(len(used_pool)),
                        selectedIndices=orig_idx,
                        selectedRepetitions=orig_rep
                    ), lp_calls

                irl1_deadline = time.perf_counter() + min(total_rem * 0.40, 5.0 if is_fast else 15.0)

                # Family A: unbiased log-sum IR-L1
                starts_a = [
                    (1.0 / U,                                                            (0.5, 0.1, 0.02), True),
                    (slack_pen / U,                                                      (0.5, 0.1, 0.02), True),
                    (1.0 / (U * (1.0 + 0.5 * distinct)),                                 (0.5, 0.1, 0.02), True),
                    (1.0 / (U * (1.0 + 0.8 * max_ratio)),                                (0.5, 0.1, 0.02), True),
                    (1.0 / (U * (1.0 + 0.6 * exact_hits + 0.3 * distinct)),              (0.5, 0.1, 0.02), True),
                    (1.0 / (np.power(U, 0.7) * (1.0 + 0.4 * distinct)),                  (0.5, 0.1, 0.02), True),
                    (1.0 / (U * (1.0 + rng.uniform(0.0, 0.35, size=n))),                 (0.4, 0.08, 0.01), True),
                    (slack_pen / (U * (1.0 + 0.5 * distinct + rng.uniform(0.0, 0.3, n))),(0.4, 0.08, 0.01), True),
                    (1.0 / (U * (1.0 + 0.5 * max_ratio + rng.uniform(0.0, 0.4, n))),     (0.4, 0.08, 0.01), True),
                ]
                if is_fast:
                    starts_a = starts_a[:4]
                anti_rounds = 0 if is_fast else 3
                fin_a, all_a, sc_a, rc_a, calls_a = run_irl1_family(
                    A_ub, b_ub, A_eq, b_eq, bounds_lp, U, starts_a, anti_rounds, rng, n, irl1_deadline)
                lp_calls += calls_a

                pool_a_limit = 260 if min_reps > 1 else 220
                pool_a = pick_pool(fin_a, all_a, sc_a, U, rem_rank_a, pool_a_limit, mandatory=mandatory_keep)

                # Family B: independent structure-weighted IR-L1 (QUALITY mode)
                pool_b = None
                if not is_fast and (deadline - time.perf_counter()) > 12.0:
                    irl1_b_deadline = time.perf_counter() + min((deadline - time.perf_counter()) * 0.35, 12.0)
                    starts_b = [
                        (1.0 / (U * np.power(distinct, 1.5)),                                (1.0, 0.2, 0.05), False),
                        (1.0 / U,                                                            (1.0, 0.5, 0.2, 0.1, 0.05), False),
                        (1.0 / (U * (1.0 + 0.35 * distinct)),                                (1.0, 0.3, 0.1, 0.05), False),
                        (1.0 / (U * (1.0 + 0.5 * exact_hits + 0.2 * distinct)),              (1.0, 0.3, 0.1, 0.05), False),
                        ((1.0 + 0.005 * slacks) / U,                                         (1.0, 0.3, 0.1, 0.05), False),
                        (1.0 / np.sqrt(U),                                                   (2.0, 0.5, 0.1, 0.02), False),
                    ]
                    fin_b, all_b, sc_b, rc_b, calls_b = run_irl1_family(
                        A_ub, b_ub, A_eq, b_eq, bounds_lp, U, starts_b, 0, rng, n, irl1_b_deadline)
                    lp_calls += calls_b
                    if fin_b and time.perf_counter() < irl1_b_deadline:
                        w_div = (1.0 / U).copy()
                        for idx in fin_b:
                            w_div[idx] *= 2.5
                        for eps in (1.0, 0.2, 0.05):
                            rem_d = irl1_b_deadline - time.perf_counter()
                            if rem_d <= 0.1:
                                break
                            res = linprog(w_div, A_ub=A_ub, b_ub=b_ub, A_eq=A_eq, b_eq=b_eq,
                                          bounds=bounds_lp, method='highs',
                                          options={'time_limit': min(3.0, rem_d)})
                            lp_calls += 1
                            if not res.success or res.x is None:
                                break
                            x = res.x
                            for idx in np.where(x > 1e-6)[0]:
                                ii = int(idx)
                                all_b.add(ii)
                                sc_b[ii] += 1.5
                            w_div = (1.0 / U) / (x + eps)
                    rem_rank_b = np.argsort(rc_b)
                    pool_b = pick_pool(fin_b, all_b, sc_b, U, rem_rank_b, 320, mandatory=mandatory_keep)

                best_x, best_pool, best_pats, best_dual = None, None, 10**9, 0
                node_a = 80 if is_fast else 320
                rem_mip = max(0.5, deadline - time.perf_counter() - 0.5)
                t_a = min(8.0, rem_mip) if is_fast else (min(22.0, rem_mip * 0.65) if pool_b is not None else min(28.0, rem_mip))
                xa, pa, sta, da = solve_y_mip(
                    A[:, pool_a], U[pool_a], d, z_star, t_a,
                    over_star=over_star, strips_s=strips_keep[pool_a], node_limit=node_a,
                    min_reps=min_reps, z_cap=z_ub)
                if xa is not None and pa > 0:
                    best_x, best_pool, best_pats, best_dual = xa, pool_a, pa, da

                if pool_b is not None:
                    rem_b = max(0.0, deadline - time.perf_counter() - 0.5)
                    t_b = min(18.0, rem_b)
                    if t_b >= 2.0:
                        xb, pb, stb, db = solve_y_mip(
                            A[:, pool_b], U[pool_b], d, z_star, t_b,
                            over_star=over_star, strips_s=strips_keep[pool_b], node_limit=60,
                            min_reps=min_reps, z_cap=z_ub)
                        if xb is not None and pb > 0 and (
                                pb < best_pats or (pb == best_pats and int(np.sum(xb)) < int(np.sum(best_x)))):
                            best_x, best_pool, best_pats, best_dual = xb, pool_b, pb, max(best_dual, db)

                if best_x is None:
                    merged_seed = set(pool_a.tolist()) | (set(pool_b.tolist()) if pool_b is not None else set()) | lp_supp_keep
                    merged = pick_pool(fin_a, all_a | merged_seed, sc_a, U, rem_rank_a, min(n, 600), mandatory=mandatory_keep)
                    rem_fb = max(0.5, deadline - time.perf_counter() - 0.3)
                    if min_reps > 1:
                        # 批量规整硬下界保底：严格保留 x >= min_reps * y 与 sum(x) <= z_ub，绝不违背最小批量约束
                        xm, pm, _, dm = solve_y_mip(
                            A[:, merged], U[merged], d, z_star, rem_fb,
                            over_star=over_star, strips_s=strips_keep[merged],
                            min_reps=min_reps, z_cap=z_ub)
                        if xm is not None and pm > 0:
                            best_x, best_pool, best_pats, best_dual = xm, merged, pm, dm
                    else:
                        if over_star == 0:
                            xfb, st_fb = solve_zero_over_anchor(
                                A, U, d, z_star, z_ub, merged, min(rem_fb * 0.65, 3.0), relax_z=False)
                            if xfb is None and (deadline - time.perf_counter() - 0.3) > 0.3:
                                xfb, st_fb = solve_zero_over_anchor(
                                    A, U, d, z_star, z_ub, merged, max(0.25, deadline - time.perf_counter() - 0.3), relax_z=True)
                            if xfb is not None:
                                best_x, best_pool, best_pats = xfb, merged, int(np.sum(xfb > 0))
                                z_star = int(np.sum(xfb))
                        else:
                            A_fb = vstack([A[:, merged], csc_matrix(strips_keep[merged].reshape(1, -1))], format='csc')
                            bl_fb = np.append(d, float(np.sum(d) + over_star))
                            bu_fb = np.append(np.full(m, np.inf), float(np.sum(d) + over_star))
                            res_fb = milp(c=np.ones(len(merged)), integrality=np.ones(len(merged)),
                                          bounds=Bounds(0, np.inf),
                                          constraints=LinearConstraint(A_fb, bl_fb, bu_fb),
                                          options={'time_limit': rem_fb, 'mip_rel_gap': 0.0, 'presolve': True})
                            if res_fb.x is not None:
                                xfb = np.rint(res_fb.x).astype(np.int64)
                                best_x, best_pool, best_pats = xfb, merged, int(np.sum(xfb > 0))
                                z_star = int(np.sum(xfb))

                if best_x is None:
                    return None, lp_calls

                nz = np.where(best_x > 0)[0]
                orig_idx = [int(keep[best_pool[i]]) for i in nz]
                orig_rep = [int(best_x[i]) for i in nz]
                tot_rolls = int(sum(orig_rep))
                channel_tag = 'CHANNEL_B_OVERCAP' if over_star > 0 else 'CHANNEL_B'
                return dict(
                    status='FEASIBLE',
                    channel=channel_tag,
                    rollsLowerBound=z_lb,
                    l1RollsOptimalProven=bool(l1_proven_flag and tot_rolls == z_lb),
                    patternsLowerBound=int(max(1, best_dual)),
                    l2PatternsOptimalProven=False,
                    totalRolls=tot_rolls,
                    totalOverproduced=int(over_star),
                    lpCalls=lp_calls,
                    poolSize=int(len(best_pool)),
                    selectedIndices=orig_idx,
                    selectedRepetitions=orig_rep
                ), lp_calls

            def _parse_base_matrix(req):
                n = int(req['numVars'])
                m = int(req['numRows'])
                lb = np.array([-np.inf if v is None else float(v) for v in req['lb']], dtype=np.float64)
                ub = np.array([np.inf if v is None else float(v) for v in req['ub']], dtype=np.float64)
                col_ptr = np.array(req['colPtr'], dtype=np.int64)
                row_idx = np.array(req['rowIdx'], dtype=np.int64)
                row_val = np.array(req['rowVal'], dtype=np.float64)
                A = csc_matrix((row_val, row_idx, col_ptr), shape=(m, n))
                senses = req['rowSense']
                rhs = np.array(req['rhs'], dtype=np.float64)
                return n, m, A, senses, rhs, lb, ub

            def _build_lp_constraints(req):
                n, m, A, senses, rhs, lb, ub = _parse_base_matrix(req)
                eq_rows = [r for r, s in enumerate(senses) if s == 'E']
                le_rows = [r for r, s in enumerate(senses) if s == 'L']
                ge_rows = [r for r, s in enumerate(senses) if s == 'G']
                A_eq = A[eq_rows, :] if eq_rows else None
                b_eq = rhs[eq_rows] if eq_rows else None
                ub_mats, ub_rhs = [], []
                if le_rows:
                    ub_mats.append(A[le_rows, :])
                    ub_rhs.append(rhs[le_rows])
                if ge_rows:
                    ub_mats.append(-A[ge_rows, :])
                    ub_rhs.append(-rhs[ge_rows])
                A_ub = vstack(ub_mats, format='csc') if ub_mats else None
                b_ub = np.concatenate(ub_rhs) if ub_rhs else None
                bnds = [(None if np.isinf(lb[j]) and lb[j] < 0 else float(lb[j]),
                         None if np.isinf(ub[j]) and ub[j] > 0 else float(ub[j])) for j in range(n)]
                return n, m, A, senses, rhs, lb, ub, A_eq, b_eq, A_ub, b_ub, bnds

            def _linprog_to_dict(res, n):
                opt = bool(res.status == 0)
                feas = bool(res.x is not None and len(res.x) == n)
                status = 'OPTIMAL' if opt else ('FEASIBLE' if feas else ('INFEASIBLE' if res.status == 2 else 'UNKNOWN'))
                obj_val = float(res.fun) if (feas and res.fun is not None and math.isfinite(res.fun)) else 0.0
                vals = [float(v) for v in res.x] if feas else [0.0] * n
                return dict(status=status, optimal=opt, feasible=feas, objective=obj_val, values=vals)

            def solve_generic(req):
                tl = max(0.05, float(req.get('timeLimitSec', 10.0)))
                c = np.array(req['obj'], dtype=np.float64)
                is_mip = bool(req.get('mip', False))

                if is_mip:
                    n, m, A, senses, rhs, lb, ub = _parse_base_matrix(req)
                    integ = np.array([1 if b else 0 for b in req['integerVar']], dtype=np.int64)
                    s_arr = np.array(senses)
                    bl = np.where(s_arr == 'L', -np.inf, rhs)
                    bu = np.where(s_arr == 'G', np.inf, rhs)
                    opts = {'time_limit': tl, 'mip_rel_gap': 0.0, 'presolve': True}
                    nl = int(req.get('nodeLimit', 0))
                    if nl > 0:
                        opts['node_limit'] = nl
                    res = milp(c=c, integrality=integ, bounds=Bounds(lb, ub),
                               constraints=LinearConstraint(A, bl, bu), options=opts)
                else:
                    n, _, _, _, _, _, _, A_eq, b_eq, A_ub, b_ub, bnds = _build_lp_constraints(req)
                    res = linprog(c=c, A_ub=A_ub, b_ub=b_ub, A_eq=A_eq, b_eq=b_eq, bounds=bnds,
                                  method='highs', options={'time_limit': tl, 'presolve': True})
                return _linprog_to_dict(res, n)

            def solve_batch_lp(req):
                n, _, _, _, _, _, _, A_eq, b_eq, A_ub, b_ub, default_bnds = _build_lp_constraints(req)
                total_tl = max(0.05, float(req.get('totalTimeLimitSec', 10.0)))
                deadline = time.perf_counter() + total_tl
                items = req.get('items', [])
                results = []
                for idx, item in enumerate(items):
                    rem = deadline - time.perf_counter()
                    if rem <= 0.005:
                        for _ in range(idx, len(items)):
                            results.append(dict(status='TIME_LIMIT', optimal=False, feasible=False, objective=0.0, values=[0.0] * n))
                        break
                    c_i = np.array(item['obj'], dtype=np.float64)
                    item_tl = max(0.02, float(item.get('timeLimitSec', rem)))
                    bnds_i = default_bnds
                    if 'lb' in item or 'ub' in item:
                        lb_i = item.get('lb', req['lb'])
                        ub_i = item.get('ub', req['ub'])
                        bnds_i = [(None if v_lo is None else float(v_lo), None if v_hi is None else float(v_hi))
                                  for v_lo, v_hi in zip(lb_i, ub_i)]
                    res = linprog(c=c_i, A_ub=A_ub, b_ub=b_ub, A_eq=A_eq, b_eq=b_eq, bounds=bnds_i,
                                  method='highs', options={'time_limit': min(item_tl, rem), 'presolve': True})
                    results.append(_linprog_to_dict(res, n))
                return dict(status='OK', results=results)

            def solve_one(req):
                op = req.get('op')
                if op == 'generic_solve':
                    return solve_generic(req)
                if op == 'batch_lp':
                    return solve_batch_lp(req)
                t_start = time.perf_counter()
                deadline = t_start + max(0.5, float(req['timeLimitSec']))

                widths = np.array(req['widths'], dtype=np.int64)
                demands = np.array(req['demands'], dtype=np.int64)
                d = demands.astype(np.float64)
                m = len(widths)
                piece_w = np.array(req['pieceWidths'], dtype=np.int64)
                distinct_c = np.array(req['distinctCounts'], dtype=np.int64)
                total_strips = np.array(req['totalStrips'], dtype=np.int64)
                col_ptr = np.array(req['colPtr'], dtype=np.int64)
                row_idx = np.array(req['rowIdx'], dtype=np.int64)
                row_val = np.array(req['rowVal'], dtype=np.float64)
                n0 = len(piece_w)
                max_w = int(req['maxWidthMm'])
                over_cap = int(req['overCap'])
                is_fast = (req.get('profile', 'QUALITY') == 'FAST')
                ch_a_thresh = int(req.get('channelAThreshold', 2000))
                min_reps = max(1, int(req.get('minRepetitions', 1)))
                max_extra_rolls = max(0, int(req.get('maxExtraRolls', 0)))
                max_total_rolls_cap = max(0, int(req.get('maxTotalRollsCap', 0)))

                def resolve_z_cap(z_base):
                    cap = z_base + max_extra_rolls
                    if max_total_rolls_cap > 0:
                        cap = min(cap, max_total_rolls_cap)
                    return cap

                infeasible_resp = dict(
                    status='INFEASIBLE', channel='NONE', rollsLowerBound=0, l1RollsOptimalProven=False,
                    patternsLowerBound=0, l2PatternsOptimalProven=False, totalRolls=0, totalOverproduced=0,
                    lpCalls=0, poolSize=0, selectedIndices=[], selectedRepetitions=[]
                )
                if n0 == 0:
                    return infeasible_resp

                A0 = csc_matrix((row_val, row_idx, col_ptr), shape=(m, n0))
                total_w_demand = int(np.sum(widths * demands))
                total_d = float(np.sum(d))
                strips_f = total_strips.astype(np.float64)
                lp_calls = 0

                # 统一单遍 L1 LP（策略 A：零超产绝对优先，仅当 over_cap > 0 且零超产不可行时自动使用最少超产）
                zero_over_lp_feasible = False
                ov_lp_feasible = False
                z_lb = 0
                lp_supp = np.empty(0, dtype=np.int64)
                over_lp = 0.0

                if over_cap <= 0:
                    lp_eq = linprog(np.ones(n0), A_eq=A0, b_eq=d, bounds=(0, None), method='highs',
                                    options={'time_limit': max(0.2, deadline - time.perf_counter())})
                    lp_calls += 1
                    if lp_eq.success and lp_eq.fun is not None:
                        zero_over_lp_feasible = True
                        z_lb = int(math.ceil(lp_eq.fun - 1e-7))
                        if lp_eq.x is not None:
                            lp_supp = np.where(lp_eq.x > 1e-6)[0]
                else:
                    M_ov = float(max(10000, int(total_d) * 10 + 1000))
                    c_lex = M_ov * strips_f + 1.0
                    A_ub_ov = vstack([-A0, csc_matrix(strips_f.reshape(1, -1))], format='csc')
                    b_ub_ov = np.append(-d, total_d + over_cap)
                    lp_ov = linprog(c_lex, A_ub=A_ub_ov, b_ub=b_ub_ov, bounds=(0, None), method='highs',
                                    options={'time_limit': max(0.2, deadline - time.perf_counter())})
                    lp_calls += 1
                    if lp_ov.success and lp_ov.x is not None:
                        ov_lp_feasible = True
                        lp_supp = np.where(lp_ov.x > 1e-6)[0]
                        raw_over_lp = float(strips_f @ lp_ov.x - total_d)
                        over_lp = max(0.0, raw_over_lp)
                        if raw_over_lp <= 1e-6:
                            zero_over_lp_feasible = True
                            over_lp = 0.0
                            z_lb = int(math.ceil(float(np.sum(lp_ov.x)) - 1e-7))
                        else:
                            z_lb = int(math.ceil(float(np.sum(lp_ov.x)) - 1e-7))

                if bool(req.get('lpOnly', False)):
                    return dict(
                        status='FEASIBLE' if (zero_over_lp_feasible or ov_lp_feasible) else 'INFEASIBLE',
                        channel='LP_BOUND',
                        rollsLowerBound=int(z_lb), l1RollsOptimalProven=False,
                        patternsLowerBound=0, l2PatternsOptimalProven=False,
                        totalRolls=int(z_lb), totalOverproduced=0,
                        lpCalls=lp_calls, poolSize=0, selectedIndices=[], selectedRepetitions=[]
                    )

                # 1. 零超产连续 LP 可行：优先按零超产一遍出解（递进紧车数 z_try = z_base..z_cap，保底最小车数且 S_total 极紧）
                # 整数排车的总产量是各刀型条数公约数的倍数。
                strip_divisor = max(1, int(np.gcd.reduce(total_strips)))
                over_lb = max(0, int(math.ceil(over_lp - 1e-6)))
                over_lb += -(int(np.sum(demands)) + over_lb) % strip_divisor
                zero_over_possible = zero_over_lp_feasible and over_lb == 0
                if zero_over_possible:
                    if n0 <= ch_a_thresh:
                        rem = max(0.2, deadline - time.perf_counter())
                        res_z = milp(c=np.ones(n0), integrality=np.ones(n0), bounds=Bounds(0, np.inf),
                                     constraints=LinearConstraint(A0, d, d),
                                     options={'time_limit': min(rem * 0.35, 8.0), 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_z.x is not None:
                            x_z = np.rint(res_z.x).astype(np.int64)
                            z_star = int(np.sum(x_z))
                            z_cap = resolve_z_cap(z_star)
                            l1_proven = (z_star == z_lb) or (res_z.status == 0)
                            nz_z0 = np.where(x_z > 0)[0]
                            max_dist_c = max(1, int(np.max(distinct_c))) if len(distinct_c) > 0 else 1
                            l2_lb = max(1, (m + max_dist_c - 1) // max_dist_c)
                            if min_reps == 1 and l1_proven and z_star == z_lb and len(nz_z0) <= l2_lb:
                                return dict(
                                    status='OPTIMAL', channel='CHANNEL_A',
                                    rollsLowerBound=z_lb, l1RollsOptimalProven=True,
                                    patternsLowerBound=int(len(nz_z0)), l2PatternsOptimalProven=True,
                                    totalRolls=z_star, totalOverproduced=0,
                                    lpCalls=lp_calls, poolSize=int(n0),
                                    selectedIndices=[int(i) for i in nz_z0],
                                    selectedRepetitions=[int(x_z[i]) for i in nz_z0]
                                )
                            for z_try in range(z_star, z_cap + 1):
                                if time.perf_counter() >= deadline - 0.3:
                                    break
                                U0, _, _, _, _ = compute_tight_ub_and_features(
                                    A0, col_ptr, row_idx, row_val, piece_w, demands, max_w, z_try, 0, total_w_demand)
                                keep = np.where(U0 >= min_reps)[0]
                                if len(keep) == 0:
                                    continue
                                rem_y = max(0.2, deadline - time.perf_counter() - 0.2)
                                tier_limit = min(rem_y, 2.5) if is_fast else (rem_y if z_try == z_cap else min(rem_y * 0.65, 10.0))
                                x_y, pats_y, st_y, dual_y = solve_y_mip(
                                    A0[:, keep], U0[keep].astype(np.float64), d, z_try, tier_limit,
                                    node_limit=(80 if is_fast else None),
                                    min_reps=min_reps, z_cap=z_try)
                                if x_y is not None:
                                    nz = np.where(x_y > 0)[0]
                                    orig_idx = [int(keep[i]) for i in nz]
                                    orig_rep = [int(x_y[i]) for i in nz]
                                    tot_rolls = int(sum(orig_rep))
                                    l1_exact = bool(l1_proven and tot_rolls == z_lb and min_reps == 1)
                                    l2_proven = bool(l1_exact and st_y == 0)
                                    return dict(
                                        status='OPTIMAL' if l2_proven else 'FEASIBLE', channel='CHANNEL_A',
                                        rollsLowerBound=z_lb, l1RollsOptimalProven=l1_exact,
                                        patternsLowerBound=int(pats_y if l2_proven else max(1, dual_y)),
                                        l2PatternsOptimalProven=l2_proven,
                                        totalRolls=tot_rolls, totalOverproduced=0,
                                        lpCalls=lp_calls, poolSize=int(len(keep)),
                                        selectedIndices=orig_idx, selectedRepetitions=orig_rep
                                    )
                            if min_reps == 1:
                                nz_z = np.where(x_z > 0)[0]
                                tot_z = int(sum(int(x_z[i]) for i in nz_z))
                                return dict(
                                    status='FEASIBLE', channel='CHANNEL_A',
                                    rollsLowerBound=z_lb, l1RollsOptimalProven=bool(l1_proven and tot_z == z_lb),
                                    patternsLowerBound=1, l2PatternsOptimalProven=False,
                                    totalRolls=tot_z, totalOverproduced=0,
                                    lpCalls=lp_calls, poolSize=int(n0),
                                    selectedIndices=[int(i) for i in nz_z],
                                    selectedRepetitions=[int(x_z[i]) for i in nz_z]
                                )
                    else:
                        z_cap = resolve_z_cap(z_lb)
                        for z_try in range(z_lb, z_cap + 1):
                            rem_tier = deadline - time.perf_counter()
                            if rem_tier <= 0.6:
                                break
                            tier_deadline = deadline if z_try == z_cap else min(deadline, time.perf_counter() + max(4.0, rem_tier * 0.65))
                            out_b, lp_calls = run_channel_b(
                                A0, col_ptr, row_idx, row_val, piece_w, distinct_c, total_strips, demands, d,
                                max_w, total_w_demand, z_try, 0, z_lb, (z_try == z_lb and min_reps == 1),
                                is_fast, tier_deadline, lp_calls,
                                min_reps=min_reps, z_cap=z_try, lp_supp_orig=lp_supp)
                            if out_b is not None:
                                return out_b

                # 1.5 防倒挂复核：若零超产连续 LP 可行但阶段 1 受限池/预算未出解，先在 1200 列宽池上复核无 z_lb 锁定的 0 超产可行解
                if zero_over_possible and min_reps == 1:
                    rem_wide = deadline - time.perf_counter() - 0.3
                    if rem_wide > 0.5:
                        by_util = np.argsort(-piece_w)
                        wide_set = set(int(i) for i in lp_supp.tolist())
                        for idx in by_util:
                            wide_set.add(int(idx))
                            if len(wide_set) >= min(n0, 1200):
                                break
                        wide_cols = np.array(sorted(wide_set), dtype=np.int64)
                        res_wide = milp(c=np.ones(len(wide_cols)), integrality=np.ones(len(wide_cols)),
                                        bounds=Bounds(0, np.inf),
                                        constraints=LinearConstraint(A0[:, wide_cols], d, d),
                                        options={'time_limit': min(rem_wide * 0.45, 3.5), 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_wide.x is not None:
                            xw = np.rint(res_wide.x).astype(np.int64)
                            nz_w = np.where(xw > 0)[0]
                            tot_w = int(sum(int(xw[i]) for i in nz_w))
                            return dict(
                                status='FEASIBLE',
                                channel='CHANNEL_A' if n0 <= ch_a_thresh else 'CHANNEL_B',
                                rollsLowerBound=z_lb,
                                l1RollsOptimalProven=bool(tot_w == z_lb),
                                patternsLowerBound=1,
                                l2PatternsOptimalProven=False,
                                totalRolls=tot_w,
                                totalOverproduced=0,
                                lpCalls=lp_calls,
                                poolSize=int(len(wide_cols)),
                                selectedIndices=[int(wide_cols[i]) for i in nz_w],
                                selectedRepetitions=[int(xw[i]) for i in nz_w]
                            )

                # 2. 必须超产或零超产整数不可行，且 over_cap > 0 时：统一覆盖模型求最小超产 (O*, Z*) 并压组
                if over_cap > 0 and ov_lp_feasible and over_lb <= over_cap:
                    M_ov = float(max(10000, int(total_d) * 10 + 1000))
                    c_lex = M_ov * strips_f + 1.0
                    A_ov = vstack([A0, csc_matrix(strips_f.reshape(1, -1))], format='csc')
                    bl_ov = np.append(d, total_d + over_lb)
                    bu_ov = np.append(np.full(m, np.inf), total_d + over_cap)

                    x_ov = None
                    ov_optimal = False
                    if n0 > ch_a_thresh:
                        rem_sub = max(0.3, deadline - time.perf_counter() - 0.3)
                        by_ov_seed = np.argsort(-total_strips, kind='stable')
                        ov_seed_set = set(int(i) for i in lp_supp.tolist())
                        for idx in np.argsort(-piece_w):
                            ov_seed_set.add(int(idx))
                            if len(ov_seed_set) >= min(n0, 450):
                                break
                        for idx in by_ov_seed:
                            ov_seed_set.add(int(idx))
                            if len(ov_seed_set) >= min(n0, 800):
                                break
                        ov_sub_cols = np.array(sorted(ov_seed_set), dtype=np.int64)
                        res_ov_sub = milp(c=c_lex[ov_sub_cols], integrality=np.ones(len(ov_sub_cols)),
                                          bounds=Bounds(0, np.inf),
                                          constraints=LinearConstraint(A_ov[:, ov_sub_cols], bl_ov, bu_ov),
                                          options={'time_limit': min(rem_sub * 0.30, 3.0), 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_ov_sub.x is not None:
                            x_sub_local = np.rint(res_ov_sub.x).astype(np.int64)
                            x_ov = np.zeros(n0, dtype=np.int64)
                            x_ov[ov_sub_cols] = x_sub_local
                            over_sub = int(np.rint(strips_f @ x_ov - total_d))
                            rolls_lb = math.ceil((total_d + over_lb) / int(np.max(total_strips)))
                            ov_optimal = over_sub == over_lb and int(np.sum(x_sub_local)) == rolls_lb

                    if not ov_optimal:
                        rem = max(0.3, deadline - time.perf_counter())
                        res_ov = milp(c=c_lex, integrality=np.ones(n0), bounds=Bounds(0, np.inf),
                                      constraints=LinearConstraint(A_ov, bl_ov, bu_ov),
                                      options={'time_limit': min(rem * 0.40, 8.0), 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_ov.x is not None:
                            x_cand = np.rint(res_ov.x).astype(np.int64)
                            cand_over = int(np.rint(strips_f @ x_cand - total_d))
                            cand_z = int(np.sum(x_cand))
                            if x_ov is None:
                                x_ov = x_cand
                                ov_optimal = (res_ov.status == 0)
                            else:
                                cur_over = int(np.rint(strips_f @ x_ov - total_d))
                                cur_z = int(np.sum(x_ov))
                                if (cand_over, cand_z) < (cur_over, cur_z):
                                    x_ov = x_cand
                                    ov_optimal = (res_ov.status == 0)

                    # 若连续 0 超产可行，但未证最优的 res_ov 超时给出假超产解，避免误锁高超产；仅在真实最小超产或已证明时返回
                    if x_ov is not None:
                        z_star = int(np.sum(x_ov))
                        over_star = int(np.rint(strips_f @ x_ov - total_d))
                        z_cap = resolve_z_cap(z_star)
                        l1_proven = ov_optimal
                        # 大池预览取得车数、超产双下界时直接使用已验证的整数解。
                        refine_rolls = range(z_star, z_cap + 1)
                        if is_fast and n0 > ch_a_thresh and min_reps == 1 and l1_proven:
                            refine_rolls = ()
                        for z_try in refine_rolls:
                            if time.perf_counter() >= deadline - 0.5:
                                break
                            if n0 <= ch_a_thresh:
                                U0, _, _, _, _ = compute_tight_ub_and_features(
                                    A0, col_ptr, row_idx, row_val, piece_w, demands, max_w, z_try, over_star, total_w_demand)
                                keep = np.where(U0 >= min_reps)[0]
                                if len(keep) == 0:
                                    continue
                                rem_y = max(0.3, deadline - time.perf_counter() - 0.2)
                                x_y, pats_y, st_y, dual_y = solve_y_mip(
                                    A0[:, keep], U0[keep].astype(np.float64), d, z_try, rem_y,
                                    over_star=over_star, strips_s=strips_f[keep],
                                    min_reps=min_reps, z_cap=z_try)
                                if x_y is not None:
                                    nz = np.where(x_y > 0)[0]
                                    orig_idx = [int(keep[i]) for i in nz]
                                    orig_rep = [int(x_y[i]) for i in nz]
                                    tot_rolls = int(sum(orig_rep))
                                    l1_exact = bool(l1_proven and tot_rolls == z_star and min_reps == 1)
                                    l2_proven = bool(l1_exact and st_y == 0)
                                    return dict(
                                        status='OPTIMAL' if l2_proven else 'FEASIBLE', channel='CHANNEL_A_OVERCAP',
                                        rollsLowerBound=z_star, l1RollsOptimalProven=l1_exact,
                                        patternsLowerBound=int(pats_y if l2_proven else max(1, dual_y)),
                                        l2PatternsOptimalProven=l2_proven,
                                        totalRolls=tot_rolls, totalOverproduced=over_star,
                                        lpCalls=lp_calls, poolSize=int(len(keep)),
                                        selectedIndices=orig_idx, selectedRepetitions=orig_rep
                                    )
                            else:
                                mandatory_ov = np.where(x_ov > 0)[0] if z_try == z_star else None
                                rem_tier = deadline - time.perf_counter()
                                tier_deadline = deadline if z_try == z_cap else min(deadline, time.perf_counter() + max(4.0, rem_tier * 0.65))
                                out_b, lp_calls = run_channel_b(
                                    A0, col_ptr, row_idx, row_val, piece_w, distinct_c, total_strips, demands, d,
                                    max_w, total_w_demand, z_try, over_star, z_star, (l1_proven and z_try == z_star and min_reps == 1),
                                    is_fast, tier_deadline, lp_calls,
                                    mandatory_orig=mandatory_ov, min_reps=min_reps, z_cap=z_try, lp_supp_orig=lp_supp)
                                if out_b is not None:
                                    return out_b
                        if min_reps == 1:
                            nz_ov = np.where(x_ov > 0)[0]
                            return dict(
                                status='FEASIBLE',
                                channel='CHANNEL_A_OVERCAP' if n0 <= ch_a_thresh else 'CHANNEL_B_OVERCAP',
                                rollsLowerBound=z_star,
                                l1RollsOptimalProven=bool(l1_proven),
                                patternsLowerBound=1,
                                l2PatternsOptimalProven=False,
                                totalRolls=z_star,
                                totalOverproduced=over_star,
                                lpCalls=lp_calls,
                                poolSize=int(n0),
                                selectedIndices=[int(i) for i in nz_ov],
                                selectedRepetitions=[int(x_ov[i]) for i in nz_ov]
                            )

                infeasible_resp['lpCalls'] = lp_calls
                return infeasible_resp

            def main():
                if len(sys.argv) >= 2 and sys.argv[1] == '--warm':
                    print('READY', flush=True)
                    while True:
                        line = sys.stdin.readline()
                        if not line:
                            break
                        cmd = line.strip()
                        if not cmd:
                            continue
                        if cmd == '__QUIT__':
                            break
                        if cmd.startswith('INLINE '):
                            try:
                                req = json.loads(cmd[7:])
                                out = solve_one(req)
                                resp_str = json.dumps(out, separators=(',', ':'))
                                if len(resp_str.encode('utf-8')) <= 8388608:
                                    print('INLINE_OK ' + resp_str, flush=True)
                                else:
                                    print('INLINE_TOO_LARGE', flush=True)
                            except Exception:
                                traceback.print_exc()
                                print('ERR', flush=True)
                            continue
                        parts = cmd.split('\\t')
                        if len(parts) != 2:
                            print('ERR', flush=True)
                            continue
                        req_path, resp_path = parts
                        try:
                            with open(req_path, 'r', encoding='utf-8') as f:
                                req = json.load(f)
                            out = solve_one(req)
                            with open(resp_path, 'w', encoding='utf-8') as f:
                                json.dump(out, f)
                            print('OK', flush=True)
                        except Exception:
                            traceback.print_exc()
                            print('ERR', flush=True)
                else:
                    with open(sys.argv[1], 'r', encoding='utf-8') as f:
                        req = json.load(f)
                    out = solve_one(req)
                    with open(sys.argv[2], 'w', encoding='utf-8') as f:
                        json.dump(out, f)

            if __name__ == '__main__':
                main()
            """;
}
