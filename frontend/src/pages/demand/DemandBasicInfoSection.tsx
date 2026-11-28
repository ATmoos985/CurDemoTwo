import React from 'react';
import { SegmentedControl } from '../../components/ui/MagpiePrimitives';
import type { DemandFamilySummary } from '../../store/studioTypes';
import {
  CREATE_DIM_OPTIONS,
  DIMENSION_HINTS,
  DimensionKey,
  ParsedFileContext,
  downloadDemandTemplate
} from './demandCreateTypes';
import {
  DemandAdvancedMetaFields,
  DemandAdvancedMetaValues,
  countFilledAdvancedMeta
} from './DemandAdvancedMetaFields';

export interface DemandBasicInfoSectionProps {
  mergeTargetId: string;
  mergeTargetFamily: DemandFamilySummary | null;
  onCancelMerge: () => void;
  isDragOver: boolean;
  onSetIsDragOver: (v: boolean) => void;
  fileInputRef: React.RefObject<HTMLInputElement | null>;
  onFileInputChange: (e: React.ChangeEvent<HTMLInputElement>) => void;
  onDrop: (e: React.DragEvent) => void;
  parsedFile: ParsedFileContext | null;
  onOpenImportWizard: () => void;
  onOpenDxfWizard: () => void;
  createDim: DimensionKey;
  onSetCreateDim: (d: DimensionKey) => void;
  familyName: string;
  setFamilyName: (v: string) => void;
  materialModel: string;
  setMaterialModel: (v: string) => void;
  materialOptions: string[];
  advancedMeta: DemandAdvancedMetaValues;
  onChangeAdvancedMeta: (patch: Partial<DemandAdvancedMetaValues>) => void;
  batchNoOptions: string[];
  colorOptions: string[];
  canWrite?: boolean;
}

