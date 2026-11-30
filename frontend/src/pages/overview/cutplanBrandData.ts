import type { ProcessMode } from './BrandMotionStages';

interface ProcessStudy {
  mode: ProcessMode;
  title: string;
  english: string;
  description: string;
}

export const processStudies: readonly ProcessStudy[] = [
  {
    mode: 'nest', title: '异形轮廓咬合', english: 'Contour nesting',
    description: '旋转裁片，让相邻的凹凸边缘互相嵌合，在同一张材料上排下更多零件。'
  },
  {
    mode: 'defect', title: '二维避疵排样', english: 'Defect avoidance',
    description: '先标出母材上的疵点与安全间隙，再安排裁片位置，把缺陷留在裁片之外。'
  },
  {
    mode: 'slit', title: '宽幅合卷分切', english: 'Coil slitting',
    description: '把多笔订单的目标条宽排进同一母卷，按刀位纵向分切，保留可用边料。'
  },
  {
    mode: 'guard', title: '手调碰撞防呆', english: 'Collision check',
    description: '手动移动裁片时，冲突边缘立即显现，便于在下刀前调整位置、留足刀缝。'
  },
  {
    mode: 'reuse', title: '余料跨单复用', english: 'Remnant reuse',
    description: '将已入库的料头与下一单的小件匹配，让剩下的材料再出一批成品。'
  },
  {
    mode: 'export', title: '排样与工单输出', english: 'Production output',
    description: '用虚拟标准料试排，或按在库实料排产。将确认的方案输出为 DXF、PLT、G-Code 或车间工单。'
  }
];
