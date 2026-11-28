import { describe, expect, it } from 'vitest';
import { buildNavCategories } from '../navCategories';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';

describe('buildNavCategories 左侧生产业务导航结构', () => {
  it('无论管理员、免登模式或普通角色均保持 5 组 12 项导航（系统安全已收拢至设置中心）', () => {
    const localCats = buildNavCategories({
      candidateCount: 0,
      clusterCount: 0,
      auth: LOCAL_FALLBACK_SESSION
    });
    expect(localCats).toHaveLength(5);
    expect(localCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(12);
    expect(localCats.find((c) => c.id === 'security')).toBeUndefined();

    const adminCats = buildNavCategories({
      candidateCount: 2,
      clusterCount: 3,
      auth: {
        enabled: true,
        authenticated: true,
        username: 'admin',
        displayName: '系统管理员',
        role: 'ADMIN',
        roles: ['ADMIN']
      }
    });
    expect(adminCats).toHaveLength(5);
    expect(adminCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(12);
    expect(adminCats.find((c) => c.id === 'security')).toBeUndefined();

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
    expect(plannerCats).toHaveLength(5);
    expect(plannerCats.reduce((sum, c) => sum + c.items.length, 0)).toBe(12);
    expect(plannerCats.find((c) => c.id === 'security')).toBeUndefined();
  });
});
