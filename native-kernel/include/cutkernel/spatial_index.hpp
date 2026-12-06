#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <vector>

namespace cutkernel::irregular {

struct IRect {
    int64_t minX = 0, minY = 0, maxX = 0, maxY = 0;
    int64_t width() const { return maxX - minX; }
    int64_t height() const { return maxY - minY; }
    bool valid() const { return maxX > minX && maxY > minY; }
    bool intersects(const IRect& o, int64_t pad = 0) const {
        return maxX >= o.minX - pad && minX <= o.maxX + pad
            && maxY >= o.minY - pad && minY <= o.maxY + pad;
    }
};

struct DynamicPlacementGrid {
    struct CellSpan {
        int c0 = 0, c1 = -1, r0 = 0, r1 = -1;
        bool operator==(const CellSpan& o) const {
            return c0 == o.c0 && c1 == o.c1 && r0 == o.r0 && r1 == o.r1;
        }
        bool contains(int c, int r) const {
            return c >= c0 && c <= c1 && r >= r0 && r <= r1;
        }
    };

    int64_t minX = 0, minY = 0, cellW = 100, cellH = 100;
    int gx = 1, gy = 1;
    std::vector<std::vector<uint32_t>> cells;
    std::vector<IRect> boxes;
    std::vector<CellSpan> spans;
    mutable std::vector<uint32_t> mark;
    mutable uint32_t stamp = 1;

    static int clampCell(int64_t v, int64_t base, int64_t step, int limit) {
        if (v <= base || limit <= 1) return 0;
        int64_t q = (v - base) / step;
        return (q >= limit) ? (limit - 1) : static_cast<int>(q);
    }

    CellSpan spanOf(const IRect& box) const {
        return {
            clampCell(box.minX, minX, cellW, gx),
            clampCell(box.maxX, minX, cellW, gx),
            clampCell(box.minY, minY, cellH, gy),
            clampCell(box.maxY, minY, cellH, gy)
        };
    }

    void clear() {
        cells.clear();
        boxes.clear();
        spans.clear();
        mark.clear();
        gx = 1;
        gy = 1;
        stamp = 1;
    }

    void buildFromBoxes(std::vector<IRect> inBoxes, int64_t x0, int64_t y0, int64_t x1, int64_t y1) {
        boxes = std::move(inBoxes);
        size_t n = boxes.size();
        if (n == 0) {
            clear();
            return;
        }
        if (x1 <= x0 || y1 <= y0) {
            x0 = boxes[0].minX; x1 = boxes[0].maxX;
            y0 = boxes[0].minY; y1 = boxes[0].maxY;
            for (size_t i = 1; i < n; ++i) {
                x0 = std::min(x0, boxes[i].minX); x1 = std::max(x1, boxes[i].maxX);
                y0 = std::min(y0, boxes[i].minY); y1 = std::max(y1, boxes[i].maxY);
            }
        }
        minX = x0;
        minY = y0;
        int64_t spanX = std::max<int64_t>(100, x1 - x0);
        int64_t spanY = std::max<int64_t>(100, y1 - y0);
        if (n <= 28) {
            gx = 1;
            gy = 1;
            cellW = spanX;
            cellH = spanY;
            cells.clear();
            spans.assign(n, {0, 0, 0, 0});
            mark.assign(n, 0);
            stamp = 1;
            return;
        }
        double aspect = std::clamp(static_cast<double>(spanX) / static_cast<double>(spanY), 0.25, 4.0);
        gx = std::clamp(static_cast<int>(std::llround(std::sqrt(static_cast<double>(n) * aspect))), 6, 28);
        gy = std::clamp(static_cast<int>(std::llround(std::sqrt(static_cast<double>(n) / aspect))), 8, 40);
        cellW = std::max<int64_t>(100, (spanX + gx - 1) / gx);
        cellH = std::max<int64_t>(100, (spanY + gy - 1) / gy);
        size_t totalCells = static_cast<size_t>(gx * gy);
        if (cells.size() == totalCells) {
            for (auto& cell : cells) cell.clear();
        } else {
            cells.assign(totalCells, {});
        }
        spans.resize(n);
        mark.assign(n, 0);
        stamp = 1;
        for (size_t i = 0; i < n; ++i) {
            CellSpan sp = spanOf(boxes[i]);
            spans[i] = sp;
            uint32_t id = static_cast<uint32_t>(i);
            for (int r = sp.r0; r <= sp.r1; ++r) {
                for (int c = sp.c0; c <= sp.c1; ++c) {
                    cells[static_cast<size_t>(r) * gx + c].push_back(id);
                }
            }
        }
    }

    template <typename PlacementT>
    void build(const std::vector<PlacementT>& ps, int64_t x0, int64_t y0, int64_t x1, int64_t y1) {
        std::vector<IRect> b;
        b.reserve(ps.size());
        for (const auto& p : ps) b.push_back(p.collBbox);
        buildFromBoxes(std::move(b), x0, y0, x1, y1);
    }

    template <typename PlacementT>
    void rebuild(const std::vector<PlacementT>& ps) {
        build(ps, 0, 0, 0, 0);
    }

    void update(size_t idx, const IRect& newBox) {
        if (idx >= boxes.size()) return;
        boxes[idx] = newBox;
        if (gx == 1 && gy == 1) return;
        const CellSpan oldSp = spans[idx];
        const CellSpan newSp = spanOf(newBox);
        if (oldSp == newSp) return;
        uint32_t id = static_cast<uint32_t>(idx);
        for (int r = oldSp.r0; r <= oldSp.r1; ++r) {
            for (int c = oldSp.c0; c <= oldSp.c1; ++c) {
                if (!newSp.contains(c, r)) {
                    auto& vec = cells[static_cast<size_t>(r) * gx + c];
                    for (size_t k = 0; k < vec.size(); ++k) {
                        if (vec[k] == id) {
                            vec[k] = vec.back();
                            vec.pop_back();
                            break;
                        }
                    }
                }
            }
        }
        for (int r = newSp.r0; r <= newSp.r1; ++r) {
            for (int c = newSp.c0; c <= newSp.c1; ++c) {
                if (!oldSp.contains(c, r)) {
                    cells[static_cast<size_t>(r) * gx + c].push_back(id);
                }
            }
        }
        spans[idx] = newSp;
    }

