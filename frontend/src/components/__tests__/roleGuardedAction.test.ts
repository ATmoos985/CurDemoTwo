import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { RoleGuardedButton, RoleReadOnlyBanner } from '../RoleGuardedAction';
import { InventoryToolbar } from '../../pages/inventory/InventoryToolbar';
import { ReconciliationQualityTab } from '../../pages/reconciliation/ReconciliationQualityTab';
import type { AuthSession } from '../../utils/authClient';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';

function makeUser(role: string): AuthSession {
  return {
    enabled: true,
    authenticated: true,
    username: role.toLowerCase(),
    displayName: role,
    role,
    roles: [role],
    actorType: 'USER',
    scopes: []
  };
}

describe('RoleGuardedAction 与核心业务页全站 RBAC 显性化收口', () => {
  it('RoleGuardedButton 在无权角色下置灰禁用并展示原因，授权角色与免登态正常可用', () => {
    const deniedHtml = renderToStaticMarkup(
      React.createElement(
        RoleGuardedButton,
        { auth: makeUser('OPERATOR'), capability: 'WAREHOUSE_WRITE' },
        '登记母卷'
      )
    );
    expect(deniedHtml).toContain('disabled=""');
    expect(deniedHtml).toContain('data-guard-allowed="false"');
    expect(deniedHtml).toContain('仓储管理员');

    const allowedHtml = renderToStaticMarkup(
      React.createElement(
        RoleGuardedButton,
        { auth: makeUser('WAREHOUSE'), capability: 'WAREHOUSE_WRITE' },
        '登记母卷'
      )
    );
    expect(allowedHtml).not.toContain('disabled=""');
    expect(allowedHtml).toContain('data-guard-allowed="true"');

    const sandboxHtml = renderToStaticMarkup(
      React.createElement(
        RoleGuardedButton,
        { auth: LOCAL_FALLBACK_SESSION, capability: 'QUALITY_WRITE' },
        '质检放行'
      )
    );
    expect(sandboxHtml).not.toContain('disabled=""');
    expect(sandboxHtml).toContain('data-guard-allowed="true"');
  });

  it('RoleReadOnlyBanner 对无权角色渲染只读提示条，对授权角色返回空', () => {
    const bannerHtml = renderToStaticMarkup(
      React.createElement(RoleReadOnlyBanner, {
        auth: makeUser('INSPECTOR'),
        capability: 'PLAN_WRITE',
        actionSummary: '仅计划员可执行排产落库。'
      })
    );
    expect(bannerHtml).toContain('data-testid="role-readonly-banner"');
    expect(bannerHtml).toContain('只读浏览模式');
    expect(bannerHtml).toContain('质检员');

    const emptyHtml = renderToStaticMarkup(
      React.createElement(RoleReadOnlyBanner, {
        auth: makeUser('PLANNER'),
        capability: 'PLAN_WRITE'
      })
    );
    expect(emptyHtml).toBe('');
  });

  it('InventoryToolbar 对非仓储角色显性禁用写按钮并展示只读提示条', () => {
    const html = renderToStaticMarkup(
      React.createElement(InventoryToolbar, {
        auth: makeUser('PLANNER'),
        productGroups: [],
        filteredProducts: [],
        rollsCount: 0,
        passedRollTotal: 0,
        availableRemnantTotal: 0,
        previewOpen: true,
        onExpandPreview: () => {},
        pickedCount: 1,
        onClearPicked: () => {},
        onOpenAction: () => {},
        onOpenBatchImport: () => {},
        activeProduct: null,
        scanInputRef: { current: null },
        scanCode: '',
        onScanCodeChange: () => {},
        onScanLocate: () => {},
        searchQuery: '',
        onSearchQueryChange: () => {},
        includeQuarantined: false,
        onToggleQuarantined: () => {},
        viewOptions: [{ value: 'ALL', label: '全部台账' }],
        viewScope: 'ALL',
        onViewScopeChange: () => {},
        statusOptions: [{ value: 'ALL', label: '在库' }],
        statusScope: 'ALL',
        onStatusScopeChange: () => {},
        pendings: [],
        onRetryWrite: () => {},
        onDropWrite: () => {}
      })
    );
    expect(html).toContain('data-testid="role-readonly-banner"');
    expect(html).toContain('data-guard-capability="WAREHOUSE_WRITE"');
    expect(html).toContain('data-guard-allowed="false"');
  });

  it('ReconciliationQualityTab 按能力域分别守卫 QUALITY_WRITE（复检处置）与 PLAN_WRITE（冲销报工）', () => {
    const fakeRow = {
      reportId: 'RPT-1',
      taskId: 'TASK-1',
      taskName: '测试需求',
      materialModel: 'M1',
      batchNo: 'B1',
      report: {
        planId: 'P-1',
        status: 'CONFIRMED',
        actualCutLen: 1000,
        netUtilization: 85,
        pieceResults: [{ pieceId: 1, outcome: 'QUALIFIED' }]
      },
      dispositions: []
    };

    const inspectorHtml = renderToStaticMarkup(
      React.createElement(ReconciliationQualityTab, {
        auth: makeUser('INSPECTOR'),
        reports: [fakeRow as any],
        filteredReports: [fakeRow as any],
        reportTotal: 1,
        reportOffset: 0,
        reportPageSize: 50,
        reportHasMore: false,
        loading: false,
        busy: false,
        expandedReportId: null,
        onToggleExpand: () => {},
        onOpenQualityReview: () => {},
        onReplenishTask: () => {},
        onOpenReverseDraft: () => {},
        onOpenRevokeDraft: () => {},
        onPageChange: () => {},
        onClearSearch: () => {}
      })
    );
    expect(inspectorHtml).toContain('data-guard-allowed="true" data-guard-capability="QUALITY_WRITE"');
    expect(inspectorHtml).toContain('data-guard-allowed="false" data-guard-capability="PLAN_WRITE"');
  });
});
