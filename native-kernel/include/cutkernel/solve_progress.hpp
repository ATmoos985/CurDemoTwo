#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <functional>
#include <mutex>
#include <utility>

namespace cutkernel {

struct IncumbentEvent {
    int64_t elapsedMs = 0;
    int placedCount = 0;
    double usedLengthMm = 0.0;
    double utilizationPct = 0.0;
};

using IncumbentCallback = std::function<void(const IncumbentEvent&)>;

/**
 * Thread-safe tracker for incumbent streaming (>= 180ms throttle)
 * and stagnation-based early stopping after first feasible solution.
 */
class SolveProgressMonitor {
public:
    SolveProgressMonitor(std::chrono::steady_clock::time_point startTime,
                         std::chrono::steady_clock::time_point deadline,
                         int64_t stagnationMs,
                         bool streamIncumbents,
                         IncumbentCallback onIncumbent)
        : startTime_(startTime),
          deadline_(deadline),
          stagnationMs_(std::max<int64_t>(0, stagnationMs)),
          streamIncumbents_(streamIncumbents),
          onIncumbent_(std::move(onIncumbent)),
          lastImproveTime_(startTime),
          lastPushTime_(startTime - std::chrono::milliseconds(180)) {
        lastImproveNs_.store(toEpochNs(startTime), std::memory_order_relaxed);
    }

    bool shouldStop() const {
        if (stopped_.load(std::memory_order_relaxed)) return true;
        auto now = std::chrono::steady_clock::now();
        if (now >= deadline_) return true;
        if (stagnationMs_ > 0 && hasFeasible_.load(std::memory_order_acquire)) {
            int64_t lastNs = lastImproveNs_.load(std::memory_order_relaxed);
            int64_t nowNs = toEpochNs(now);
            auto elapsed = std::chrono::nanoseconds(std::max<int64_t>(0, nowNs - lastNs));
            if (std::chrono::duration_cast<std::chrono::milliseconds>(elapsed) >= std::chrono::milliseconds(stagnationMs_)) {
                stopped_.store(true, std::memory_order_relaxed);
                return true;
            }
        }
        return false;
    }

    bool shouldStopAt(std::chrono::steady_clock::time_point phaseDeadline) const {
        if (std::chrono::steady_clock::now() >= phaseDeadline) return true;
        return shouldStop();
    }

    void reportIncumbent(int placedCount, double usedLengthMm, double utilizationPct) {
        if (placedCount <= 0) return;
        auto now = std::chrono::steady_clock::now();
        bool shouldEmit = false;
        IncumbentEvent ev;
        {
            std::lock_guard<std::mutex> lk(mtx_);
            if (!hasAnchor_) {
                hasAnchor_ = true;
                anchorUtilPct_ = utilizationPct;
                anchorUsedLenMm_ = usedLengthMm;
                lastImproveTime_ = now;
                lastImproveNs_.store(toEpochNs(now), std::memory_order_relaxed);
                hasFeasible_.store(true, std::memory_order_release);
            } else {
                bool sigUtil = (utilizationPct - anchorUtilPct_) >= 0.05;
                bool sigLen = (anchorUsedLenMm_ - usedLengthMm) >= 0.5;
                if (sigUtil || sigLen) {
                    anchorUtilPct_ = std::max(anchorUtilPct_, utilizationPct);
                    anchorUsedLenMm_ = std::min(anchorUsedLenMm_, usedLengthMm);
                    lastImproveTime_ = now;
                    lastImproveNs_.store(toEpochNs(now), std::memory_order_relaxed);
                }
            }

            if (streamIncumbents_ && onIncumbent_) {
                if (!hasPushed_ || (now - lastPushTime_) >= std::chrono::milliseconds(180)) {
                    hasPushed_ = true;
                    lastPushTime_ = now;
                    ev.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - startTime_).count();
                    ev.placedCount = placedCount;
                    ev.usedLengthMm = usedLengthMm;
                    ev.utilizationPct = utilizationPct;
                    shouldEmit = true;
                }
            }
        }
        if (shouldEmit) {
            onIncumbent_(ev);
        }
    }

private:
    static int64_t toEpochNs(std::chrono::steady_clock::time_point tp) {
        return std::chrono::duration_cast<std::chrono::nanoseconds>(tp.time_since_epoch()).count();
    }

    std::chrono::steady_clock::time_point startTime_;
    std::chrono::steady_clock::time_point deadline_;
    int64_t stagnationMs_ = 0;
    bool streamIncumbents_ = false;
    IncumbentCallback onIncumbent_;

    mutable std::mutex mtx_;
    bool hasAnchor_ = false;
    bool hasPushed_ = false;
    double anchorUtilPct_ = 0.0;
    double anchorUsedLenMm_ = 0.0;
    std::chrono::steady_clock::time_point lastImproveTime_;
    std::chrono::steady_clock::time_point lastPushTime_;

    std::atomic<bool> hasFeasible_{false};
    std::atomic<int64_t> lastImproveNs_{0};
    mutable std::atomic<bool> stopped_{false};
};

} // namespace cutkernel
