// 演示数据与场景投影：复用正式计算契约和共享画布，不创建业务方案或库存。
import {basicExample, scenarioExample, garmentExample, boardExample, sheetMetalExample} from '../nesting/scenario-examples.js';
import {markerExample, MARKER_STYLES} from '../nesting/marker-demo.js';
import {DXF_GARMENT_STYLES, buildDxfStyleParts} from '../nesting/dxf-garment-samples.js';
import {INDUSTRIES} from '../domain/industry-profiles.js';
import {LINEAR_SCENARIOS} from '../domain/linear-scenarios.js';
import {createNestingScene, rectangle, polygon, shapeArea, sceneOrigin} from '../canvas/nesting-scene.js';
import {PIECE_PALETTE} from './roll-scene.js';
import {markerRequest} from './garment.js';

export const SHOWCASE_CASES = [
    {id: 'PERF_PINWHEEL_ORTHO', name: '风车非通切 · 100% 满排', group: '内核性能', kind: 'nesting',
        note: '1000×1000 mm 经典风车算例（4×600×400 + 1×200×200），非通切正交内核毫秒级排满 5/5（100.00%），突破直刀通切 76% 上限。'},
    {id: 'PERF_ORTHO_MIX200', name: '非通切 · 200 件毫秒高密混排', group: '内核性能', kind: 'nesting',
        note: '3000×1500 mm 整板 4 规格共 200 件矩形混排，自研正交内核几十毫秒即达 97.8%+ 高密整板占用率。'},
    {id: 'PERF_GUILLOTINE_2000', name: '直刀通切 · 2000 件超大卷避疵', group: '内核性能', kind: 'nesting',
        note: '2000×60000 mm 连续卷含 2 处织疵禁入区，10 规格共 2,000 件大规模直刀密排，5 秒预算冲至 99%+ 得率。'},
    {id: 'PERF_IRREGULAR_FREE36', name: '异形 CDE+Sparrow · 36 角度自由旋转', group: '内核性能', kind: 'nesting',
        note: '14 件斜三角与 L 形异形件开放 36 个 10° 旋转角（504 姿态），激活 CDE 碰撞代理与 Sparrow 连续精修免 NFP 爆炸完排。'},
    {id: 'PERF_IRREGULAR_200', name: '异形 CDE+Sparrow · 200 件满额密排', group: '内核性能', kind: 'nesting',
        note: '3000×4000 mm 含疵点板面排入 100 件 L 形 + 100 件三角形（异形单次上限 200 件），验证自研异形内核高密吞吐。'},
    {id: 'PERF_SLIT_JOINT_MOSP', name: '一维分切 · Viterbi 条序与 MOSP 联合压降', group: '内核性能', kind: 'slitting',
        note: '17 条工业卷材订单共 591 卷开启 Viterbi 刀内条序重排与 MOSP 开放栈最小化，秒级完成并实时压降换刀次数与峰值开放栈。'},
    ...INDUSTRIES.flatMap(industry => industry.scenarios.map(s => ({id: s.key, name: s.name, group: industry.name,
        note: ({board: '2440 mm 整板定长分条，精确保留板长。', GARMENT_SHIRT: 'M / L 两个尺码的批量前后片、袖片、领片与袋布，填充一个加工区。', GARMENT_PANTS: 'M / L 批量裤片、裤袋、腰头与门襟，同场搭配。', GUILLOTINE: '主片避开左侧疵点，上方长条与边角辅件共同套裁。', '3': '短料上混排主帘、长条、抱枕与绑带，充分利用余料。'})[s.key] || s.note,
        kind: industry.dimension === '一维' ? 'slitting' : 'nesting'}))),
    {id: 'CURTAIN_MULTI_ORDER_DENSE', name: '窗帘 · 8 户型多单百件避疵密排', group: '窗帘 · 家纺', kind: 'nesting',
        note: '2800×7600 mm 宽幅大卷含 2 处织疵禁入区，8 个户型订单共 96 件主帘/窗幔/抱枕/绑带同卷高密套裁。'},
    {id: 'GARMENT_DXF_1226_BULK', name: '服装 · 1226 卫衣 6 码大货 DXF 超密', group: '服装', kind: 'nesting',
        note: '真实 1226.dxf 纸样 110–160 全 6 码 9 件卫衣（36 片镜像曲线裁片）180° 对插高密紧排。'},
    {id: 'GARMENT_MULTI_ORDER_MIX', name: '服装 · 多订单跨款合床超密混排', group: '服装', kind: 'nesting',
        note: '订单 A 上衣 + 订单 B 短裤 + 订单 C 备用袋布/领条共 72 片跨款混排，大小件互补填满死角。'},
    {id: 'GARMENT_DEFECT_AVOID', name: '服装 · 异形衣片避疵排料', group: '服装', kind: 'nesting',
        note: '1600×3200 mm 面料含 2 处织疵禁入区（20 mm 避疵缓冲），M/L 异形上衣裁片自动绕疵密排。'},
    {id: 'GARMENT_GRAIN_LOCK', name: '服装 · 0° 严格顺毛锁向', group: '服装', kind: 'nesting',
        note: '1500×3000 mm 顺毛面料严格锁定 0° 经向（禁止 90° 与 180° 对插），与下一对照用例比较用布。'},
    {id: 'GARMENT_HALF_TURN', name: '服装 · 允许 180° 对插省料对照', group: '服装', kind: 'nesting',
        note: '同一批 M/L 异形衣片放开 180° 半转对插，直接对照宣传页工艺实验室的省料压缩效果。'},
    {id: 'GARMENT_OFFCUT_FILL', name: '服装 · 余布补排袋布与绑带', group: '服装', kind: 'nesting',
        note: '1200×900 mm 短幅余布（5 mm 片间安全距）混排袋布、绑带、贴袋与腰头贴片，复用边角料。'},
    {id: 'board-2m', name: '板条 2000 mm · 整米对照', group: '卷材 · 薄膜', kind: 'slitting', note: '同一组条宽改为明确的 2000 mm 示例，比较逐规格分切与搭切。'},
    ...MARKER_STYLES.map(s => ({id: 'marker-' + s.id, name: s.name + ' M / L 齐套唛架', group: '服装齐套',
        note: s.description + '；大批量 M/L 混码开启 180° 对插与死角小片补缝，逐轮压短用布长度。', kind: 'marker'})),
    {id: 'rotation-off', name: '旋转限制：未排入', group: '边界与异常', kind: 'nesting', note: '9 块超门幅板件（1300–1380mm）在 1200×2800 板材中禁止旋转，校验全量诚实阻断防呆。'},
    {id: 'rotation-on', name: '允许旋转：同尺寸对照', group: '边界与异常', kind: 'nesting', note: '同一批 9 块板件开启 90° 旋转后两行严丝并排铺满 97.1% 板面，对照上一用例。'},
    {id: 'gap', name: '异形裁片间距 10 mm', group: '边界与异常', kind: 'nesting', note: '27 片 M/L 上衣裁片保留真实轮廓并强制保持 10 mm 固定过刀安全间距。'}
];

