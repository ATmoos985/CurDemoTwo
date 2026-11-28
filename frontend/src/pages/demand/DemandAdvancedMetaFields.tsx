import React from 'react';

export interface DemandAdvancedMetaValues {
  externalRef: string;
  priority: 'NORMAL' | 'HIGH' | 'URGENT' | string;
  dueDate: string;
  customerName: string;
  kittingGroup: string;
  requiredBatchNo: string;
  requiredColor: string;
  strictBatchMatch: boolean;
  machineId: string;
  shiftTeam: string;
}

export const EMPTY_ADVANCED_META: DemandAdvancedMetaValues = {
  externalRef: '',
  priority: 'NORMAL',
  dueDate: '',
  customerName: '',
  kittingGroup: '',
  requiredBatchNo: '',
  requiredColor: '',
  strictBatchMatch: false,
  machineId: '',
  shiftTeam: ''
};

/** 计算已填写的高级生产属性数量，用于在折叠标题显示徽标 */
export function countFilledAdvancedMeta(meta: DemandAdvancedMetaValues): number {
  let count = 0;
  if (meta.externalRef.trim()) count += 1;
  if (String(meta.priority || 'NORMAL').toUpperCase() !== 'NORMAL') count += 1;
  if (meta.dueDate.trim()) count += 1;
  if (meta.customerName.trim()) count += 1;
  if (meta.kittingGroup.trim()) count += 1;
  if (meta.requiredBatchNo.trim()) count += 1;
  if (meta.requiredColor.trim()) count += 1;
  if (meta.strictBatchMatch) count += 1;
  if (meta.machineId.trim()) count += 1;
  if (meta.shiftTeam.trim()) count += 1;
  return count;
}

export interface DemandAdvancedMetaFieldsProps {
  idPrefix: string;
  values: DemandAdvancedMetaValues;
  onChange: (patch: Partial<DemandAdvancedMetaValues>) => void;
  batchNoOptions?: string[];
  colorOptions?: string[];
  disabled?: boolean;
  strictBatchHint?: string;
}

/**
 * 10 项选填 MES / 生产属性共用表单组件。
 * 同时复用于新建需求页默认折叠区块与需求库属性编辑弹窗，消除重复代码。
 */
export const DemandAdvancedMetaFields: React.FC<DemandAdvancedMetaFieldsProps> = ({
  idPrefix,
  values,
  onChange,
  batchNoOptions = [],
  colorOptions = [],
  disabled = false,
  strictBatchHint = '绑卷/选料强校验缸号色号防色差'
}) => {
  const batchListId = `${idPrefix}-batch-list`;
  const colorListId = `${idPrefix}-color-list`;

  return (
    <div className="dc-adv-meta">
      <div className="dc-grid-2">
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-ext`}>
            外部工单号 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-ext`}
            className="field num"
            placeholder="MES / ERP 单号"
            disabled={disabled}
            value={values.externalRef}
            onChange={(e) => onChange({ externalRef: e.target.value })}
          />
        </div>
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-priority`}>
            生产优先级 <small>默认普通</small>
          </label>
          <select
            id={`${idPrefix}-priority`}
            className="field"
            disabled={disabled}
            value={String(values.priority || 'NORMAL').toUpperCase()}
            onChange={(e) => onChange({ priority: e.target.value as 'NORMAL' | 'HIGH' | 'URGENT' })}
          >
            <option value="NORMAL">普通 (NORMAL)</option>
            <option value="HIGH">高优 (HIGH)</option>
            <option value="URGENT">加急 (URGENT)</option>
          </select>
        </div>
      </div>

      <div className="dc-grid-2">
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-duedate`}>
            承诺交期 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-duedate`}
            type="date"
            className="field num"
            disabled={disabled}
            value={values.dueDate}
            onChange={(e) => onChange({ dueDate: e.target.value })}
          />
        </div>
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-customer`}>
            客户名称 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-customer`}
            className="field"
            placeholder="如：优衣库华东仓"
            disabled={disabled}
            value={values.customerName}
            onChange={(e) => onChange({ customerName: e.target.value })}
          />
        </div>
      </div>

      <div className="dc-grid-2">
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-kit`}>
            齐套组 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-kit`}
            className="field num"
            placeholder="如：KIT-2026-W48"
            disabled={disabled}
            value={values.kittingGroup}
            onChange={(e) => onChange({ kittingGroup: e.target.value })}
          />
        </div>
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-batch`}>
            指定缸号 <small>防色差</small>
          </label>
          <input
            id={`${idPrefix}-batch`}
            list={batchNoOptions.length > 0 ? batchListId : undefined}
            className="field num"
            placeholder="如：BAT-202609-A1"
            disabled={disabled}
            value={values.requiredBatchNo}
            onChange={(e) => onChange({ requiredBatchNo: e.target.value })}
          />
          {batchNoOptions.length > 0 && (
            <datalist id={batchListId}>
              {batchNoOptions.map((b) => (
                <option key={b} value={b} />
              ))}
            </datalist>
          )}
        </div>
      </div>

      <div className="dc-grid-2">
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-color`}>
            指定色号 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-color`}
            list={colorOptions.length > 0 ? colorListId : undefined}
            className="field"
            placeholder="如：藏青"
            disabled={disabled}
            value={values.requiredColor}
            onChange={(e) => onChange({ requiredColor: e.target.value })}
          />
          {colorOptions.length > 0 && (
            <datalist id={colorListId}>
              {colorOptions.map((c) => (
                <option key={c} value={c} />
              ))}
            </datalist>
          )}
        </div>
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-machine`}>
            指定机台 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-machine`}
            className="field num"
            placeholder="如：裁床-01"
            disabled={disabled}
            value={values.machineId}
            onChange={(e) => onChange({ machineId: e.target.value })}
          />
        </div>
      </div>

      <div className="dc-grid-2">
        <div className="dc-field">
          <label htmlFor={`${idPrefix}-shift`}>
            指定班组 <small>选填</small>
          </label>
          <input
            id={`${idPrefix}-shift`}
            className="field"
            placeholder="如：甲班"
            disabled={disabled}
            value={values.shiftTeam}
            onChange={(e) => onChange({ shiftTeam: e.target.value })}
          />
        </div>
        <div className="dc-field" style={{ justifyContent: 'flex-end' }}>
          <label className={`dc-strict-check ${values.strictBatchMatch ? 'is-on' : ''}`}>
            <input
              id={`${idPrefix}-strict-batch`}
              type="checkbox"
              className="ux-switch"
              disabled={disabled}
              checked={values.strictBatchMatch}
              onChange={(e) => onChange({ strictBatchMatch: e.target.checked })}
            />
            <span>
              <strong>同单同缸强约束</strong>
              <span className="dc-strict-hint">{strictBatchHint}</span>
            </span>
          </label>
        </div>
      </div>
    </div>
  );
};
