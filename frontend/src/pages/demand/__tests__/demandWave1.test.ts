import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { DemandCreatePage } from '../../DemandCreatePage';
import { DemandLibraryPage } from '../../DemandLibraryPage';
import { ClusterCenterPage } from '../../ClusterCenterPage';
import {
  DemandAdvancedMetaFields,
  EMPTY_ADVANCED_META,
  countFilledAdvancedMeta
} from '../DemandAdvancedMetaFields';
import { canWriteDemandPlan } from '../demandCreateTypes';
import type { AuthSession } from '../../../utils/authClient';

const makeAuth = (role: string, enabled = true, scopes: string[] = []): AuthSession => ({
  enabled,
  authenticated: true,
  username: `${role.toLowerCase()}-user`,
  displayName: role,
  role,
  roles: [role],
  actorType: 'USER',
  agentId: null,
  scopes
});

describe('Wave 1 需求建单减法、三页规整与权限控制', () => {
  it('countFilledAdvancedMeta 准确统计 10 项选填生产属性且默认全空为 0', () => {
    expect(countFilledAdvancedMeta(EMPTY_ADVANCED_META)).toBe(0);
    expect(
      countFilledAdvancedMeta({
        ...EMPTY_ADVANCED_META,
        externalRef: 'SO-001',
        priority: 'URGENT',
        dueDate: '2026-12-01',
        strictBatchMatch: true,
        machineId: '裁床-01'
      })
    ).toBe(5);

    const html = renderToStaticMarkup(
      React.createElement(DemandAdvancedMetaFields, {
        idPrefix: 'test-meta',
        values: EMPTY_ADVANCED_META,
        onChange: () => {}
      })
    );
    expect(html).toContain('id="test-meta-ext"');
    expect(html).toContain('id="test-meta-priority"');
    expect(html).toContain('id="test-meta-duedate"');
    expect(html).toContain('id="test-meta-customer"');
    expect(html).toContain('id="test-meta-kit"');
    expect(html).toContain('id="test-meta-batch"');
    expect(html).toContain('id="test-meta-color"');
    expect(html).toContain('id="test-meta-machine"');
    expect(html).toContain('id="test-meta-shift"');
    expect(html).toContain('id="test-meta-strict-batch"');
  });

  it('DemandCreatePage 移除硬编码 TC涤棉-B2026 初值，默认收起高级属性与排程预设，并展示示例提示与必填标注', () => {
    const html = renderToStaticMarkup(React.createElement(DemandCreatePage));
    expect(html).toContain('<h1>需求管理</h1>');
    expect(html).toMatch(/<input[^>]*id="dp-mat"[^>]*value=""/);
    expect(html).toContain('data-testid="demand-dimension-hint"');
    expect(html).toContain('data-testid="demand-sample-banner"');
    expect(html).toContain('data-testid="demand-clear-sample-btn"');
    expect(html).toContain('* 必填');
    expect(html).toContain('data-testid="demand-advanced-meta-details"');
    expect(html).toContain('data-testid="demand-preschedule-details"');
    expect(html).not.toContain('<details class="dc-fold" data-testid="demand-advanced-meta-details" open');
    expect(html).not.toContain('<details class="dc-fold" data-testid="demand-preschedule-details" open');
    expect(html).toContain('保存并去搭切排程 →');
    expect(html).not.toContain('data-testid="demand-readonly-banner"');
  });

  it('canWriteDemandPlan 正确区分免登、ADMIN/PLANNER 与只读角色', () => {
    expect(canWriteDemandPlan(undefined)).toBe(true);
    expect(canWriteDemandPlan(makeAuth('OPERATOR', false))).toBe(true);
    expect(canWriteDemandPlan(makeAuth('ADMIN', true))).toBe(true);
    expect(canWriteDemandPlan(makeAuth('PLANNER', true))).toBe(true);
    expect(canWriteDemandPlan(makeAuth('OPERATOR', true))).toBe(false);
    expect(canWriteDemandPlan(makeAuth('INSPECTOR', true))).toBe(false);
    expect(canWriteDemandPlan(makeAuth('WAREHOUSE', true))).toBe(false);
    // USER 主体严格以 role 为准，不因冗余 scopes 越权放行
    expect(canWriteDemandPlan(makeAuth('OPERATOR', true, ['PLAN_WRITE']))).toBe(false);
  });

  it('DemandCreatePage / DemandLibraryPage / ClusterCenterPage 在只读角色下展示角色提示条并禁用写按钮', () => {
    const operatorAuth = makeAuth('OPERATOR', true);

    const createHtml = renderToStaticMarkup(React.createElement(DemandCreatePage, { auth: operatorAuth }));
    expect(createHtml).toContain('data-testid="demand-readonly-banner"');
    expect(createHtml).toContain('裁床操作员');
    expect(createHtml).toContain('ADMIN');
    expect(createHtml).toContain('PLANNER');
    expect(createHtml).toMatch(/<button[^>]*type="submit"[^>]*disabled/);

    const libHtml = renderToStaticMarkup(React.createElement(DemandLibraryPage, { auth: operatorAuth }));
    expect(libHtml).toContain('<h1>需求库</h1>');
    expect(libHtml).toContain('data-testid="demand-readonly-banner"');
    expect(libHtml).toContain('从纸样模板下单');

    const clusterHtml = renderToStaticMarkup(React.createElement(ClusterCenterPage, { auth: operatorAuth }));
    expect(clusterHtml).toContain('<h1>需求模板库</h1>');
    expect(clusterHtml).toContain('data-testid="demand-readonly-banner"');
    expect(clusterHtml).toContain('生成待排订单');
    expect(clusterHtml).toContain('直接试排 →');
  });
});
