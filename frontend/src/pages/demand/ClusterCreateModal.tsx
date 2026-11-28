import React, { useState } from 'react';
import { ModalDialog } from '../../components/ModalDialog';
import { NumberInput } from '../../components/ui/NumberInput';
import type { DemandCluster } from '../../store/studioTypes';

export interface ClusterCreateModalProps {
  open: boolean;
  onClose: () => void;
  onCreate: (cluster: DemandCluster) => void;
}

/** 新建可复用纸样 / 套系模板弹窗（从 ClusterCenterPage 拆出以保持页面精简） */
export const ClusterCreateModal: React.FC<ClusterCreateModalProps> = ({
  open,
  onClose,
  onCreate
}) => {
  const [newName, setNewName] = useState('');
  const [newCategory, setNewCategory] = useState<DemandCluster['category']>('CURTAIN_2D');
  const [newMaterialModel, setNewMaterialModel] = useState('');
  const [newWidth, setNewWidth] = useState(1650);
  const [newLength, setNewLength] = useState(2400);
  const [newSizesText, setNewSizesText] = useState('S, M, L');
  const [newPieces, setNewPieces] = useState<
    { name: string; w: number; h: number; qty: number; grainRule: 'STRICT_0' | 'HALF_TURN_180' | 'FREE_90' }[]
  >([
    { name: '主部件 A', w: 600, h: 900, qty: 2, grainRule: 'STRICT_0' },
    { name: '辅件 B', w: 320, h: 480, qty: 2, grainRule: 'FREE_90' }
  ]);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!newName.trim() || !newPieces.length) return;
    const isSlit = newCategory === 'SLITTING_1D';
    const sizes = isSlit
      ? ['标准批次']
      : newSizesText
          .split(/[,，\s]+/)
          .map((s) => s.trim())
          .filter(Boolean);
    const sizeList = sizes.length ? sizes : ['标准规格'];
    const defaultCounts: Record<string, number> = {};
    sizeList.forEach((sz, idx) => {
      defaultCounts[sz] = idx === 0 ? 1 : 0;
    });

    const cluster: DemandCluster = {
      id: 'TPL_' + Date.now().toString(36).toUpperCase(),
      name: newName.trim(),
      code: 'TPL-' + Date.now().toString(36).slice(-4).toUpperCase(),
      category: newCategory,
      dimension: isSlit ? '1D' : '2D',
      subDimension: isSlit ? 'SLITTING_1D' : newCategory === 'DXF_GARMENT' ? 'CONTOUR_2D' : 'RECT_2D',
      description: `包含 ${newPieces.map((p) => p.name).join('、')}，用于快速展开生成待排订单`,
      defaultWidthMm: Number(newWidth) || 1650,
      defaultLengthMm: Number(newLength) || 2000,
      materialModel: newMaterialModel.trim() || 'STANDARD-MAT',
      availableSizes: sizeList,
      defaultSizeCounts: defaultCounts,
      custom: true,
      pieces: newPieces.map((p) => {
        const sizeMap: Record<string, { w: number; h: number }> = {};
        sizeList.forEach((sz, idx) => {
          const scale = isSlit ? 1 : 1 + idx * 0.06;
          sizeMap[sz] = {
            w: Math.round(p.w * scale),
            h: isSlit ? Number(newLength) || p.h : Math.round(p.h * scale)
          };
        });
        return {
          name: p.name,
          quantityPerUnit: Math.max(1, Number(p.qty) || 1),
          grainRule: isSlit ? 'STRICT_0' : p.grainRule,
          sizes: sizeMap
        };
      })
    };
    onCreate(cluster);
    setNewName('');
  };

  return (
    <ModalDialog
      open={open}
      title="新建可复用需求模板（支持二维套系与一维分条）"
      onClose={onClose}
      maxWidth={720}
    >
      <form onSubmit={handleSubmit}>
        <div className="form" style={{ gridTemplateColumns: '115px 1fr', padding: '4px 0 12px' }}>
          <label htmlFor="new-cluster-name">模板名称</label>
          <input
            id="new-cluster-name"
            className="field"
            required
            autoFocus
            placeholder="如：2026秋季工装夹克 / 酒店遮光窗帘套系 / 1200mm保护膜分条组"
            value={newName}
            onChange={(e) => setNewName(e.target.value)}
          />
          <label htmlFor="new-cluster-cat">需求维度与类型</label>
          <select
            id="new-cluster-cat"
            className="field"
            value={newCategory}
            onChange={(e) => {
              const val = e.target.value as DemandCluster['category'];
              setNewCategory(val);
              if (val === 'SLITTING_1D') {
                setNewWidth(4600);
                setNewLength(2000);
                setNewMaterialModel('光学膜-4600');
              } else if (val === 'BOARD_2D') {
                setNewWidth(1220);
                setNewLength(2440);
                setNewMaterialModel('定制板材-1220');
              }
            }}
          >
            <option value="CURTAIN_2D">二维矩形套系（窗帘 / 家纺 / 工业卷材）</option>
            <option value="BOARD_2D">二维板材直刀开料（家具 / 柜体 / 玻璃）</option>
            <option value="SLITTING_1D">一维定长分条（薄膜 / 金属卷 / 涂层面料）</option>
          </select>
          <label htmlFor="new-cluster-mat">默认物料品号</label>
          <input
            id="new-cluster-mat"
            className="field"
            value={newMaterialModel}
            onChange={(e) => setNewMaterialModel(e.target.value)}
            placeholder="选填，用于自动匹配同材质需求与在库母卷"
          />
          <label htmlFor="new-cluster-w">推荐母卷门幅 mm</label>
          <NumberInput
            id="new-cluster-w"
            min={100}
            className="field num"
            value={newWidth}
            onValueChange={setNewWidth}
          />
          <label htmlFor="new-cluster-l">
            {newCategory === 'SLITTING_1D' ? '标准定长卷长 mm' : '预设画布版长 mm'}
          </label>
          <NumberInput
            id="new-cluster-l"
            min={100}
            className="field num"
            value={newLength}
            onValueChange={setNewLength}
          />
          {newCategory !== 'SLITTING_1D' && (
            <>
              <label htmlFor="new-cluster-sizes">尺码/规格档位</label>
              <input
                id="new-cluster-sizes"
                className="field"
                value={newSizesText}
                onChange={(e) => setNewSizesText(e.target.value)}
                placeholder="逗号分隔，如 S, M, L 或 标准高, 挑空高"
              />
            </>
          )}
        </div>

        <div className="sec" style={{ margin: '0 -16px' }}>
          组成部件 / 分条明细
        </div>
        <div className="mp-table-scroll" style={{ marginTop: 8 }}>
          <table className="t">
            <thead>
              <tr>
                <th>部件 / 条宽名称</th>
                <th className="r">{newCategory === 'SLITTING_1D' ? '条宽 mm' : '基准宽 mm'}</th>
                {newCategory !== 'SLITTING_1D' && <th className="r">基准长 mm</th>}
                <th className="r">{newCategory === 'SLITTING_1D' ? '每批卷数' : '每套数量'}</th>
                {newCategory !== 'SLITTING_1D' && <th>丝缕/旋转方向</th>}
                <th />
              </tr>
            </thead>
            <tbody>
              {newPieces.map((p, idx) => (
                <tr key={idx}>
                  <td>
                    <input
                      className="field"
                      value={p.name}
                      onChange={(e) =>
                        setNewPieces((arr) =>
                          arr.map((item, i) => (i === idx ? { ...item, name: e.target.value } : item))
                        )
                      }
                    />
                  </td>
                  <td className="r">
                    <NumberInput
                      min={1}
                      className="field num"
                      style={{ width: 82 }}
                      value={p.w}
                      onValueChange={(v) =>
                        setNewPieces((arr) =>
                          arr.map((item, i) => (i === idx ? { ...item, w: v } : item))
                        )
                      }
                    />
                  </td>
                  {newCategory !== 'SLITTING_1D' && (
                    <td className="r">
                      <NumberInput
                        min={1}
                        className="field num"
                        style={{ width: 82 }}
                        value={p.h}
                        onValueChange={(v) =>
                          setNewPieces((arr) =>
                            arr.map((item, i) => (i === idx ? { ...item, h: v } : item))
                          )
                        }
                      />
                    </td>
                  )}
                  <td className="r">
                    <NumberInput
                      min={1}
                      integer
                      className="field num"
                      style={{ width: 64 }}
                      value={p.qty}
                      onValueChange={(v) =>
                        setNewPieces((arr) =>
                          arr.map((item, i) => (i === idx ? { ...item, qty: v } : item))
                        )
                      }
                    />
                  </td>
                  {newCategory !== 'SLITTING_1D' && (
                    <td>
                      <select
                        className="field"
                        style={{ height: 26, fontSize: 12 }}
                        value={p.grainRule}
                        onChange={(e) =>
                          setNewPieces((arr) =>
                            arr.map((item, i) =>
                              i === idx ? { ...item, grainRule: e.target.value as any } : item
                            )
                          )
                        }
                      >
                        <option value="STRICT_0">严格 0° 经向</option>
                        <option value="FREE_90">允许 90° 旋转</option>
                      </select>
                    </td>
                  )}
                  <td>
                    <button
                      type="button"
                      className="btn sm"
                      onClick={() => setNewPieces((arr) => arr.filter((_, i) => i !== idx))}
                    >
                      移除
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        <div style={{ display: 'flex', gap: 8, marginTop: 14 }}>
          <button
            type="button"
            className="btn sm"
            onClick={() =>
              setNewPieces((arr) => [
                ...arr,
                {
                  name: `规格 ${arr.length + 1}`,
                  w: 450,
                  h: 650,
                  qty: 2,
                  grainRule: 'STRICT_0'
                }
              ])
            }
          >
            ＋ 添加部件
          </button>
          <span className="sp" />
          <button type="button" className="btn" onClick={onClose}>
            取消
          </button>
          <button type="submit" className="btn pri">
            保存需求模板
          </button>
        </div>
      </form>
    </ModalDialog>
  );
};
