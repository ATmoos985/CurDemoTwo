import React from 'react';
import { toast } from '../../lib/core/util.js';
import { DEFAULT_CNC_POST_OPTIONS, StudioSettings } from '../../store/studioSettings';
import { NumberInput } from '../ui/NumberInput';
import { BinarySegmented, SettingsGroupCard, SettingsRow } from '../ui/SettingsPrimitives';

export interface SettingsIntegrationTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  healthInfo: any;
  highlightedRowId?: string | null;
  onSwitchTab?: (tab: 'ai-mcp') => void;
}

export const SettingsIntegrationTab: React.FC<SettingsIntegrationTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  healthInfo,
  highlightedRowId,
  onSwitchTab
}) => {
  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-integration"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsGroupCard
            title="AI 协作与 MCP 接入中心"
            titleId="cfg-group-ai-hub"
            badge={<span className="sc-state-chip ok">25 工具 · 零直扣库存</span>}
            action={
              onSwitchTab ? (
                <button
                  type="button"
                  className="btn pri sm"
                  onClick={() => onSwitchTab('ai-mcp')}
                >
                  前往 AI 与 MCP 连接 →
                </button>
              ) : (
                <a href="#/ai-hub" className="btn pri sm">
                  打开 AI 协同中心 →
                </a>
              )
            }
          >
            <SettingsRow
              label="外部智能体一键接入"
              description="支持 Codex CLI、Claude Desktop、Claude Code、WorkBuddy 与 Cursor 一键写入本机配置，并预留云端 Streamable HTTP 模式"
            >
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                {onSwitchTab && (
                  <button
                    type="button"
                    className="btn sm"
                    onClick={() => onSwitchTab('ai-mcp')}
                  >
                    设置页一键连接
                  </button>
                )}
                <a href="#/ai-hub" className="btn sm">
                  打开 25 工具中心
                </a>
              </div>
            </SettingsRow>
          </SettingsGroupCard>

          <SettingsGroupCard
            title="CAM 导出与随工单打印"
            titleId="cfg-group-export"
            badge={
              draft.developerMode ? (
                <span className={`sc-state-chip ${healthInfo?.status === 'UP' ? 'ok' : ''}`}>
                  {healthInfo?.status === 'UP'
                    ? `服务 UP · 在库料头 ${healthInfo.remnantsInStock ?? 0} 块`
                    : '检测连接中'}
                </span>
              ) : null
            }
          >
            <SettingsRow
              rowId="cfg-row-export-prefix"
              highlighted={highlightedRowId === 'cfg-row-export-prefix'}
              htmlFor="cfg-export-prefix"
              label="CAM 导出文件前缀"
              description="自动拼接规格尺寸与扩展名，例如 CutPlan-1650x1540.dxf"
            >
              <div className="sc-token-preview num">
                <input
                  id="cfg-export-prefix"
                  type="text"
                  maxLength={32}
                  className="sc-prefix-input num"
                  style={{ width: 112 }}
                  value={draft.exportPrefix}
                  onChange={(e) => patchDraft({ exportPrefix: e.target.value })}
                  placeholder="CutPlan"
                />
                <span className="sc-token-sep">-1650x1540</span>
                <span className="sc-ext-badge">.dxf</span>
                <span className="sc-ext-badge">.nc</span>
              </div>
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-ticket-cuts"
              highlighted={highlightedRowId === 'cfg-row-ticket-cuts'}
              label="A4 随工单打印直刀顺序表"
              description="打印生产工单时附带每刀起点 / 终点坐标明细"
            >
              <BinarySegmented
                ariaLabel="A4 随工单打印直刀顺序表"
                checked={draft.ticketShowCuts}
                onChange={(checked) => patchDraft({ ticketShowCuts: checked })}
              />
            </SettingsRow>
          </SettingsGroupCard>

          {draft.developerMode ? (
            <>
              <SettingsGroupCard
                id="cfg-cnc-post-card"
                title="CNC 后处理参数（G-Code 导出）"
                titleId="cfg-group-cnc-post"
                className={highlightedRowId === 'cfg-cnc-post-card' ? 'sc-search-results-card' : ''}
                action={
                  <button
                    type="button"
                    className="btn sm"
                    onClick={() => {
                      patchDraft({
                        cncCutFeed: DEFAULT_CNC_POST_OPTIONS.cutFeed,
                        cncRapidFeed: DEFAULT_CNC_POST_OPTIONS.rapidFeed,
                        cncPlungeDelay: DEFAULT_CNC_POST_OPTIONS.plungeDelay,
                        cncRetractDelay: DEFAULT_CNC_POST_OPTIONS.retractDelay
                      });
                      toast('已恢复默认 CNC 后处理参数');
                    }}
                  >
                    恢复默认
                  </button>
                }
              >
                <SettingsRow
                  htmlFor="cfg-cnc-cut-feed"
                  label="切割进给 cutFeed (mm/min)"
                  description="G01 切削进给率 F 值（默认 4000 mm/min）"
                >
                  <NumberInput
                    id="cfg-cnc-cut-feed"
                    min={100}
                    max={60000}
                    step={100}
                    integer
                    className="field num"
                    style={{ width: 110 }}
                    value={draft.cncCutFeed}
                    onValueChange={(v) => patchDraft({ cncCutFeed: v })}
                  />
                </SettingsRow>

                <SettingsRow
                  htmlFor="cfg-cnc-rapid-feed"
                  label="空程进给 rapidFeed (mm/min)"
                  description="G00 提刀空程速度 F 值（默认 15000 mm/min）"
                >
                  <NumberInput
                    id="cfg-cnc-rapid-feed"
                    min={500}
                    max={100000}
                    step={500}
                    integer
                    className="field num"
                    style={{ width: 110 }}
                    value={draft.cncRapidFeed}
                    onValueChange={(v) => patchDraft({ cncRapidFeed: v })}
                  />
                </SettingsRow>

                <SettingsRow
                  htmlFor="cfg-cnc-plunge-delay"
                  label="下刀延时 plungeDelay (ms)"
                  description="M03 落刀 / 开光后的 G04 稳定延时（默认 200 ms）"
                >
                  <NumberInput
                    id="cfg-cnc-plunge-delay"
                    min={0}
                    max={10000}
                    step={50}
                    integer
                    className="field num"
                    style={{ width: 110 }}
                    value={draft.cncPlungeDelay}
                    onValueChange={(v) => patchDraft({ cncPlungeDelay: v })}
                  />
                </SettingsRow>

                <SettingsRow
                  htmlFor="cfg-cnc-retract-delay"
                  label="抬刀延时 retractDelay (ms)"
                  description="M05 抬刀 / 关光后的 G04 复位延时（默认 100 ms）"
                >
                  <NumberInput
                    id="cfg-cnc-retract-delay"
                    min={0}
                    max={10000}
                    step={50}
                    integer
                    className="field num"
                    style={{ width: 110 }}
                    value={draft.cncRetractDelay}
                    onValueChange={(v) => patchDraft({ cncRetractDelay: v })}
                  />
                </SettingsRow>
              </SettingsGroupCard>

              <SettingsGroupCard
                id="cfg-row-openapi"
                title="开放接口与系统集成契约"
                titleId="cfg-group-openapi"
              >
                <SettingsRow
                  highlighted={highlightedRowId === 'cfg-row-openapi'}
                  label="OpenAPI 3.1 契约"
                  description={<code className="num">/api-v2/openapi.json</code>}
                >
                  <a
                    href="/api-v2/openapi.json"
                    target="_blank"
                    rel="noreferrer"
                    className="btn sm"
                  >
                    查看 JSON ↗
                  </a>
                </SettingsRow>

                <SettingsRow
                  label="MES 派工与报工闭环"
                  description={<code className="num">/api/v2/mes/* · Idempotency-Key</code>}
                >
                  <span className="sc-status-pill ok">
                    <i aria-hidden="true" /> 已启用
                  </span>
                </SettingsRow>

                <SettingsRow
                  label="不可变库存流水对账"
                  description={<code className="num">/api/v2/inventory-ledger/reconciliation</code>}
                >
                  <span className="sc-status-pill ok">
                    <i aria-hidden="true" /> 同事务追加
                  </span>
                </SettingsRow>

                <SettingsRow
                  label="本机 MCP 适配器"
                  description={<code className="num">integrations/mcp · stdio</code>}
                >
                  <span className="sc-status-pill">宿主门禁</span>
                </SettingsRow>
              </SettingsGroupCard>
            </>
          ) : (
            <SettingsGroupCard>
              <SettingsRow
                label="CNC G-Code 后处理参数与开放接口契约已隐藏"
                description="仅在联调数控机床后处理或接入外部系统时需要查看或调整"
              >
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => patchDraft({ developerMode: true })}
                >
                  开启开发者模式
                </button>
              </SettingsRow>
            </SettingsGroupCard>
          )}
        </div>
      </div>
    </div>
  );
};