export const DemandBasicInfoSection: React.FC<DemandBasicInfoSectionProps> = ({
  mergeTargetId,
  mergeTargetFamily,
  onCancelMerge,
  isDragOver,
  onSetIsDragOver,
  fileInputRef,
  onFileInputChange,
  onDrop,
  parsedFile,
  onOpenImportWizard,
  onOpenDxfWizard,
  createDim,
  onSetCreateDim,
  familyName,
  setFamilyName,
  materialModel,
  setMaterialModel,
  materialOptions,
  advancedMeta,
  onChangeAdvancedMeta,
  batchNoOptions,
  colorOptions,
  canWrite = true
}) => {
  const filledMetaCount = countFilledAdvancedMeta(advancedMeta);

  return (
    <>
      {mergeTargetId && (
        <div className="dc-append-banner">
          <span>
            追加模式：<b>{mergeTargetFamily?.name || mergeTargetId}</b>
          </span>
          <button type="button" className="btn sm" onClick={onCancelMerge}>
            切回新建
          </button>
        </div>
      )}

      <div
        className={`dc-dropzone ${isDragOver ? 'is-dragover' : ''}`}
        role="button"
        tabIndex={0}
        aria-label="拖拽或点击上传 DXF、Excel、CSV 或 JSON 文件自动识别需求"
        onClick={() => fileInputRef.current?.click()}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            fileInputRef.current?.click();
          }
        }}
        onDragEnter={(e) => {
          e.preventDefault();
          onSetIsDragOver(true);
        }}
        onDragOver={(e) => {
          e.preventDefault();
          onSetIsDragOver(true);
        }}
        onDragLeave={(e) => {
          if (!e.currentTarget.contains(e.relatedTarget as Node)) {
            onSetIsDragOver(false);
          }
        }}
        onDrop={onDrop}
      >
        <div className="dc-drop-tpl-corner" onClick={(e) => e.stopPropagation()}>
          <span className="dc-drop-tpl-label">示例模板：</span>
          <button
            type="button"
            className="dc-tpl-link"
            data-testid="demand-template-csv-btn"
            onClick={() => downloadDemandTemplate('csv')}
          >
            CSV模板
          </button>
          <button
            type="button"
            className="dc-tpl-link"
            data-testid="demand-template-xlsx-btn"
            onClick={() => downloadDemandTemplate('xlsx')}
          >
            Excel模板
          </button>
          <button
            type="button"
            className="dc-tpl-link"
            data-testid="demand-template-bom-xlsx-btn"
            onClick={() => downloadDemandTemplate('bom_xlsx')}
          >
            BOM模板
          </button>
        </div>

        <input
          ref={fileInputRef}
          type="file"
          accept=".dxf,.xlsx,.xls,.csv,.tsv,.json"
          hidden
          onChange={onFileInputChange}
        />
        <span className="dc-drop-ico" aria-hidden="true">
          <svg viewBox="0 0 18 18" width="18" height="18">
            <path
              d="M9 12V3.5m0 0L5.8 6.7M9 3.5l3.2 3.2M3.2 12.2v1.6a1.4 1.4 0 0 0 1.4 1.4h8.8a1.4 1.4 0 0 0 1.4-1.4v-1.6"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.5"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </svg>
        </span>
        <div className="dc-drop-title">
          {isDragOver ? '松开鼠标立即识别文件' : '拖拽文件到此自动识别，或点击上传'}
        </div>
        <div className="dc-drop-hint">
          支持 DXF 纸样、Excel / BOM 展开、CSV、JSON，也可直接在右侧手填
        </div>
        {parsedFile && (
          <div className="dc-file-pill" title={parsedFile.fileName}>
            已识别：{parsedFile.fileName}
          </div>
        )}
        <div
          className="dc-drop-foot"
          onClick={(e) => e.stopPropagation()}
        >
          <button
            type="button"
            className="btn sm soft-accent"
            data-testid="demand-import-wizard-btn"
            onClick={onOpenImportWizard}
          >
            表格 / BOM 导入
          </button>
          <button
            type="button"
            className="btn sm"
            data-testid="demand-dxf-wizard-btn"
            onClick={onOpenDxfWizard}
          >
            DXF 几何导入
          </button>
        </div>
      </div>

      <div className="dc-sec">
        <div className="dc-sec-head">
          <span className="dc-sec-title">1. 工艺维度与订单标识</span>
          <a className="dc-inline-link" href="#/clusters">
            从纸样模板选款 →
          </a>
        </div>

        <SegmentedControl
          options={CREATE_DIM_OPTIONS}
          value={createDim}
          onChange={(next) => {
            if (!mergeTargetId) onSetCreateDim(next);
          }}
          ariaLabel="选择裁切维度"
          size="sm"
          fullWidth
        />
        <p className="dc-dim-hint" data-testid="demand-dimension-hint">
          {DIMENSION_HINTS[createDim]}
        </p>

        {!mergeTargetId && (
          <>
            <div className="dc-grid-2">
              <div className="dc-field">
                <label htmlFor="dp-name">
                  订单名称 <small>选填</small>
                </label>
                <input
                  id="dp-name"
                  className="field"
                  placeholder="留空按时间自动命名"
                  disabled={!canWrite}
                  value={familyName}
                  onChange={(e) => setFamilyName(e.target.value)}
                />
              </div>
              <div className="dc-field">
                <label htmlFor="dp-mat">
                  物料品号 <small>选填</small>
                </label>
                <input
                  id="dp-mat"
                  list="dc-mat-list"
                  className="field num"
                  placeholder="留空默认通用料"
                  disabled={!canWrite}
                  value={materialModel}
                  onChange={(e) => setMaterialModel(e.target.value)}
                />
                <datalist id="dc-mat-list">
                  {materialOptions.map((m) => (
                    <option key={m} value={m} />
                  ))}
                </datalist>
              </div>
            </div>

            <details className="dc-fold" data-testid="demand-advanced-meta-details">
              <summary className="dc-fold-summary">
                <span>高级生产属性（工单号 / 交期 / 客户 / 缸号 / 机台）</span>
                <span className={`dc-fold-badge ${filledMetaCount > 0 ? 'is-filled' : ''}`}>
                  {filledMetaCount > 0 ? `已填 ${filledMetaCount} 项` : '选填'}
                </span>
              </summary>
              <div className="dc-fold-body">
                <DemandAdvancedMetaFields
                  idPrefix="dp"
                  values={advancedMeta}
                  onChange={onChangeAdvancedMeta}
                  batchNoOptions={batchNoOptions}
                  colorOptions={colorOptions}
                  disabled={!canWrite}
                />
              </div>
            </details>
          </>
        )}
      </div>
    </>
  );
};
