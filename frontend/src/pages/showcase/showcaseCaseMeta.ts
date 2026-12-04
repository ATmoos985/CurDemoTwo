export type ShowcaseMainTab = 'lab' | 'benchmark' | 'scenario' | 'garment' | 'inspection';
export type CapabilityCategory =
  | 'all'
  | 'kernel-perf'
  | '2d-guillotine'
  | '2d-contour'
  | '2d-marker'
  | '1d-slitting'
  | 'boundary';
export type DetailSideTab = 'data' | 'about';
export type ThumbKind =
  | 'orthogonal'
  | 'perf-speed'
  | 'crosscut'
  | 'defect'
  | 'remnant'
  | 'guillotine'
  | 'window'
  | 'contour'
  | 'marker'
  | 'grain-lock'
  | 'grain-free'
  | 'slitting'
  | 'block'
  | 'rotate-ok'
  | 'gap';

export interface CaseMeta {
  capGroup: Exclude<CapabilityCategory, 'all'>;
  capLabel: string;
  featureTag: string;
  thumb: ThumbKind;
  algorithm: string;
  scenario: string;
  why: string;
  verifyRule: string;
  smoke?: boolean;
  expectUnplaced?: boolean;
  minUtilization?: number;
}

export const CASE_META: Record<string, CaseMeta> = {
  PERF_PINWHEEL_ORTHO: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: '非通切 100% 满排',
    thumb: 'orthogonal',
    algorithm: '2D 自研非通切正交内核（cutkernel-orthogonal · 冲突驱动精确回溯）',
    scenario: '1000×1000 mm 经典风车（Pinwheel）非通切基准：4 件 600×400 mm 翼板 + 1 件 200×200 mm 中心方芯',
    why: '通切直刀因必须贯通裁切，理论上限仅 4/5（76%）；自研非通切正交内核毫秒级排满 5/5（100.00%），净增 +24.00 pp。',
    verifyRule: '5/5 件 100% 齐套，面积利用率 ≥ 99.9%，零重叠且由 cutkernel-orthogonal 毫秒级完成。',
    smoke: true,
    minUtilization: 99.9
  },
  PERF_ORTHO_MIX200: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: '200件毫秒高密',
    thumb: 'perf-speed',
    algorithm: '2D 自研非通切正交内核（MaxRects 6规则×9排序 + LNS 极速精修）',
    scenario: '3000×1500 mm 整板 4 规格共 200 件矩形混排高密吞吐压测',
    why: '展示自研 C++20 正交内核面对 200 件高密混排需求时的极致响应速度，几十毫秒即可突破 97.8% 整板利用率。',
    verifyRule: '毫秒级返回可行非通切方案，整板面积占用率 ≥ 92%。',
    smoke: true,
    minUtilization: 92
  },
  PERF_GUILLOTINE_2000: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: '2000件超大卷',
    thumb: 'perf-speed',
    algorithm: '2D 自研直刀通切内核（cutkernel-guillotine · 多线程并行树搜索）',
    scenario: '2000×60000 mm 连续卷含 2 处织疵禁入区，10 种规格各 200 件共 2,000 件大规模压测',
    why: '模拟大批量连续卷排产吞吐上限，在 3 秒限时与双疵点避让约束下检验自研 C++20 直刀内核的极限密排与稳定性。',
    verifyRule: '双疵点零干涉，千件级密排且加工区占用率 ≥ 95%。',
    minUtilization: 95
  },
  PERF_IRREGULAR_FREE36: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: '36角免NFP爆炸',
    thumb: 'contour',
    algorithm: '2D 自研异形内核（jagua-rs CDE 碰撞代理 + Sparrow 探索压缩双阶段）',
    scenario: '800×420 mm 板面排入 14 件斜三角与 L 形件，每件开放 36 个 10° 旋转角（504 离散姿态）',
    why: '传统 NFP 遇到 36 角度自由旋转易发生 O(|T|²|O|²) 组合爆炸；CDE 内接圆代理 + Sparrow 连续精修自动切换密集角度模式，秒级全量齐套。',
    verifyRule: '14/14 件 100% 齐套无重叠，3 秒预算内由 cutkernel-irregular 精确完排。',
    smoke: true,
    minUtilization: 55
  },
  PERF_IRREGULAR_200: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: '200件异形上限',
    thumb: 'contour',
    algorithm: '2D 自研异形内核（cutkernel-irregular · CDE + Sparrow 大规模高密搜索）',
    scenario: '3000×4000 mm 含疵点板面排入 100 件 L 形 + 100 件直角三角形（单次异形上限 200 件）',
    why: '检验异形内核在 200 件满额需求与凹角嵌合压测下的吞吐极限与高密度收敛能力。',
    verifyRule: '零重叠、零压疵，加工区面积占用率 ≥ 90%。',
    minUtilization: 90
  },
  PERF_SLIT_JOINT_MOSP: {
    capGroup: 'kernel-perf',
    capLabel: '内核性能基准',
    featureTag: 'Viterbi+MOSP',
    thumb: 'slitting',
    algorithm: '1D 列生成搭切 + Viterbi 精确 DP 条序重排 + MOSP 开放栈联合优化',
    scenario: '4600 mm 宽幅母卷 50 条工业卷材订单共 3,111 卷，同时优化母卷得率、换刀次数与同订单堆叠跨度',
    why: '在保持 100% 齐套与高母卷得率前提下，通过刀型内从左到右条序重排对齐共享刀位并聚合相同订单，同步大幅压降换刀次数与峰值开放栈。',
    verifyRule: '50 单 3,111 卷 100% COMPLETE 齐套，输出 knifeSequenceSummary 换刀与开放栈压降统计。'
  },
  CROSSCUT: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '通幅直切',
    thumb: 'crosscut',
    algorithm: '2D 一阶段通幅横切（Crosscut Guillotine）',
    scenario: '窗帘定高/定宽整幅横切、家纺床品通幅直切',
    why: '当裁片宽度等于母卷门幅时，验证引擎生成零纵向废料的极简通幅一刀切路径。',
    verifyRule: '全部裁片 100% 排入，仅含通幅横切刀路，无碎片余料。',
    smoke: true
  },
  GUILLOTINE: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '疵点避让',
    thumb: 'defect',
    algorithm: '2D 多级断头台套裁 + 疵点禁入区避让',
    scenario: '验布后含局部瑕疵的窗帘母卷主帘与辅件混合套裁',
    why: '左下方存在疵点禁入区时，主帘大件自动右移避疵，并利用上方通幅区与侧边余条套裁长条、辅片与挂带。',
    verifyRule: '4 类 8 件可排区域高密填充、0 疵点干涉、通幅长条位于主帘上方、占用率 ≥ 80%。',
    smoke: true,
    minUtilization: 80
  },
  '3': {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '余料混排',
    thumb: 'remnant',
    algorithm: '2D 余料短段多规格混排（Remnant Packing）',
    scenario: '车间裁床 1.6m 短料头回收后再利用，混排主帘、抱枕与绑带',
    why: '在受限长度的短料头上通过主件+多规格小辅件填空，降低短料头报废率。',
    verifyRule: '多规格裁片紧密填充短料段，加工区占用率 ≥ 80%。',
    smoke: true,
    minUtilization: 80
  },
  '4': {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '贯通刀序',
    thumb: 'guillotine',
    algorithm: '2D 多级条带断头台精确刀序生成',
    scenario: '多窗户不同尺寸窗帘、侧帘与抱枕同卷合单套裁',
    why: '验证多规格矩形合单时的条带划分与可执行的贯通切刀序列（刀序 1→N）。',
    verifyRule: '生成合法的贯通断头台刀路序列，打开「刀序」可复核切刀路径。'
  },
  '6': {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '单床窗口',
    thumb: 'window',
    algorithm: '2D 固定裁床台面单工位窗口截断求解',
    scenario: '长母卷在固定长度裁床上的单工位拉布排料',
    why: '验证超大订单超过单次拉布台面长度时，算法在单个工位窗口内的局部截断填充行为。',
    verifyRule: '仅在当前台面窗口内排入可容纳裁片，超出部分记为待后续工位排产。'
  },
  CURTAIN_MULTI_ORDER_DENSE: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '8单96件避疵密排',
    thumb: 'defect',
    algorithm: '2D 自研直刀内核 · 多订单百件级避疵高密套裁',
    scenario: '2800×7600 mm 宽幅窗帘母卷（含 2 处织疵禁入区）8 个户型订单共 96 件联合套裁',
    why: '汇集 8 户不同规格主帘、短帘、窗幔、抱枕与绑带，在绕开两处织疵的前提下以大小件互补实现高利用率密排。',
    verifyRule: '双疵点零干涉、高密排入多订单裁片且加工区占用率 ≥ 82%。',
    smoke: true,
    minUtilization: 82
  },
  GARMENT_DXF_1226_BULK: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '6码DXF大货超密',
    thumb: 'contour',
    algorithm: '2D 自研异形内核 · 真实 AAMA/ASTM DXF 6 码全段超密排料',
    scenario: '1226.dxf 真实卫衣纸样 110–160 码共 9 件（36 片镜像曲线裁片）180° 对插密排',
    why: '直接基于真实 CAD 纸样曲线轮廓与左右对称镜像件，在 1650 mm 门幅下验证大货多码段紧致咬合利用率。',
    verifyRule: '真实曲线裁片无重叠紧致咬合，加工区占用率 ≥ 75%。',
    smoke: true,
    minUtilization: 75
  },
  GARMENT_MULTI_ORDER_MIX: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '多单跨款超密混排',
    thumb: 'contour',
    algorithm: '2D 自研异形内核 · 多订单跨款合床高密混排',
    scenario: '订单 A（M/L 上衣）与订单 B（M/L 短裤及腰头/贴袋）共 70+ 片跨款联合排样',
    why: '将不同款式订单合床联合排样，利用裤片、腰头与袋布自动填塞衣身与袖笼空档，显著压低整体布耗。',
    verifyRule: '多订单跨款裁片高密混排且加工区占用率 ≥ 76%。',
    smoke: true,
    minUtilization: 76
  },
  GARMENT_DEFECT_AVOID: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '异形避疵',
    thumb: 'defect',
    algorithm: '2D 自研异形内核 · 织疵外扩 20mm 禁入区自动避让',
    scenario: '1600×3200 mm 服装精纺面料含 2 处织疵禁入区（20 mm 避疵缓冲）的 M/L 上衣异形避疵排料',
    why: '与宣传页「工艺检查 · 疵点避让」保持一致，展示非矩形衣片在存在织疵与安全外扩时自动绕让，零干涉完排。',
    verifyRule: '全部衣片绕开两处 20mm 外扩织疵禁入区，无任何裁片压疵。',
    smoke: true
  },
  GARMENT_GRAIN_LOCK: {
    capGroup: 'boundary',
    capLabel: '边界对照',
    featureTag: '0° 顺毛锁向',
    thumb: 'grain-lock',
    algorithm: '2D 经向硬约束 · 严格 0° 顺毛方向锁定',
    scenario: '1500×3000 mm 顺毛/倒顺毛面料严格锁定 0° 经向的上衣裁片排料',
    why: '与「允许 180° 对插省料对照」成对对照，对应宣传页「经向锁定 · 锁定 0°」，确保所有衣片保持同一顺毛朝向。',
    verifyRule: '所有衣片旋转角均为 0°，严格保持同一经向方向。'
  },
  GARMENT_HALF_TURN: {
    capGroup: 'boundary',
    capLabel: '边界对照',
    featureTag: '180° 对插省料',
    thumb: 'rotate-ok',
    algorithm: '2D 经向约束放宽 · 允许 180° 对插互补嵌套',
    scenario: '同批 M/L 上衣裁片放开 180° 半转对插的省料对照排料',
    why: '与「0° 严格顺毛锁向」使用同一批需求，对应宣传页「经向锁定 · 允许 180°」，展示平纹无倒顺毛面料的对插省料空间。',
    verifyRule: '衣片保持经向平行（0° 或 180°），通过袖笼/领口对插缩短占用长度。'
  },
  GARMENT_OFFCUT_FILL: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '余布补排',
    thumb: 'remnant',
    algorithm: '2D 短幅余布多规格小件套裁（含 5mm 安全间距）',
    scenario: '1200×900 mm 服装短幅余布混排袋布（160×160）、长系绑带（260×45）、贴袋与腰头贴片',
    why: '对应宣传页「余料试排 · 袋布/绑带」，展示主件裁剪后对剩余边角余布的高密小件回收利用。',
    verifyRule: '多规格袋布与绑带在 5mm 安全间距下高密填满余布，零干涉排入。'
  },
  CONTOUR: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '凹角嵌合',
    thumb: 'contour',
    algorithm: '2D 真实多边形包络与凹角互补嵌套',
    scenario: '服装/箱包 L 形、斜边与非矩形异形样板排料',
    why: '对比外接矩形排料，验证非矩形折线轮廓的凹角嵌合借位能力。',
    verifyRule: 'L 形与斜边异形片在同一个加工区内无重叠紧凑嵌合。',
    smoke: true
  },
  GARMENT_SHIRT: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '大小件填空',
    thumb: 'contour',
    algorithm: '2D 服装多部位异形样板定长台面高密填充',
    scenario: '衬衫/上衣 M、L 两码批量前后片、袖片、领片与袋布混排',
    why: '验证固定 1500×2400 mm 台面下，大面积衣身片与零碎领/袋小裁片的混合填空能力。',
    verifyRule: '排入裁片数 ≥ 20 片，加工区占用率 ≥ 80%。',
    smoke: true,
    minUtilization: 80
  },
  GARMENT_PANTS: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '斜边互补',
    thumb: 'contour',
    algorithm: '2D 细长梯形裤片与零散辅片互补密排',
    scenario: '长裤 M、L 两码前后裤片、腰头、裤袋与门襟同场套裁',
    why: '裤片呈上宽下窄斜边轮廓，检验算法将腰头、袋布塞入裤腿斜边三角空隙的能力。',
    verifyRule: '排入裁片数 ≥ 20 片，加工区占用率 ≥ 70%。',
    minUtilization: 70
  },
  GARMENT_SKIRT: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '扇形交错',
    thumb: 'contour',
    algorithm: '2D 扇形/梯形裙片斜边正反互补排料',
    scenario: '半裙前后裙片与腰头样板排料',
    why: '验证宽下摆裙片在受限门幅内的交错排布与腰头窄条穿插效果。',
    verifyRule: '裙片与腰头在加工区内完整排入且轮廓零重叠。'
  },
  GARMENT_FULL: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '限时密排',
    thumb: 'contour',
    algorithm: '2D 10 秒限时多启发式搜索密排',
    scenario: '高密度衣身与袖片大批量紧凑合排',
    why: '验证在 10 秒求解预算内，引擎对多件异形衣身与袖片的持续邻域搜索压紧能力。',
    verifyRule: '在限时内完成多轮搜索并返回高密度无重叠排料方案。'
  },
  BOARD_GRAIN: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '0° 锁木纹',
    thumb: 'grain-lock',
    algorithm: '2D 板材定长开料 · 纹理方向硬约束（0° 锁定）',
    scenario: '胡桃木/橡木等带天然木纹方向的家具板材开料',
    why: '与「素色板·允许旋转」构成成对对照：木纹件禁止 90° 旋转，严格保持纹理方向一致。',
    verifyRule: '所有锁纹板件旋转角均为 0°，严格遵守木纹纹理方向约束。',
    smoke: true
  },
  BOARD_PLAIN: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '90° 自由旋转',
    thumb: 'grain-free',
    algorithm: '2D 板材定长开料 · 允许 90° 旋转优化',
    scenario: '密度板、素色颗粒板等无纹理方向要求的家具板材开料',
    why: '与「木纹板·禁止旋转」使用相同 9 类 16 块订单，放开 90° 旋转以提升排入率与利用率。',
    verifyRule: '同输入下利用 90° 旋转排入更多板件或获得更高板材利用率。'
  },
  SHEET_METAL_LASER: {
    capGroup: '2d-contour',
    capLabel: '异形与密排',
    featureTag: '激光引入线·内孔',
    thumb: 'contour',
    algorithm: '2D 激光钣金异形带孔套料 · 引入线与热分散约束',
    scenario: '1500×2400 冷轧板四边留边 5mm，含局部禁入区与 28 件带孔法兰/L形座/梯形肋板',
    why: '综合展示激光引入线 3mm 避障校验、40mm 热影响区分散与多内孔异形几何高密嵌套能力。',
    verifyRule: '所有带孔与异形构件无干涉排入，满足四边留边及激光穿孔安全要求。',
    smoke: true
  },
  SHEET_METAL_COEDGE: {
    capGroup: '2d-guillotine',
    capLabel: '二维套裁与避疵',
    featureTag: '钣金共边直切',
    thumb: 'guillotine',
    algorithm: '2D 钣金机箱构件共边直刀高密套裁',
    scenario: '1500×3000 不锈钢板四边安全留边 5mm，32 件机箱面板、侧板与安装条共边下料',
    why: '通过高共边激励与贯通刀序优化减少激光穿孔与空走刀次数，提升整板综合利用率。',
    verifyRule: '全部 32 件机箱板件紧凑排入，满足四边 5mm 夹持安全留边。'
  },
  film: {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '列生成合卷',
    thumb: 'slitting',
    algorithm: '1D 多规格合卷分切优化',
    scenario: '6000m 光学膜母卷多规格条宽同卷长订单合卷分切',
    why: '对比传统「逐规格独立分切」，通过不同条宽组合搭切大幅减少开卷车数与边丝损耗。',
    verifyRule: '订单 100% 齐套（COMPLETE），搭切车数显著低于逐规格独立分切基线。',
    smoke: true
  },
  'film-real-1': {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '50单·3111卷',
    thumb: 'slitting',
    algorithm: '1D 大规模宽幅卷材订单列生成 + 整数规划搭切',
    scenario: '工业卷材真实示例 1（4600mm 母卷、1350m 定长、不电晕/不涂布），50 条订单共 3,111 卷合卷分切',
    why: '面向真实大批量卷材订单（730–1480mm 多档幅宽），在 4200–4400mm 组合宽度区间内自动压榨母卷利用率至 95%+ 并压低超产。',
    verifyRule: '50 条订单 3,111 卷 100% COMPLETE 齐套，零缺口，母卷得率 ≥ 94%。'
  },
  'film-real-2': {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '17单·591卷',
    thumb: 'slitting',
    algorithm: '1D 中批量宽幅卷材订单列生成 + 整数规划搭切',
    scenario: '工业卷材真实示例 2（4600mm 母卷、1350m 定长、不电晕/不涂布），17 条订单共 591 卷合卷分切',
    why: '验证中批量卷材订单（860–1480mm 宽幅）在 2 秒内快速收敛至 95% 母卷得率且零超产。',
    verifyRule: '17 条订单 591 卷 100% COMPLETE 齐套，母卷得率 ≥ 94%。'
  },
  'film-real-3': {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '85单·2501卷',
    thumb: 'slitting',
    algorithm: '1D 高维度多规格卷材订单列生成 + 整数规划搭切',
    scenario: '工业卷材真实示例 3（4600mm 母卷、1350m 定长），85 条多规格订单共 2,501 卷高密组合优化',
    why: '模拟真实生产计划中 85 条订单、27 种不同幅宽（740–1480mm）同材质同卷长合单排刀，检验大规模一维求解器稳定性与收敛质量。',
    verifyRule: '85 条订单 2,501 卷 100% COMPLETE 齐套，超产严格受控，母卷得率 ≥ 94%。'
  },
  curtain: {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '快/精双档对比',
    thumb: 'slitting',
    algorithm: '1D 快速启发式搭切 vs 精细分支定界优化对比',
    scenario: '卷帘面料多订单条宽组合开条与超产控制',
    why: '验证一维求解器「快速搭切」与「精细优化」双档位，并与独立分切基线同表对比车数与超产。',
    verifyRule: '支持切换快速搭切与精细优化，自动生成三种方法对比表。'
  },
  board: {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '2440mm 定长',
    thumb: 'slitting',
    algorithm: '1D 2440mm 标准整板定长开条组合优化',
    scenario: '2440mm 标准建材板材按不同宽度批量开条',
    why: '验证一维分切模型在定长板材开条场景下的精确长度保持（2440 mm）与刀位宽度组合优化。',
    verifyRule: '全部开条需求 COMPLETE 齐套，单车段长精确保留 2,440 mm。'
  },
  'board-2m': {
    capGroup: '1d-slitting',
    capLabel: '一维分切搭切',
    featureTag: '2000mm 整米',
    thumb: 'slitting',
    algorithm: '1D 2000mm 整米对照分切模型',
    scenario: '与 2440mm 板条相同条宽组合、改为 2000mm 整米定长的对照场景',
    why: '将卷长改为 2000 mm 整米，方便直观心算核对面积占比、切边损耗与超产面积口径。',
    verifyRule: '条宽组合与 2440mm 算例一致，段长按 2,000 mm 精确计量。'
  },
  'marker-GARMENT_SHIRT': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: 'M/L 齐套缩短',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（Marker Length Compaction）',
    scenario: '上衣 M/L 混码整套衣片（前片、后片、袖片、领片）齐套唛架',
    why: '保证整件衣服所有部位一片不少，并通过多轮二分缩短试排找到最短齐套唛架长度。',
    verifyRule: 'M/L 所有部位 100% 齐套，输出每轮试排长度与最终实际唛架长度。',
    smoke: true
  },
  'marker-GARMENT_PANTS': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: 'M/L 齐套缩短',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（长裤全部位）',
    scenario: '长裤 M/L 混码（前后裤片、裤袋、腰头、门襟）齐套唛架',
    why: '验证细长裤片在保证 M/L 每套裤子全部位齐套前提下的最短唛架用布压缩能力。',
    verifyRule: '全部裤片与辅片齐套排入，输出多轮试排缩短轨迹与净用布长度。'
  },
  'marker-GARMENT_SKIRT': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: 'M/L 齐套缩短',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（半裙）',
    scenario: '半裙 M/L 混码裙片与腰头齐套排料',
    why: '验证中小件服装款式的快速齐套收敛速度与尾料剔除计账口径。',
    verifyRule: '裙片与腰头 100% 齐套，未使用尾料不计入实际唛架用布。'
  },
  'marker-GARMENT_TANK': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: '包边穿插齐套',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（背心）',
    scenario: '背心 M/L 混码前后身片、领口与袖窿包边条齐套排料',
    why: '验证含细长包边条的针织背心款式在齐套约束下的边角穿插与总长缩短。',
    verifyRule: '主身片与全部包边条齐套排入，输出最短齐套唛架长度。'
  },
  'marker-GARMENT_SHORTS': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: 'M/L 齐套缩短',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（短裤）',
    scenario: '短裤 M/L 混码前后裤片、松紧腰头与袋布齐套排料',
    why: '检验短裤多部位中等尺寸样板在 1500mm 门幅下的齐套紧凑度。',
    verifyRule: 'M/L 短裤全部衣片齐套排入，记录试排缩短过程。'
  },
  'marker-GARMENT_APRON': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: '长系带嵌合',
    thumb: 'marker',
    algorithm: '2D 混码齐套二分缩短试排（围裙）',
    scenario: '工装围裙 M/L 混码主体片、前袋与长系带齐套排料',
    why: '检验算法将极细长系带嵌入大块围裙主体侧边余隙以缩短总用布的能力。',
    verifyRule: '围裙主体、口袋与全部系带 100% 齐套排入。'
  },
  'marker-GARMENT_GORED_SKIRT': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: '多片斜裙齐套',
    thumb: 'marker',
    algorithm: '2D 多片梯形裙幅正反互补齐套缩短',
    scenario: '六片裙 M/L 混码（每件 6 片梯形裙幅 + 腰头）齐套唛架',
    why: '验证大量同形斜边梯形裙幅在齐套约束下的密集互补排布效果。',
    verifyRule: 'M/L 共 12 片裙幅及腰头全部齐套排入。'
  },
  'marker-GARMENT_GATHERED_SKIRT': {
    capGroup: '2d-marker',
    capLabel: '服装齐套缩短',
    featureTag: '宽幅直裁齐套',
    thumb: 'marker',
    algorithm: '2D 宽幅直裁裙幅与配件齐套缩短',
    scenario: '直裁抽褶裙 M/L 混码宽幅裙片与腰头齐套唛架',
    why: '验证接近门幅宽度的直裁大裙片与腰头辅件的齐套组合与长度压缩。',
    verifyRule: '全部裙幅与腰头齐套排入，无遗漏部位。'
  },
  'rotation-off': {
    capGroup: 'boundary',
    capLabel: '边界对照',
    featureTag: '越界防呆阻断',
    thumb: 'block',
    algorithm: '几何可行性前置校验 · 0° 旋转禁令阻断',
    scenario: '1200×2800 mm 材料排入 9 块 1300–1380 mm 超幅宽板件（禁止旋转）',
    why: '全部裁片宽均超过材料幅宽 1200 mm 且禁止旋转时，引擎绝不越界强排，诚实返回 0 排入与完整阻断原因。',
    verifyRule: '预期排入 0 件、缺口 9 件，并明确返回尺寸超限/禁止旋转原因（正向防呆阻断）。',
    smoke: true,
    expectUnplaced: true
  },
  'rotation-on': {
    capGroup: 'boundary',
    capLabel: '边界对照',
    featureTag: '90° 解锁铺满',
    thumb: 'rotate-ok',
    algorithm: '几何可行性对照 · 开启 90° 旋转解锁全量铺满',
    scenario: '1200×2800 mm 材料排入同一批 9 块超幅宽板件（允许 90° 旋转）',
    why: '与「旋转限制：未排入」成对对照：仅开启 90° 旋转开关，9 块超宽长板全部转正并排铺满 97.1% 板面。',
    verifyRule: '预期排入 9 件，需求 100% 齐套且利用率 ≥ 90%。',
    smoke: true,
    minUtilization: 90
  },
  gap: {
    capGroup: 'boundary',
    capLabel: '边界对照',
    featureTag: '10mm 刀缝间距',
    thumb: 'gap',
    algorithm: '2D 异形轮廓 10mm 固定刀缝安全间距膨胀校验',
    scenario: '27 片 M/L 上衣裁片预留 10mm 过刀安全间距的异形排料',
    why: '检验工艺参数 pieceGap = 10 mm 在大批量异形轮廓上的真实生效情况，保证任意两片净距 ≥ 10 mm。',
    verifyRule: '27 片全部生成带 10 mm 固定刀缝间隔的异形排料方案，无任何裁片间距小于 10 mm。'
  }
};