const MARKER_BATCH_COUNTS = {
    GARMENT_SHIRT: {M: 4, L: 3},
    GARMENT_PANTS: {M: 3, L: 3},
    GARMENT_SKIRT: {M: 4, L: 3},
    GARMENT_TANK: {M: 4, L: 4},
    GARMENT_SHORTS: {M: 4, L: 3},
    GARMENT_APRON: {M: 4, L: 3},
    GARMENT_GORED_SKIRT: {M: 4, L: 3},
    GARMENT_GATHERED_SKIRT: {M: 4, L: 3}
};

export function showcaseRequest(id, profile = 'FAST') {
    const item = SHOWCASE_CASES.find(c => c.id === id);
    if (!item) throw new Error('演示用例不存在');
    const envelope = {schemaVersion: '2.0', clientRequestId: 'demo-' + id, problemType: 'NESTING_2D', allowFallback: true, requireComplete: false};
    if (item.kind === 'slitting') {
        const scenarioKey = id === 'board-2m' ? 'board' : id === 'PERF_SLIT_JOINT_MOSP' ? 'film-real-2' : id;
        const source = LINEAR_SCENARIOS[scenarioKey], p = source.input, scale = source.lengthUnit === 'm' ? 1000 : 1;
        const isPerfJoint = id === 'PERF_SLIT_JOINT_MOSP';
        return {...envelope, problemType: 'SLITTING_1D', allowFallback: false,
            problem: {schemaVersion: '1', unit: 'mm', motherWidthMm: p.motherWidth, leftTrimMm: p.leftTrim, rightTrimMm: p.rightTrim,
                minWidthMm: p.minWidth, maxWidthMm: p.maxWidth, widthStepMm: p.step, totalOverCap: p.totalOverCap,
                profile,
                timeLimitSeconds: isPerfJoint
                    ? (profile === 'QUALITY' ? 30 : 15)
                    : (profile === 'QUALITY' ? (p.orderItems.length >= 40 ? 180 : 60) : (p.orderItems.length >= 40 ? 25 : 15)),
                ...(isPerfJoint ? {knifeSequenceMode: 'JOINT_STRIP_MOSP'} : {}),
                orders: p.orderItems.map((o, i) => ({id: String(i + 1), widthMm: o.width, lengthMm: id === 'board-2m' ? 2000 : o.length * scale,
                    quantity: o.quantity, surfaceTreatment: o.surfaceTreatment}))}};
    }
    let problem;
    if (item.kind === 'marker') {
        const styleId = id.replace('marker-', '');
        const counts = MARKER_BATCH_COUNTS[styleId] || {M: 4, L: 3};
        const req = markerRequest(styleId, 1600, counts, envelope.clientRequestId, true, true);
        req.problem.timeLimitSeconds = 10;
        return req;
    }
    if (id === 'PERF_PINWHEEL_ORTHO') {
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 2,
            material: {id: 'DEMO-PERF-PINWHEEL', shape: rectangle(1000, 1000), continuesAfterRegion: false, exclusions: []},
            parts: [
                {id: 1, name: '风车翼板', shape: rectangle(600, 400), quantity: 4, allowRotation: true},
                {id: 2, name: '中心方芯', shape: rectangle(200, 200), quantity: 1, allowRotation: false}
            ],
            process: {
                mode: 'ORTHOGONAL', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'PERF_ORTHO_MIX200') {
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 2,
            material: {id: 'DEMO-PERF-ORTHO-200', shape: rectangle(3000, 1500), continuesAfterRegion: false, exclusions: []},
            parts: [
                {id: 1, name: '大规格面板', shape: rectangle(420, 270), quantity: 30, allowRotation: true},
                {id: 2, name: '中规格侧板', shape: rectangle(310, 190), quantity: 50, allowRotation: true},
                {id: 3, name: '小规格隔板', shape: rectangle(230, 140), quantity: 60, allowRotation: true},
                {id: 4, name: '补缝加强片', shape: rectangle(170, 110), quantity: 60, allowRotation: true}
            ],
            process: {
                mode: 'ORTHOGONAL', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'PERF_GUILLOTINE_2000') {
        const sizes = [[300,400],[250,500],[200,300],[350,450],[150,600],[400,400],[220,330],[180,240],[500,260],[320,280]];
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 5,
            material: {
                id: 'DEMO-PERF-GUIL-2000',
                shape: rectangle(2000, 60000),
                continuesAfterRegion: true,
                exclusions: [
                    {id: 1, x: 700, y: 12000, shape: rectangle(120, 80), clearance: 20},
                    {id: 2, x: 1500, y: 41000, shape: rectangle(60, 300), clearance: 20}
                ]
            },
            parts: sizes.map(([w, h], i) => ({
                id: i + 1, name: `批量规格 #${i + 1}`, shape: rectangle(w, h), quantity: 200, allowRotation: i % 2 === 0
            })),
            process: {
                mode: 'GUILLOTINE', feedMode: 'CONTINUOUS', startCorner: 'right-top',
                firstStageOrientation: 'horizontal', trimStart: 0,
                minReusableWidth: 100, minReusableHeight: 100, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'PERF_IRREGULAR_FREE36') {
        const angles36 = Array.from({length: 36}, (_, idx) => idx * 10);
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 4,
            material: {id: 'DEMO-PERF-FREE36', shape: rectangle(800, 420), continuesAfterRegion: false, exclusions: []},
            parts: [
                {
                    id: 1, name: '斜三角异形件',
                    shape: polygon([{x: 0, y: 0}, {x: 220, y: 0}, {x: 70, y: 130}]),
                    quantity: 8, allowRotation: true, rule: {allowedAnglesDeg: angles36}
                },
                {
                    id: 2, name: 'L 形折角件',
                    shape: polygon([{x: 0, y: 0}, {x: 180, y: 0}, {x: 180, y: 60}, {x: 60, y: 60}, {x: 60, y: 150}, {x: 0, y: 150}]),
                    quantity: 6, allowRotation: true, rule: {allowedAnglesDeg: angles36}
                }
            ],
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'PERF_IRREGULAR_200') {
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 6,
            material: {
                id: 'DEMO-PERF-CONTOUR-200',
                shape: rectangle(3000, 4000),
                continuesAfterRegion: false,
                exclusions: [{id: 1, x: 300, y: 300, shape: rectangle(120, 120), clearance: 0}]
            },
            parts: [
                {
                    id: 1, name: 'L 形异形裁片',
                    shape: polygon([{x: 0, y: 0}, {x: 500, y: 0}, {x: 500, y: 200}, {x: 200, y: 200}, {x: 200, y: 500}, {x: 0, y: 500}]),
                    quantity: 100, allowRotation: true
                },
                {
                    id: 2, name: '直角三角裁片',
                    shape: polygon([{x: 0, y: 0}, {x: 400, y: 0}, {x: 0, y: 400}]),
                    quantity: 100, allowRotation: true
                }
            ],
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'CURTAIN_MULTI_ORDER_DENSE') {
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 8,
            material: {
                id: 'DEMO-CURTAIN-MULTI-ORDER',
                shape: rectangle(2800, 7600),
                continuesAfterRegion: false,
                exclusions: [
                    {id: 1, x: 1920, y: 2100, shape: rectangle(180, 140), clearance: 20},
                    {id: 2, x: 640, y: 5200, shape: rectangle(160, 140), clearance: 20}
                ]
            },
            parts: [
                {id: 1, name: '订单A · 主卧落地主帘', shape: rectangle(1350, 2600), quantity: 2, allowRotation: false},
                {id: 2, name: '订单B · 客厅通高主帘', shape: rectangle(1400, 2650), quantity: 2, allowRotation: false},
                {id: 3, name: '订单C · 次卧标准窗帘', shape: rectangle(1150, 2100), quantity: 2, allowRotation: false},
                {id: 4, name: '订单D · 书房短帘主片', shape: rectangle(900, 1450), quantity: 4, allowRotation: false},
                {id: 5, name: '订单E · 飘窗组合帘片', shape: rectangle(720, 1180), quantity: 6, allowRotation: false},
                {id: 6, name: '订单F · 通幅造型窗幔', shape: rectangle(1360, 420), quantity: 8, allowRotation: false},
                {id: 7, name: '订单G · 配套沙发抱枕', shape: rectangle(440, 440), quantity: 18, allowRotation: false},
                {id: 8, name: '订单H · 立体绑带与挂钩条', shape: rectangle(140, 580), quantity: 28, allowRotation: false},
                {id: 9, name: '余隙补排 · 遮光修边小片', shape: rectangle(180, 320), quantity: 26, allowRotation: false}
            ],
            process: {
                mode: 'GUILLOTINE', feedMode: 'SHEET', startCorner: 'left-bottom',
                firstStageOrientation: 'horizontal', trimStart: 0,
                minReusableWidth: 200, minReusableHeight: 300, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'GARMENT_DXF_1226_BULK') {
        const parts = buildDxfStyleParts('DXF_1226', {
            sizeCounts: {'110': 1, '120': 2, '130': 2, '140': 2, '150': 1, '160': 1},
            fabricFilter: '面布',
            splitMirrorPairs: true
        }).map((p, idx) => ({
            id: idx + 1,
            name: p.name,
            quantity: p.quantity,
            allowRotation: false,
            allowHalfTurn: true,
            shape: p.shape
        }));
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 10,
            material: {id: 'DEMO-DXF-1226-BULK', shape: rectangle(1650, 4400), continuesAfterRegion: false, exclusions: []},
            parts,
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'GARMENT_MULTI_ORDER_MIX') {
        const orderA = markerExample(1650, 'GARMENT_SHIRT', {M: 2, L: 2}).parts;
        const orderB = markerExample(1650, 'GARMENT_SHORTS', {M: 2, L: 2}).parts;
        let nextId = 1;
        const combined = [
            ...orderA.map(p => ({...p, id: nextId++, name: `订单A·${p.name}`, allowHalfTurn: true})),
            ...orderB.map(p => ({...p, id: nextId++, name: `订单B·${p.name}`, allowHalfTurn: true}))
        ];
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 10,
            material: {id: 'DEMO-GARMENT-MULTI-ORDER', shape: rectangle(1650, 3800), continuesAfterRegion: false, exclusions: []},
            parts: combined,
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'GARMENT_DEFECT_AVOID') {
        const base = markerExample(1600, 'GARMENT_SHIRT', {M: 2, L: 1});
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 8,
            material: {
                id: 'DEMO-GARMENT-DEFECT-AVOID',
                shape: rectangle(1600, 3200),
                continuesAfterRegion: false,
                exclusions: [
                    {id: 1, x: 420, y: 520, shape: rectangle(150, 110), clearance: 20},
                    {id: 2, x: 980, y: 1680, shape: rectangle(140, 130), clearance: 20}
                ]
            },
            parts: base.parts.map(pt => ({...pt, allowHalfTurn: true})),
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'GARMENT_GRAIN_LOCK' || id === 'GARMENT_HALF_TURN') {
        const base = markerExample(1500, 'GARMENT_SHIRT', {M: 2, L: 1});
        const allowHalfTurn = id === 'GARMENT_HALF_TURN';
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 8,
            material: {id: `DEMO-${id}`, shape: rectangle(1500, 3000), continuesAfterRegion: false, exclusions: []},
            parts: base.parts.map(pt => ({...pt, allowRotation: false, allowHalfTurn})),
            process: {
                mode: 'CONTOUR', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'none', trimStart: 0,
                minReusableWidth: 0, minReusableHeight: 0, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 0
            }
        };
    } else if (id === 'GARMENT_OFFCUT_FILL') {
        problem = {
            schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 5,
            material: {id: 'DEMO-GARMENT-OFFCUT', shape: rectangle(1200, 900), continuesAfterRegion: false, exclusions: []},
            parts: [
                {id: 1, name: '袋布方片', shape: rectangle(160, 160), quantity: 8, allowRotation: true},
                {id: 2, name: '长系绑带', shape: rectangle(260, 45), quantity: 16, allowRotation: true},
                {id: 3, name: '前贴袋片', shape: rectangle(180, 190), quantity: 4, allowRotation: false},
                {id: 4, name: '腰头贴片', shape: rectangle(340, 80), quantity: 4, allowRotation: true},
                {id: 5, name: '门襟衬条', shape: rectangle(65, 240), quantity: 6, allowRotation: true}
            ],
            process: {
                mode: 'GUILLOTINE', feedMode: 'SHEET', startCorner: 'left-top',
                firstStageOrientation: 'horizontal', trimStart: 0,
                minReusableWidth: 150, minReusableHeight: 200, kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA', pieceGap: 5
            }
        };
    } else if (['CROSSCUT', 'GUILLOTINE', 'CONTOUR'].includes(id)) problem = basicExample(id);
    else if (id.startsWith('SHEET_METAL_')) problem = sheetMetalExample(id);
    else if (['GARMENT_SHIRT', 'GARMENT_PANTS', 'GARMENT_SKIRT'].includes(id)) {
        problem = markerExample(1500, id, {M: 2, L: 2});
        problem.material.shape = rectangle(1500, id === 'GARMENT_SHIRT' ? 2500 : id === 'GARMENT_PANTS' ? 3600 : 3800);
        problem.timeLimitSeconds = 8;
    } else if (id === 'GARMENT_FULL') {
        problem = markerExample(1500, 'GARMENT_SHIRT', {M: 3, L: 2});
        problem.material.id = 'DEMO-GARMENT_FULL';
        problem.material.shape = rectangle(1500, 3100);
        problem.timeLimitSeconds = 10;
    } else if (id.startsWith('GARMENT_')) problem = garmentExample(id);
    else if (id.startsWith('BOARD_')) problem = boardExample(id);
    else if (id.startsWith('rotation-')) {
        problem = basicExample('GUILLOTINE');
        problem.material = {id, shape: rectangle(1200, 2800), exclusions: [], continuesAfterRegion: false};
        const allowRot = id === 'rotation-on';
        problem.parts = [
            {id: 1, name: '超门幅主面板', shape: rectangle(1380, 300), quantity: 4, allowRotation: allowRot},
            {id: 2, name: '加宽侧柜门板', shape: rectangle(1360, 260), quantity: 3, allowRotation: allowRot},
            {id: 3, name: '横纹装饰层板', shape: rectangle(1300, 210), quantity: 2, allowRotation: allowRot}
        ];
    } else if (id === 'gap') {
        problem = markerExample(1500, 'GARMENT_SHIRT', {M: 2, L: 1});
        problem.material.id = 'DEMO-GAP-10MM';
        problem.material.shape = rectangle(1500, 2600);
        problem.process.pieceGap = 10;
        problem.timeLimitSeconds = 8;
    } else problem = scenarioExample(id);
    if (id === 'GUILLOTINE') {
        problem.process.startCorner = 'left-bottom';
        problem.parts = [
            {id:1, name:'避疵落地主帘', shape:rectangle(1500,2600), quantity:1, allowRotation:false},
            {id:2, name:'顶部通幅长条', shape:rectangle(2000,720), quantity:1, allowRotation:false},
            {id:3, name:'中幅标准短帘', shape:rectangle(750,1100), quantity:2, allowRotation:false},
            {id:4, name:'侧边遮光辅片', shape:rectangle(400,1000), quantity:2, allowRotation:false},
            {id:5, name:'同色抱枕方片', shape:rectangle(420,420), quantity:4, allowRotation:false},
            {id:6, name:'窄幅造型挂带', shape:rectangle(120,560), quantity:6, allowRotation:false},
            {id:7, name:'小件修边补条', shape:rectangle(140,320), quantity:8, allowRotation:false}
        ];
    }
    if (id === '3') {
        problem.parts = [
            {id:1, name:'次卧飘窗短帘主片', shape:rectangle(1200,980), quantity:1, allowRotation:false},
            {id:2, name:'通幅窗幔长条', shape:rectangle(2000,320), quantity:1, allowRotation:false},
            {id:3, name:'同款沙发抱枕套片', shape:rectangle(420,420), quantity:4, allowRotation:false},
            {id:4, name:'窗帘立体定型绑带', shape:rectangle(150,620), quantity:4, allowRotation:false},
            {id:5, name:'飘窗侧边装饰条', shape:rectangle(260,520), quantity:4, allowRotation:false},
            {id:6, name:'扣带固定小辅片', shape:rectangle(140,260), quantity:8, allowRotation:false}
        ];
    }
    return {...envelope, problem};
}

/** 将已校验的计算结果投影到新版画布，输出轮廓不二次旋转。 */
export function showcaseScene(request, result = null, patternIndex = 0, {occupiedLengthMm, gapFillPlacements = []} = {}) {
    const p = request.problem;
    let width, length, outline, home, pieces = [], cuts = [], remnants = [], defects = [];
    if (request.problemType === 'SLITTING_1D') {
        const pattern = result?.slitting?.patterns?.[patternIndex];
        width = p.motherWidthMm; length = Math.min(pattern?.lengthMm || p.orders[0].lengthMm, 5000);
        let x = p.leftTrimMm;
        const physicalStrips = Array.isArray(pattern?.stripOrderMm) && pattern.stripOrderMm.length > 0
            ? pattern.stripOrderMm.map(w => Number(w) || 0).filter(w => w > 0)
            : (pattern?.stations || []).flatMap(station =>
                Array.from({length: station.countPerRepetition}, () => station.widthMm));
        for (const stripW of physicalStrips) {
            pieces.push({id: pieces.length + 1, u: 0, v: x, du: length, dv: stripW,
                shape: rectangle(stripW, length), label: `${stripW} mm`, color: PIECE_PALETTE[pieces.length % PIECE_PALETTE.length]});
            x += stripW;
        }
    } else {
        // 唛架策略返回缩短后的加工区，按实际返回尺寸核对材料。
        const layout = result?.layout;
        const input = layout && request.strategy ? {...p, material: {...p.material, shape: layout.processingRegion}} : p;
        const ordered = layout?.placements || [];
        const preview = layout && result.meetsRequirement && gapFillPlacements?.length
            ? {...layout, placements: [...ordered, ...gapFillPlacements]} : layout;
        const sc = createNestingScene(input, preview);
        outline = sc.material.shape;
        // 服装页传入已验齐套的实耗长度。保留原始试排区校验，并避免截断任何已返回图元。
        if (result?.meetsRequirement && outline.type === 'RECTANGLE' && Number.isFinite(occupiedLengthMm)
            && occupiedLengthMm > 0 && occupiedLengthMm < outline.height && sc.placements.length
            && [...sc.placements, ...sc.leftovers, ...sc.exclusions].every(item => item.y + item.shape.height <= occupiedLengthMm)
            && sc.cuts.every(cut => Math.max(cut.startY, cut.endY) <= occupiedLengthMm)) {
            outline = rectangle(outline.width, occupiedLengthMm);
            sc.region.shape = outline;
        }
        const origin = sceneOrigin(sc);
        home = {u: origin.y, v: origin.x};
        width = outline.width; length = outline.height;
        pieces = sc.placements.map((v, i) => {
            const fill = i >= ordered.length;
            const name = v.name || String(v.demandId);
            const label = fill ? `补 · ${name}` : name;
            return {id: fill ? `gap-fill-${i - ordered.length + 1}` : v.id, demandId: v.demandId,
                u: v.y, v: v.x, du: v.shape.height, dv: v.shape.width, shape: v.shape,
                label, ...(fill ? {title: label} : {}),
                color: fill ? '#48b59e' : PIECE_PALETTE[(v.demandId ?? i) % PIECE_PALETTE.length]};
        });
        cuts = sc.cuts.map(c => ({u1: c.startY, v1: c.startX, u2: c.endY, v2: c.endX, type: c.kind, step: c.sequence}));
        remnants = sc.leftovers.map(v => ({id: v.id, x: v.x, y: v.y, w: v.shape.width, l: v.shape.height, shape: v.shape, hasDefect: v.hasDefect}));
        defects = sc.exclusions.map(v => ({id: v.id, u: v.y, v: v.x, du: v.shape.height, dv: v.shape.width, margin: v.clearance || 0, label: '禁入区'}));
    }
    return {roll: {id: '演示材料', width, total: length, used: 0, shape: outline},
        segments: [{id: 'demo', start: 0, len: length, bedLength: length, status: 'pending', label: '计算预览',
            home, pieces, cuts, remnants, pieceArea: pieces.reduce((n, v) => n + shapeArea(v.shape), 0), totalArea: width * length}],
        // 一维只投影默认拉布长度内的定长横切示意；原始请求、结果、面积指标保持真实卷长。
        defects, currentId: 'demo', window: {start: 0, len: length, readOnly: true}, lock: 0, fixed: true};
}

export const WORKFLOW_GUIDES = [
    ['连续搭切与报工', '新建二维任务，需求量覆盖多个工位；选料并计算首工位 → 下达执行单 → 开工 → 报工 → 新工位计算。', '每次报工后母卷已用长度推进，良品完成量增加；预览不扣库存。', 'tasks'],
    ['一维连续出车', '新建一维任务，录入同卷长订单 → 计算分切组合 → 连续出两车 → 逐车执行与报工。', '两车区间不重叠；已预约条数只扣一次，已用长度以实际报工为准。', 'tasks'],
    ['疵点与材料检验', '登记母卷 → 跑布验疵保存疵点 → 完成检验 → 任务中选该卷并排料。', '新方案避开已入档疵点；未检验合格的卷不能下达。', 'inspection'],
    ['料头回收与复用', '报工时勾选实际回收区域及库位 → 库存查看料头 → 同型号任务选择料头排料并报工。', '仅回收实切区；料头整块消耗，不再次扣来源母卷。', 'inventory'],
    ['复检与补产', '已有良品报工 → 选择一件复检 → 转废料或回收料头 → 返回任务查看剩余需求。', '良品履约扣回，补产需求增加；已经消耗的母卷不恢复。', 'quality'],
    ['库存与流水对账', '完成以上报工后，在生产分析中按任务、母卷或料头筛选流水并导出。', '原料耗用、良品、回收与废料分开展示；对账差异可追溯。', 'analysis']
];

// 仅预填表单；用户点击保存后才创建材料或任务。
export const WORKFLOW_TEMPLATES = [
    {id:'dxf-1226', name:'1226 卫衣大货版 DXF 搭切', width:1650, totalLength:20000, bedLength:3600, dxfStyle:'DXF_1226', sizeCounts:{M:2, L:2},
        demands:buildDxfStyleParts('DXF_1226', {sizeCounts:{M:2, L:2}, fabricFilter:'面布', splitMirrorPairs:true}).map(p => [p.name, p.shape.width, p.shape.height, p.quantity, p.shape])},
    {id:'dxf-20148d', name:'20148D 二套版 T恤 DXF 搭切', width:1600, totalLength:20000, bedLength:3200, dxfStyle:'DXF_20148D', sizeCounts:{M:2, L:2},
        demands:buildDxfStyleParts('DXF_20148D', {sizeCounts:{M:2, L:2}, fabricFilter:'面布', splitMirrorPairs:true}).map(p => [p.name, p.shape.width, p.shape.height, p.quantity, p.shape])},
    {id:'dxf-3129', name:'3129 连帽卫衣套装 DXF 搭切', width:1750, totalLength:25000, bedLength:4500, dxfStyle:'DXF_3129', sizeCounts:{M:1, L:1},
        demands:buildDxfStyleParts('DXF_3129', {sizeCounts:{M:1, L:1}, fabricFilter:'面布', splitMirrorPairs:true}).map(p => [p.name, p.shape.width, p.shape.height, p.quantity, p.shape])},
    {id:'continuous', name:'多工位窗帘搭切', width:2000, totalLength:24000, bedLength:3000, demands:[['主帘',1200,1600,8],['短帘',600,800,16],['抱枕',450,450,20]]},
    {id:'slitting', name:'一维连续出车', width:2000, totalLength:30000, bedLength:2050, demands:[['订单 A',600,2000,10],['订单 B',700,2000,5]]},
    {id:'quality', name:'回收复用与复检补产', width:1500, totalLength:12000, bedLength:2000, demands:[['主体裁片',900,1000,4],['配件',300,400,10]]}
];
export function workflowTemplate(id) {
    const t = WORKFLOW_TEMPLATES.find(t => t.id === id);
    if (!t) return null;
    const dxfMeta = t.dxfStyle && DXF_GARMENT_STYLES[t.dxfStyle];
    const materialModel = dxfMeta ? dxfMeta.materialModel : 'DEMO-' + id.toUpperCase();
    return {material:{rollModel:materialModel,width:t.width,length:t.totalLength/1000},
        task:{name:dxfMeta ? `DXF排料 · ${t.name}` : '演示 · '+t.name,materialModel,externalRef:dxfMeta ? `CAD纸样 ${dxfMeta.file}` : '新版业务演示模板',revision:0,
            demands:t.demands.map(([name,width,length,quantity,shape],i)=>({id:i+1,name,width,length,quantity,allowRotation:false,...(shape?{shape:structuredClone(shape)}:{})})),
            process:{bedLength:t.bedLength,trimStart:id==='slitting'?50:0,cutOrigin:'left-top',firstStageOrientation:'horizontal',allowRotation:false,allowLongitudinal:true,pieceGap:0},
            ...(id==='slitting'?{problemType:'SLITTING_1D',slitting:{leftTrim:10,rightTrim:10,minWidth:1800,maxWidth:1980,widthStep:10,totalOverCap:2}}:{})}};
}
