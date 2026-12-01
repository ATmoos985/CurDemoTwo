export type BrandScenarioId = 'garment' | 'curtain';
export type HeroPanoramaFocus = 'dual' | 'garment' | 'curtain';
export type LabStepId = 'defect' | 'grain' | 'collision' | 'remnant';

export const SCENARIO_SPECS = {
  curtain: {
    tabLabel: '窗帘家纺',
    widths: [1600, 2200, 2800],
    defaultWidth: 2800,
    title: '把主帘、窗幔和绑带排在同一幅布上',
    summary: '沿刀线看主帘分块，再找出疵点周围可以利用的余布。',
    technique: '贯通直刀',
    constraint: '疵点避让'
  },
  garment: {
    tabLabel: '服装裁床',
    widths: [1400, 1600, 1850],
    defaultWidth: 1600,
    title: '让衣片沿着经向，靠得更紧',
    summary: '对照前后身和袖片的曲边，看小裁片如何填进唛架空隙。',
    technique: '异形套排',
    constraint: '经向锁定'
  }
};
