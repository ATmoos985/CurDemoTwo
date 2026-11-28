import React, { useMemo, useState } from 'react';
import { CodeBadge, SegmentedControl } from '../../components/ui/MagpiePrimitives';
import {
  MCP_PROMPTS_CATALOG,
  MCP_RESOURCES_CATALOG,
  MCP_SCENARIO_META,
  MCP_TOOLS_CATALOG,
  McpHostFlags,
  McpToolScenario,
  isToolEnabledByFlags
} from '../../utils/mcpCatalog';

export interface AiHubCatalogSectionProps {
  flags: McpHostFlags;
}

type ScenarioFilter = 'ALL' | McpToolScenario;

const SCENARIO_ORDER: McpToolScenario[] = [
  'INSIGHT',
  'COMPUTE',
  'ORCHESTRATION',
  'DEMAND_WRITE'
];

export const AiHubCatalogSection: React.FC<AiHubCatalogSectionProps> = ({ flags }) => {
  const [scenarioFilter, setScenarioFilter] = useState<ScenarioFilter>('ALL');
  const [keyword, setKeyword] = useState('');

  const enabledCount = useMemo(
    () => MCP_TOOLS_CATALOG.filter((tool) => isToolEnabledByFlags(tool, flags)).length,
    [flags]
  );

  const filteredTools = useMemo(() => {
    const q = keyword.trim().toLowerCase();
    return MCP_TOOLS_CATALOG.filter((tool) => {
      if (scenarioFilter !== 'ALL' && tool.scenario !== scenarioFilter) {
        return false;
      }
      if (!q) return true;
      return (
        tool.name.toLowerCase().includes(q) ||
        tool.summary.toLowerCase().includes(q) ||
        tool.requiredScopes.some((s) => s.toLowerCase().includes(q))
      );
    });
  }, [scenarioFilter, keyword]);

  const grouped = useMemo(() => {
    return SCENARIO_ORDER.map((sc) => ({
      scenario: sc,
      meta: MCP_SCENARIO_META[sc],
      items: filteredTools.filter((t) => t.scenario === sc)
    })).filter((g) => g.items.length > 0);
  }, [filteredTools]);

  return (
    <div className="box aihub-card">
      <div className="sec-card-head">
        <div>
          <h2>25 个 MCP 工具能力地图（按 4 大业务场景分组）</h2>
          <span className="muted" style={{ fontSize: 12 }}>
            当前宿主开关下已开放 <strong className="num">{enabledCount} / 25</strong> 个工具 · 所有工具均经 OpenAPI 契约校验
          </span>
        </div>
        <input
          type="search"
          className="field"
          style={{ width: 220 }}
          placeholder="搜索工具名 / 用途 / Scope"
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
        />
      </div>

      <SegmentedControl<ScenarioFilter>
        ariaLabel="MCP 工具场景筛选"
        size="sm"
        value={scenarioFilter}
        onChange={setScenarioFilter}
        options={[
          { value: 'ALL', label: '全部工具', count: MCP_TOOLS_CATALOG.length },
          { value: 'INSIGHT', label: '全景洞察', count: 11, accent: 'indigo' },
          { value: 'COMPUTE', label: '试排预览', count: 8, accent: 'emerald' },
          { value: 'ORCHESTRATION', label: '智能草案', count: 5, accent: 'amber' },
          { value: 'DEMAND_WRITE', label: '需求入池', count: 1 }
        ]}
      />

      <div className="aihub-tool-groups">
        {grouped.length === 0 ? (
          <div className="empty">没有匹配的工具条目</div>
        ) : (
          grouped.map((group) => (
            <details
              key={group.scenario}
              className="aihub-tool-group"
              open={scenarioFilter !== 'ALL' || Boolean(keyword.trim()) || group.scenario === 'INSIGHT'}
            >
              <summary>
                <span>
                  {group.meta.title}（{group.items.length}）
                </span>
                <span className="muted" style={{ fontSize: 11.5, fontWeight: 400 }}>
                  {group.meta.subtitle}
                </span>
              </summary>
              <div className="aihub-tool-list">
                {group.items.map((tool) => {
                  const enabled = isToolEnabledByFlags(tool, flags);
                  return (
                    <article
                      key={tool.name}
                      className={`aihub-tool-card ${enabled ? '' : 'is-muted'}`}
                    >
                      <div className="aihub-tool-card-head">
                        <code>{tool.name}</code>
                        <span className={`tag ${enabled ? 'ok' : 'kind'}`}>
                          {enabled ? '已开放' : '需开开关'}
                        </span>
                      </div>
                      <p>{tool.summary}</p>
                      <div className="aihub-tool-meta">
                        <span className="tag kind">{tool.safetyTag}</span>
                        {tool.requiredScopes.map((scope) => (
                          <CodeBadge key={scope}>{scope}</CodeBadge>
                        ))}
                      </div>
                    </article>
                  );
                })}
              </div>
            </details>
          ))
        )}
      </div>

      {/* 2 Resources + 3 Prompts */}
      <div className="aihub-meta-pairs">
        <div className="aihub-token-box">
          <strong style={{ fontSize: 12.5 }}>内置 MCP Resources（{MCP_RESOURCES_CATALOG.length}）</strong>
          {MCP_RESOURCES_CATALOG.map((res) => (
            <div key={res.uri} style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <CodeBadge>{res.uri}</CodeBadge>
                <span className="tag kind num">{res.mimeType}</span>
              </div>
              <span className="muted" style={{ fontSize: 11 }}>
                {res.description}
              </span>
            </div>
          ))}
        </div>

        <div className="aihub-token-box">
          <strong style={{ fontSize: 12.5 }}>内置工作流 Prompts（{MCP_PROMPTS_CATALOG.length}）</strong>
          {MCP_PROMPTS_CATALOG.map((prompt) => (
            <div key={prompt.name} style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                <CodeBadge>{prompt.name}</CodeBadge>
                <span style={{ fontSize: 11.5, fontWeight: 600 }}>{prompt.title}</span>
              </div>
              <span className="muted" style={{ fontSize: 11 }}>
                {prompt.description}
              </span>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
};
