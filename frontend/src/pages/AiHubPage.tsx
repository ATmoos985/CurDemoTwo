import React, { useCallback, useEffect, useState } from 'react';
import '../styles/theme-ai-hub.css';
import '../styles/security-views.css';
import type { AuthSession } from '../utils/authClient';
import { MCP_HOST_PRESETS, McpHostFlags } from '../utils/mcpCatalog';
import { canIssueAllAgents, canManageMyAgents } from '../utils/rbacPermissions';
import { WorkbenchDraftDto, fetchWorkbenchDrafts } from './workbench/draftInboxApi';
import { AiHubCatalogSection } from './aiHub/AiHubCatalogSection';
import { AiHubConnectionWizard } from './aiHub/AiHubConnectionWizard';
import { AiHubPromptsAndDrafts } from './aiHub/AiHubPromptsAndDrafts';

export interface AiHubPageProps {
  auth?: AuthSession;
}

interface ProbeSummary {
  healthOk: boolean;
  healthStatus: string;
  revision: number | null;
  engineLabel: string;
  loading: boolean;
}

export const AiHubPage: React.FC<AiHubPageProps> = ({ auth }) => {
  const [flags, setFlags] = useState<McpHostFlags>(() => ({ ...MCP_HOST_PRESETS[2].flags }));
  const [probe, setProbe] = useState<ProbeSummary>({
    healthOk: false,
    healthStatus: '探测中',
    revision: null,
    engineLabel: '探测中',
    loading: true
  });
  const [drafts, setDrafts] = useState<WorkbenchDraftDto[]>([]);
  const [pendingTotal, setPendingTotal] = useState(0);
  const [draftsLoading, setDraftsLoading] = useState(false);

  const loadDrafts = useCallback(async () => {
    setDraftsLoading(true);
    try {
      const page = await fetchWorkbenchDrafts({ status: 'PENDING_CONFIRMATION', page: 0, size: 6 });
      setDrafts(page.items);
      setPendingTotal(page.pendingCount);
    } catch {
      setDrafts([]);
    } finally {
      setDraftsLoading(false);
    }
  }, []);

  const loadProbes = useCallback(async () => {
    setProbe((prev) => ({ ...prev, loading: true }));
    try {
      const [healthRes, capRes] = await Promise.all([
        fetch('/api/v2/health', { cache: 'no-store' }),
        fetch('/api/v2/capabilities', { cache: 'no-store' })
      ]);
      const healthData = healthRes.ok ? await healthRes.json().catch(() => null) : null;
      const capData = capRes.ok ? await capRes.json().catch(() => null) : null;
      const engines: string[] = Array.isArray(capData?.engines)
        ? capData.engines.map((e: any) => String(e?.name || e?.id || e))
        : [];
      setProbe({
        healthOk: Boolean(healthRes.ok && healthData?.status === 'UP'),
        healthStatus: healthData?.status ? String(healthData.status) : healthRes.ok ? 'UP' : '异常',
        revision: typeof healthData?.revision === 'number' ? healthData.revision : null,
        engineLabel: engines.length > 0 ? engines.join(' / ') : capRes.ok ? 'Java + 原生排料引擎就绪' : '引擎待连接',
        loading: false
      });
    } catch {
      setProbe({
        healthOk: false,
        healthStatus: '离线',
        revision: null,
        engineLabel: '未能连接服务端',
        loading: false
      });
    }
  }, []);

  useEffect(() => {
    void loadProbes();
    void loadDrafts();
  }, [loadProbes, loadDrafts]);

  const showAdminUsersLink = canIssueAllAgents(auth);
  const showPersonalAgentsNote = canManageMyAgents(auth);

  return (
    <div className="mp-page-shell aihub-shell">
      <div className="mp-page-head">
        <div className="mp-page-title-block">
          <h1>AI 协作与 MCP 接入中心</h1>
          <span className="mp-page-summary">
            连接 Codex CLI、Claude Desktop、Cursor 与 Pi 智能体 · 25 个标准工业工具与零库存直扣隔离门禁
          </span>
        </div>
        <div className="sp" />
        <div className="aihub-status-strip">
          <span className={`tag ${probe.healthOk ? 'ok' : 'warn'} num`}>
            服务 {probe.healthStatus}
            {probe.revision !== null ? ` · rev.${probe.revision}` : ''}
          </span>
          <span className="tag kind">{probe.engineLabel}</span>
          <span className="tag run num">待审 AI 草案 {pendingTotal}</span>
          <button
            type="button"
            className="btn sm"
            disabled={probe.loading}
            onClick={() => {
              void loadProbes();
              void loadDrafts();
            }}
          >
            刷新状态
          </button>
        </div>
      </div>

      {/* 安全红线横幅 */}
      <section className="aihub-redline-banner" role="note" aria-label="AI 协同安全红线">
        <div className="aihub-redline-copy">
          <strong>安全红线：AI 绝不直接锁库、报工或扣减实物库存（服务端 403 硬拦截）</strong>
          <p>
            外部智能体仅可执行只读全景查询、纯计算试排预览、写入待排需求池与生成防篡改待审批草案；
            所有正式排产落库、裁床报工、质检放行与仓储出入库均需授权人工操作员在工作台核对画布后确认提交。
          </p>
        </div>
        <div className="aihub-redline-actions">
          <a
            href="#/workbench?openDrafts=1"
            className={`btn sm ${pendingTotal > 0 ? 'pri cp-cta-guide' : ''}`}
          >
            打开工作台收件箱{pendingTotal > 0 ? ` (${pendingTotal})` : ''} →
          </a>
          {showAdminUsersLink ? (
            <a href="#/users" className="btn sm">
              管理全部 Agent 凭证
            </a>
          ) : showPersonalAgentsNote ? (
            <a href="#/profile" className="btn sm">
              个人中心管理凭据
            </a>
          ) : null}
        </div>
      </section>

      {/* 上半区：4 步连接向导 */}
      <AiHubConnectionWizard auth={auth} flags={flags} onChangeFlags={setFlags} />

      {/* 下半区：25 工具能力地图 + 实战提示词 + 待确认草案 */}
      <section className="aihub-bottom-grid">
        <AiHubCatalogSection flags={flags} />
        <AiHubPromptsAndDrafts
          drafts={drafts}
          pendingTotal={pendingTotal}
          draftsLoading={draftsLoading}
          onRefreshDrafts={() => void loadDrafts()}
        />
      </section>
    </div>
  );
};