    template <typename Fn>
    void query(const IRect& qBox, Fn&& fn) const {
        if (boxes.empty()) return;
        if (gx == 1 && gy == 1) {
            for (size_t j = 0; j < boxes.size(); ++j) {
                if (qBox.intersects(boxes[j], 0)) fn(j);
            }
            return;
        }
        const CellSpan sp = spanOf(qBox);
        uint32_t s = ++stamp;
        if (s == 0) {
            std::fill(mark.begin(), mark.end(), 0);
            s = ++stamp;
        }
        for (int r = sp.r0; r <= sp.r1; ++r) {
            for (int c = sp.c0; c <= sp.c1; ++c) {
                for (uint32_t id : cells[static_cast<size_t>(r) * gx + c]) {
                    if (mark[id] != s) {
                        mark[id] = s;
                        if (qBox.intersects(boxes[id], 0)) fn(static_cast<size_t>(id));
                    }
                }
            }
        }
    }

    template <typename Fn>
    bool queryStoppable(const IRect& qBox, Fn&& fn) const {
        if (boxes.empty()) return false;
        if (gx == 1 && gy == 1) {
            for (size_t j = 0; j < boxes.size(); ++j) {
                if (qBox.intersects(boxes[j], 0) && fn(j)) return true;
            }
            return false;
        }
        const CellSpan sp = spanOf(qBox);
        uint32_t s = ++stamp;
        if (s == 0) {
            std::fill(mark.begin(), mark.end(), 0);
            s = ++stamp;
        }
        for (int r = sp.r0; r <= sp.r1; ++r) {
            for (int c = sp.c0; c <= sp.c1; ++c) {
                for (uint32_t id : cells[static_cast<size_t>(r) * gx + c]) {
                    if (mark[id] != s) {
                        mark[id] = s;
                        if (qBox.intersects(boxes[id], 0) && fn(static_cast<size_t>(id))) return true;
                    }
                }
            }
        }
        return false;
    }
};

class SparseWeightMap {
public:
    bool empty() const { return count_ == 0; }
    size_t size() const { return count_; }

    void clear() {
        table_.clear();
        count_ = 0;
        mask_ = 0;
    }

    double get(size_t a, size_t b) const {
        if (count_ == 0) return 1.0;
        uint64_t k = pairKey(a, b);
        size_t pos = hashKey(k) & mask_;
        while (table_[pos].key != EMPTY_KEY) {
            if (table_[pos].key == k) return table_[pos].val;
            pos = (pos + 1) & mask_;
        }
        return 1.0;
    }

    double add(size_t a, size_t b, double delta) {
        if (table_.empty() || (count_ + 1) * 10 >= table_.size() * 6) {
            rehash(table_.empty() ? 64 : table_.size() * 2);
        }
        uint64_t k = pairKey(a, b);
        size_t pos = hashKey(k) & mask_;
        while (table_[pos].key != EMPTY_KEY) {
            if (table_[pos].key == k) {
                table_[pos].val += delta;
                return table_[pos].val;
            }
            pos = (pos + 1) & mask_;
        }
        table_[pos].key = k;
        table_[pos].val = 1.0 + delta;
        ++count_;
        return table_[pos].val;
    }

    void decay(double factor) {
        if (count_ == 0) return;
        size_t active = 0;
        for (auto& e : table_) {
            if (e.key == EMPTY_KEY) continue;
            e.val = 1.0 + (e.val - 1.0) * factor;
            if (e.val < 1.01) e.val = 1.0;
            else ++active;
        }
        if (active * 4 < count_ && table_.size() > 64) {
            rehash(std::max<size_t>(64, nextPow2(active * 3 + 16)));
        }
    }

private:
    static constexpr uint64_t EMPTY_KEY = std::numeric_limits<uint64_t>::max();
    struct Entry {
        uint64_t key = EMPTY_KEY;
        double val = 1.0;
    };
    std::vector<Entry> table_;
    size_t count_ = 0;
    size_t mask_ = 0;

    static uint64_t pairKey(size_t a, size_t b) {
        uint32_t lo = static_cast<uint32_t>(std::min(a, b));
        uint32_t hi = static_cast<uint32_t>(std::max(a, b));
        return (static_cast<uint64_t>(lo) << 32) | static_cast<uint64_t>(hi);
    }

    static size_t hashKey(uint64_t k) {
        k ^= k >> 33;
        k *= 0xff51afd7ed558ccdULL;
        k ^= k >> 33;
        return static_cast<size_t>(k);
    }

    static size_t nextPow2(size_t v) {
        size_t p = 1;
        while (p < v) p <<= 1;
        return p;
    }

    void rehash(size_t newCap) {
        std::vector<Entry> old = std::move(table_);
        table_.assign(newCap, Entry{});
        mask_ = newCap - 1;
        count_ = 0;
        for (const auto& e : old) {
            if (e.key == EMPTY_KEY || e.val <= 1.005) continue;
            size_t pos = hashKey(e.key) & mask_;
            while (table_[pos].key != EMPTY_KEY) pos = (pos + 1) & mask_;
            table_[pos] = e;
            ++count_;
        }
    }
};

} // namespace cutkernel::irregular
