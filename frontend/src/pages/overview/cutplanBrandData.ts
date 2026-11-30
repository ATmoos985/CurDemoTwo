import type { ProcessMode } from './BrandMotionStages';

export const processStudies: ReadonlyArray<{
  mode: ProcessMode; title: string; english: string; description: string;
}> = [
  { mode: 'nest', title: '衣身与袖片套排', english: 'Marker making',
    description: '前后身片占去大块布面，袖山靠近身片弧线，袋布和袖口再补入空位。' },
  { mode: 'grain', title: '按纱向摆片', english: 'Grain alignment',
    description: '纸样上的箭头标出经向。单向面料要沿许可方向摆片，每次转动都要再核对布边。' },
  { mode: 'defect', title: '避开布面疵点', english: 'Defect allowance',
    description: '先标出布疵和安全区，再移动小片，保住裁片需要的净布面。' },
  { mode: 'guard', title: '手调裁片间距', english: 'Piece clearance',
    description: '微调袖片时观察与衣身的间隙。虚线标出拖动冲突的位置，便于裁前修正。' },
  { mode: 'reuse', title: '余布再排绑带', english: 'Offcut reuse',
    description: '裁完主帘后按实测尺寸登记余布，下一单可拿这段布试排绑带、贴边等小件。' },
  { mode: 'kit', title: '混码衣片齐套', english: 'Size assortments',
    description: '示意款按尺码点片：左右前片、袖片和袖口各两片，后片沿后中线对折裁一片，袋布一片。按纸样标注分别核对 M 码与 L 码。' }
];