export const SCENARIO_DOMAINS = [
  {
    id: '内核性能',
    title: '内核性能 · 极速与高密基准',
    tags: ['cutkernel-orthogonal', '2000 件压测', 'CDE+Sparrow 36角', 'Viterbi+MOSP'],
    groups: ['内核性能']
  },
  {
    id: '窗帘 · 家纺',
    title: '窗帘 · 家纺定制',
    tags: ['幅宽 2000mm', '验布避疵套裁', '短料头混排复用'],
    groups: ['窗帘 · 家纺']
  },
  {
    id: '服装 · 异形与齐套',
    title: '服装 · 异形与齐套唛架',
    tags: ['折线异形轮廓', 'M/L 混码齐套', '二分缩短用布'],
    groups: ['服装', '服装齐套']
  },
  {
    id: '板材',
    title: '板材 · 纹理方向开料',
    tags: ['0° 锁木纹方向', '90° 旋转同单对照', '贯通直刀开料'],
    groups: ['板材']
  },
  {
    id: '卷材 · 薄膜',
    title: '卷材 · 薄膜与板条分切',
    tags: ['1D 合卷搭切', '独立分切基线对比', '快/精双档求解'],
    groups: ['卷材 · 薄膜']
  },
  {
    id: '钣金 · 激光下料',
    title: '钣金 · 激光下料',
    tags: ['3mm 激光引入线', '40mm 热分散', '带内孔与共边'],
    groups: ['钣金 · 激光下料']
  },
  {
    id: '边界与异常',
    title: '边界与工艺规则对照',
    tags: ['尺寸越界防呆阻断', '90° 旋转解锁', '10mm 固定刀缝间距'],
    groups: ['边界与异常']
  }
];

