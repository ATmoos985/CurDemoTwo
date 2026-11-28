import React from 'react';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { toast } from '../../lib/core/util.js';
import { MCP_QUICK_PROMPT_CARDS } from '../../utils/mcpCatalog';
import type { WorkbenchDraftDto } from '../workbench/draftInboxApi';

export interface AiHubPromptsAndDraftsProps {
  drafts: WorkbenchDraftDto[];
  pendingTotal: number;
  draftsLoading: boolean;
  onRefreshDrafts: () => void;
}

export const AiHubPromptsAndDrafts: React.FC<AiHubPromptsAndDraftsProps> = ({
  drafts,
  pendingTotal,
  draftsLoading,
  onRefreshDrafts
}) => {
  const handleCopyPrompt = async (title: string, text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast(`已复制实战提示词：${title}`);
    } catch {
      toast('自动复制失败，请手动复制');
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      {/* 4 张实战提示词 */}
      <section className="box aihub-card" aria-label="一键复制实战提示词">
        <div className="sec-card-head">
          <div>
            <h2>实战提示词模板（4）</h2>
            <span className="muted" style={{ fontSize: 12 }}>
              复制后直接发送给已连接的 Codex / Claude / Cursor 智能体
            </span>
          </div>
        </div>

        <div className="aihub-prompt-grid">
          {MCP_QUICK_PROMPT_CARDS.map((card) => (
            <article key={card.id} className="aihub-prompt-card">
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <strong style={{ fontSize: 12.5 }}>{card.title}</strong>
                  <span className="tag kind">{card.scenarioTag}</span>
                </div>
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => void handleCopyPrompt(card.title, card.promptText)}
                >
                  复制提示词
                </button>
              </div>
              <p>{card.promptText}</p>
            </article>
          ))}
        </div>
      </section>

      {/* 待确认 AI 草案直通列表 */}
      <section className="box aihub-card" aria-label="待确认 AI 草案预览直达">
        <div className="sec-card-head">
          <div>
            <h2>待确认 AI 草案直达（{pendingTotal}）</h2>
            <span className="muted" style={{ fontSize: 12 }}>
              草案均未锁扣实物库存，点击前往工作台画布核对后确认落库
            </span>
          </div>
          <button
            type="button"
            className="btn sm"
            disabled={draftsLoading}
            onClick={onRefreshDrafts}
          >
            {draftsLoading ? '刷新中…' : '刷新'}
          </button>
        </div>

        {drafts.length === 0 ? (
          <div className="empty">
            暂无待确认 AI 草案。可通过上方连接外部智能体试排后生成草案，或在工作台发起排产。
          </div>
        ) : (
          <div className="aihub-draft-list">
            {drafts.map((d) => {
              const targetUrl = `#/workbench?draftId=${encodeURIComponent(d.draftId)}`;
              return (
                <div key={d.draftId} className="aihub-draft-item">
                  <div className="aihub-draft-meta">
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                      <CodeBadge>{d.draftId}</CodeBadge>
                      <span className={`tag ${d.stale ? 'warn' : 'run'}`}>
                        {d.stale ? '版本已变化' : '待人工确认'}
                      </span>
                    </div>
                    <strong>
                      任务 {d.target?.taskId || '未知'} · 材料 {d.target?.materialId || '自由画布'}
                    </strong>
                    <span className="num">
                      到期：{d.expiresAt ? new Date(d.expiresAt).toLocaleString('zh-CN', { hour12: false }) : '—'}
                      {d.note ? ` · ${d.note}` : ''}
                    </span>
                  </div>
                  <a href={targetUrl} className="btn pri sm">
                    接管审核 →
                  </a>
                </div>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
};
