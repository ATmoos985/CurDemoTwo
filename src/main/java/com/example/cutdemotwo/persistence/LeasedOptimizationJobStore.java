package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import java.util.function.UnaryOperator;
import java.util.function.Predicate;

/** Shared dispatcher operations are atomic; a stale owner cannot renew, report progress or publish. */
public interface LeasedOptimizationJobStore extends OptimizationJobStore {
    record Lease(StoredOptimizationJob document, String owner, long token, long remainingMillis) {}
    void configure(int workers, int queue, int archive);
    StoredOptimizationJob submitOrGet(StoredOptimizationJob document);
    StoredOptimizationJob archiveCompletedOrGet(StoredOptimizationJob document);
    StoredOptimizationJob find(String id);
    /** 仅供集群后台调度器跨节点同步已鉴权 SSE 订阅状态使用，绕过请求线程租户过滤。 */
    default StoredOptimizationJob findForDispatch(String id) { return find(id); }
    StoredOptimizationJob findByKey(String key);
    default Lease claim(String owner, long leaseMillis) {
        return claim(owner, leaseMillis, document -> true);
    }

    default Lease claim(String owner, long leaseMillis, Predicate<StoredOptimizationJob> executable) {
        return claim(owner, leaseMillis, null, executable);
    }

    Lease claim(String owner, long leaseMillis, String problemType, Predicate<StoredOptimizationJob> executable);
    StoredOptimizationJob heartbeat(Lease lease, long leaseMillis);
    StoredOptimizationJob cancel(String id);
    /** Pure transformation: may be evaluated again if the execution deadline passes during wrapping. */
    boolean update(Lease lease, UnaryOperator<StoredOptimizationJob> change, boolean terminal);
}