export const CAP_GROUPS: Exclude<CapabilityCategory, 'all'>[] = [
  'kernel-perf',
  '2d-guillotine',
  '2d-contour',
  '2d-marker',
  '1d-slitting',
  'boundary'
];

export const CAP_GROUP_TITLES: Record<Exclude<CapabilityCategory, 'all'>, [string, string]> = {
  'kernel-perf': ['内核性能基准', '非通切 100% 满排 · 200 件毫秒混排 · 2000 件大卷 · 36 角 CDE+Sparrow · Viterbi+MOSP'],
  '2d-guillotine': ['二维套裁与避疵', '通幅直切 · 疵点禁入区避让 · 短料头复用 · 贯通刀序'],
  '2d-contour': ['异形轮廓与密排', '多边形折线包络 · 凹角嵌合 · 服装大小片填空'],
  '2d-marker': ['服装混码齐套缩短', 'M/L 混码全部位 100% 齐套 · 多轮二分缩短唛架长度'],
  '1d-slitting': ['一维分切与搭切', '列生成合卷搭切 · 独立分切基线对比 · 快/精双档'],
  boundary: ['边界与规则对照', '尺寸越界防呆阻断 · 90° 旋转解锁 · 10mm 刀缝间距']
};

export function getCaseMeta(c: any): CaseMeta {
  if (CASE_META[c.id]) return CASE_META[c.id];
  const capGroup: Exclude<CapabilityCategory, 'all'> =
    c.group === '内核性能'
      ? 'kernel-perf'
      : c.kind === 'slitting'
      ? '1d-slitting'
      : c.kind === 'marker'
      ? '2d-marker'
      : c.group === '边界与异常'
      ? 'boundary'
      : c.group === '服装'
      ? '2d-contour'
      : '2d-guillotine';
  return {
    capGroup,
    capLabel:
      capGroup === 'kernel-perf'
        ? '内核性能基准'
        : capGroup === '1d-slitting'
        ? '一维分切搭切'
        : capGroup === '2d-marker'
        ? '服装齐套缩短'
        : capGroup === 'boundary'
        ? '边界对照'
        : capGroup === '2d-contour'
        ? '异形与密排'
        : '二维套裁与避疵',
    featureTag: c.kind === 'slitting' ? '合卷分切' : c.kind === 'marker' ? '齐套缩短' : '二维套裁',
    thumb: c.kind === 'slitting' ? 'slitting' : c.kind === 'marker' ? 'marker' : 'guillotine',
    algorithm: c.kind === 'slitting' ? '1D 列生成分切优化' : '2D 排料优化',
    scenario: `${c.group} · ${c.name}`,
    why: c.note,
    verifyRule: '完成求解并返回合法排料方案与指标。'
  };
}
