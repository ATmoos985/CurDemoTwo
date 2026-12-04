import { describe, expect, it } from 'vitest';
import { buildNavCategories } from '../navCategories';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';
import { parseHashRoute } from '../../utils/routeUtils';

describe('buildNavCategories 左侧生产业务导航结构', () => {
  it('管理员与免登模式展示 4 组 13 项（含系统治理：用户权限管理与操作审计），普通角色保持 3 组 11 项', () => {
    const localCats = buildNavCategories({
      candidateCount: 0,
      clusterCount: 0,
      auth: LOCAL_FALLBACK_SESSION
    });
    expect(localCats).toHaveLength(4);
    expect(localCats.map((c) => c.label)).toEqual([
      '生产主流程',
      '库存与车间（可选）',
      '核算与试验（可选）',
      '系统治理'
    ]);
    expect(localCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(13);
    const gov = localCats.find((c) => c.id === 'governance');
    expect(gov?.items.map((i) => i.href)).toEqual(['#/users', '#/audit-logs']);
    expect(gov?.items[0].label).toBe('用户权限管理');

    // 订单与需求同时覆盖 demand-library / demands / clusters 激活态
    const demandItem = localCats[0].items[0];
    expect(demandItem.href).toBe('#/demand-library');
    expect(demandItem.isActive(parseHashRoute('#/demand-library'))).toBe(true);
    expect(demandItem.isActive(parseHashRoute('#/demands'))).toBe(true);
    expect(demandItem.isActive(parseHashRoute('#/clusters'))).toBe(true);
    expect(localCats[0].items[3].href).toBe('#/ai-hub');
    expect(localCats[0].items[3].isActive(parseHashRoute('#/ai-hub'))).toBe(true);

    const adminCats = buildNavCategories({
      candidateCount: 2,
      clusterCount: 3,
      auth: {
        enabled: true,
        authenticated: true,
        username: 'admin',
        displayName: '超级管理员',
        role: 'ADMIN',
        roles: ['ADMIN'],
        superAdmin: true
      }
    });
    expect(adminCats).toHaveLength(4);
    expect(adminCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(13);
    expect(adminCats.find((c) => c.id === 'governance')).toBeDefined();

    const plannerCats = buildNavCategories({
      candidateCount: 1,
      clusterCount: 1,
      auth: {
        enabled: true,
        authenticated: true,
        username: 'planner',
        displayName: '排产计划员',
        role: 'PLANNER',
        roles: ['PLANNER']
      }
    });
    expect(plannerCats).toHaveLength(3);
    expect(plannerCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(11);
    expect(plannerCats.find((c) => c.id === 'governance')).toBeUndefined();

    const demoCats = buildNavCategories({
      candidateCount: 9,
      clusterCount: 8,
      auth: {
        enabled: true,
        authenticated: true,
        username: 'demo',
        displayName: '演示专员',
        role: 'DEMO',
        roles: ['DEMO']
      }
    });
    expect(demoCats).toHaveLength(1);
    expect(demoCats[0].items).toHaveLength(1);
    expect(demoCats[0].items[0].href).toBe('#/showcase');
  });
});
