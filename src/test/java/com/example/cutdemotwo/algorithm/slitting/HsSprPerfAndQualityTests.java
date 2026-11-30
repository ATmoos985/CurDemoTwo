package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HS-SPR v4 真实工业算例（27 单 T61 EST150 & 110 单 T29 DJY188）分阶段 Profiling、性能与质量回归测试。
 * <p>
 * 运行 Profiling 与全量实测：
 * {@code .\mvnw.cmd -Dtest=HsSprPerfAndQualityTests -DrunSlittingBenchmark=true test}
 */
class HsSprPerfAndQualityTests {

    static List<SlittingProblem.Order> t61Est150Orders27() {
        return List.of(
                new SlittingProblem.Order("#1 深圳市左臣光电有限责任公司 (30018120)", 380, 1000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#2 深圳市左臣光电有限责任公司 (30018119)", 1000, 1000000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("#3 深圳市鑫佰圆科技有限公司 (30016982)", 1100, 1000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#4 深圳市左臣光电有限责任公司 (30005259)", 380, 2000000L, 13, "不电晕/不涂布"),
                new SlittingProblem.Order("#5 Samsung International Inc. (30004290)", 700, 2000000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("#6 南京翰邦商贸有限公司 (30003580)", 740, 2000000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#7 Samsung International Inc. (30010034)", 750, 2000000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("#8 Samsung International Inc. (30021177)", 770, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#9 Samsung International Inc. (30000834)", 820, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#10 南京翰邦商贸有限公司 (30021581)", 860, 2000000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#11 深圳市长实旺光电材料有限公司 (30010236)", 880, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#12 Samsung International Inc. (30010236)", 880, 2000000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("#13 深圳市左臣光电有限责任公司 (30002060)", 1000, 2000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#14 深圳市左臣光电有限责任公司 (30002060)", 1000, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#15 深圳市翔宇辉电子科技有限公司 (30018220)", 1000, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#16 翰邦国际有限公司（HANBANG INTERNATIONAL LIMI (30004751)", 1000, 2000000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("#17 深圳市诚誉兴光电有限公司 (30002059)", 1000, 2000000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#18 深圳市诚誉兴光电有限公司 (30002062)", 1050, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#19 东莞市颖锋光电材料有限公司 (30009094)", 1060, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#20 南京翰邦商贸有限公司 (30000837)", 1100, 2000000L, 1, "不电晕/不涂布"),
                new SlittingProblem.Order("#21 深圳市左臣光电有限责任公司 (30002065)", 1100, 2000000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("#22 翰邦国际有限公司（HANBANG INTERNATIONAL LIMI (30000837)", 1100, 2000000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#23 深圳市翔宇辉电子科技有限公司 (30018221)", 1150, 2000000L, 24, "不电晕/不涂布"),
                new SlittingProblem.Order("#24 Samsung International Inc. (30000843)", 1220, 2000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#25 Samsung International Inc. (30002068)", 1260, 2000000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#26 Samsung International Inc. (30000845)", 1270, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#27 Samsung International Inc. (30000848)", 1300, 2000000L, 10, "不电晕/不涂布")
        );
    }

    static List<SlittingProblem.Order> t29Djy188Orders110() {
        return List.of(
                new SlittingProblem.Order("#1 广州市利辉电子有限公司 (30012846)", 710, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#2 广州市利辉电子有限公司 (30011866)", 730, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#3 青岛卓英社科技股份有限公司 (30011866)", 730, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#4 深圳市诚誉兴光电有限公司 (30011866)", 730, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#5 广州市利辉电子有限公司 (30011867)", 740, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#6 青岛卓英社科技股份有限公司 (30011867)", 740, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#7 广州市利辉电子有限公司 (30011868)", 750, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#8 深圳市诚誉兴光电有限公司 (30011868)", 750, 1350000L, 190, "不电晕/不涂布"),
                new SlittingProblem.Order("#9 南京福豪思新材料有限公司 (30011868)", 750, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#10 广州市利辉电子有限公司 (30011869)", 760, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#11 深圳市诚誉兴光电有限公司 (30011869)", 760, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("#12 广州市利辉电子有限公司 (30012746)", 790, 1350000L, 18, "不电晕/不涂布"),
                new SlittingProblem.Order("#13 广州市利辉电子有限公司 (30012678)", 830, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("#14 Samsung International Inc. (30016458)", 840, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("#15 广州市利辉电子有限公司 (30011871)", 840, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("#16 青岛卓英社科技股份有限公司 (30011871)", 840, 1350000L, 22, "不电晕/不涂布"),
                new SlittingProblem.Order("#17 广州市利辉电子有限公司 (30011872)", 850, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#18 青岛卓英社科技股份有限公司 (30011872)", 850, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#19 深圳市诚誉兴光电有限公司 (30011872)", 850, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#20 河源市融创达科技有限公司 (30011872)", 850, 1350000L, 26, "不电晕/不涂布"),
                new SlittingProblem.Order("#21 深圳市诚誉兴光电有限公司 (30011873)", 860, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#22 南京福豪思新材料有限公司 (30012224)", 870, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#23 青岛卓英社科技股份有限公司 (30012226)", 890, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#24 广州市利辉电子有限公司 (30012711)", 900, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#25 广东轩朗实业有限公司 (30012711)", 900, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#26 惠州骏通新材料有限公司 (30012711)", 900, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#27 广州市利辉电子有限公司 (30011876)", 910, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#28 广州市利辉电子有限公司 (30012230)", 920, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#29 深圳市诚誉兴光电有限公司 (30012230)", 920, 1350000L, 56, "不电晕/不涂布"),
                new SlittingProblem.Order("#30 河源市融创达科技有限公司 (30012230)", 920, 1350000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("#31 广州市利辉电子有限公司 (30011877)", 930, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#32 江苏南锦电子材料有限公司 (30011877)", 930, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#33 深圳市诚誉兴光电有限公司 (30011877)", 930, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("#34 Samsung International Inc. (30012427)", 940, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#35 象山激智新材料有限公司 (30012706)", 940, 1350000L, 26, "不电晕/不涂布"),
                new SlittingProblem.Order("#36 青岛卓英社科技股份有限公司 (30012706)", 940, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#37 江苏南锦电子材料有限公司 (30012232)", 950, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#38 广州市利辉电子有限公司 (30011878)", 960, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("#39 青岛卓英社科技股份有限公司 (30011878)", 960, 1350000L, 5, "不电晕/不涂布"),
                new SlittingProblem.Order("#40 Samsung International Inc. (30011879)", 970, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#41 广州市利辉电子有限公司 (30012679)", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#42 青岛卓英社科技股份有限公司 (30012679)", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#43 深圳市诚誉兴光电有限公司 (30012679)", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#44 奥智高分子越南有限公司/AOZHI Polymers vietnam Ltd (30012679)", 970, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#45 广州市利辉电子有限公司 (30012680)", 980, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#46 青岛卓英社科技股份有限公司 (30012680)", 980, 1350000L, 24, "不电晕/不涂布"),
                new SlittingProblem.Order("#47 深圳市诚誉兴光电有限公司 (30012680)", 980, 1350000L, 146, "不电晕/不涂布"),
                new SlittingProblem.Order("#48 河源市融创达科技有限公司 (30012680)", 980, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#49 Samsung International Inc. (30012806)", 990, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#50 广州市利辉电子有限公司 (30011881)", 990, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("#51 青岛卓英社科技股份有限公司 (30011881)", 990, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#52 深圳市诚誉兴光电有限公司 (30011881)", 990, 1350000L, 90, "不电晕/不涂布"),
                new SlittingProblem.Order("#53 河源市融创达科技有限公司 (30011881)", 990, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#54 Samsung International Inc. (30016452)", 1000, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#55 河源市融创达科技有限公司 (30011882)", 1000, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#56 广州市利辉电子有限公司 (30020388)", 1020, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#57 香港长阳(兴业北路 佛山群志) (30012763)", 1030, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#58 广州市利辉电子有限公司 (30011883)", 1080, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#59 广州市利辉电子有限公司 (30012514)", 1090, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#60 Samsung International Inc. (30017109)", 1090, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#61 广州市利辉电子有限公司 (30012481)", 1100, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#62 广州市利辉电子有限公司 (30012737)", 1110, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#63 广州市利辉电子有限公司 (30012174)", 1130, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#64 青岛卓英社科技股份有限公司 (30012174)", 1130, 1350000L, 5, "不电晕/不涂布"),
                new SlittingProblem.Order("#65 深圳市诚誉兴光电有限公司 (30012174)", 1130, 1350000L, 48, "不电晕/不涂布"),
                new SlittingProblem.Order("#66 Samsung International Inc. (30016454)", 1140, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#67 广州市利辉电子有限公司 (30011885)", 1140, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("#68 青岛卓英社科技股份有限公司 (30011885)", 1140, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("#69 深圳市诚誉兴光电有限公司 (30011885)", 1140, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#70 河源市融创达科技有限公司 (30011885)", 1140, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("#71 奥智高分子越南有限公司/AOZHI Polymers vietnam Ltd (30011885)", 1140, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#72 安徽省宝彩科技有限公司 (30011886)", 1150, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#73 香港长阳(兴业北路 佛山群志) (30015470)", 1150, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#74 广州市利辉电子有限公司 (30011886)", 1150, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#75 象山激智新材料有限公司 (30011886)", 1150, 1350000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("#76 嘉兴华顺光电材料有限公司 (30011886)", 1150, 1350000L, 33, "不电晕/不涂布"),
                new SlittingProblem.Order("#77 深圳市诚誉兴光电有限公司 (30011886)", 1150, 1350000L, 54, "不电晕/不涂布"),
                new SlittingProblem.Order("#78 河源市融创达科技有限公司 (30011886)", 1150, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("#79 奥智高分子越南有限公司/AOZHI Polymers vietnam Ltd (30011886)", 1150, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#80 江苏南锦电子材料有限公司 (30011887)", 1160, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#81 广州市利辉电子有限公司 (30012696)", 1220, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#82 江苏帝摩斯光电科技有限公司 (30012181)", 1230, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#83 广州市利辉电子有限公司 (30011889)", 1240, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#84 南京翰邦商贸有限公司 (30011891)", 1250, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#85 广州市利辉电子有限公司 (30011891)", 1250, 1350000L, 100, "不电晕/不涂布"),
                new SlittingProblem.Order("#86 江苏帝摩斯光电科技有限公司 (30011891)", 1250, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#87 青岛卓英社科技股份有限公司 (30011891)", 1250, 1350000L, 18, "不电晕/不涂布"),
                new SlittingProblem.Order("#88 Samsung International Inc. (30012809)", 1250, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("#89 奥智高分子越南有限公司/AOZHI Polymers vietnam Ltd (30011891)", 1250, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#90 广州市利辉电子有限公司 (30011892)", 1260, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("#91 青岛卓英社科技股份有限公司 (30011892)", 1260, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#92 深圳市诚誉兴光电有限公司 (30011892)", 1260, 1350000L, 90, "不电晕/不涂布"),
                new SlittingProblem.Order("#93 河源市融创达科技有限公司 (30011892)", 1260, 1350000L, 36, "不电晕/不涂布"),
                new SlittingProblem.Order("#94 奥智高分子越南有限公司/AOZHI Polymers vietnam Ltd (30011892)", 1260, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#95 安徽省宝彩科技有限公司 (30011893)", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#96 南京翰邦商贸有限公司 (30011893)", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#97 南京翰邦商贸有限公司 (30016890)", 1270, 1350000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("#98 青岛卓英社科技股份有限公司 (30011893)", 1270, 1350000L, 32, "不电晕/不涂布"),
                new SlittingProblem.Order("#99 河源市融创达科技有限公司 (30011893)", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#100 福清轩朗光电科技有限公司 (30011894)", 1280, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#101 江苏南锦电子材料有限公司 (30011894)", 1280, 1350000L, 164, "不电晕/不涂布"),
                new SlittingProblem.Order("#102 Samsung International Inc. (30013029)", 1280, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#103 广州市利辉电子有限公司 (30012844)", 1290, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#104 深圳市长实旺光电材料有限公司 (30011895)", 1300, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#105 Samsung International Inc. (30016900)", 1310, 1350000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("#106 安徽省宝彩科技有限公司 (30011899)", 1470, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#107 青岛卓英社科技股份有限公司 (30011899)", 1470, 1350000L, 228, "不电晕/不涂布"),
                new SlittingProblem.Order("#108 深圳市诚誉兴光电有限公司 (30011899)", 1470, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#109 青岛卓英社科技股份有限公司 (30012202)", 1480, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#110 深圳市诚誉兴光电有限公司 (30012202)", 1480, 1350000L, 40, "不电晕/不涂布")
        );
    }

    private static SlittingProblem build27Problem(String profile, Integer maxD, int timeLimitSec) {
        return new SlittingProblem(
                "1", "mm", 3580, 100, 100, 3300, 3380, 10, 30, profile,
                t61Est150Orders27(), timeLimitSec,
                null, null, null, maxD, null, null, null, null, null, null);
    }

    private static SlittingProblem build110Problem(String profile, Integer maxD, int timeLimitSec) {
        return new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4300, 4400, 10, 30, profile,
                t29Djy188Orders110(), timeLimitSec,
                null, null, null, maxD, null, null, null, null, null, null);
    }

    @Test
    @EnabledIfSystemProperty(named = "runSlittingBenchmark", matches = "true")
    void profileAndVerify27And110HighsQuality() {
        boolean checkDet = !"false".equalsIgnoreCase(System.getProperty("checkDet", "true"));
        String only = System.getProperty("onlyCase", "").trim();
        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            assertTrue(highs.isAvailable(), "HiGHS 后端必须可用");

            // 预热 Python Worker（避免冷启动计入单次算法 Profiling）
            highs.solveWithDiagnostics(build27Problem("FAST", 4, 15));

            if (only.isEmpty() || only.contains("27")) {
                runCase("27单_T61(d4)", build27Problem("QUALITY", 4, 60), highs, true, checkDet);
            }
            if (only.isEmpty() || only.contains("d4")) {
                runCase("110单_T29(d4)", build110Problem("QUALITY", 4, 60), highs, false, checkDet);
            }
            if (only.isEmpty() || only.contains("d5")) {
                runCase("110单_T29(d5)", build110Problem("QUALITY", 5, 60), highs, false, checkDet);
            }
        }
    }

    @Test
    void fastRegression27OrdersQualityAndDeterminism() {
        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (!highs.isAvailable()) {
                return;
            }
            SlittingProblem p27 = build27Problem("QUALITY", 4, 60);
            var out1 = highs.solveWithDiagnostics(p27);
            var out2 = highs.solveWithDiagnostics(p27);
            SlittingResult r1 = out1.result();
            SlittingValidation.validateResult(p27, r1);
            assertEquals(r1, out2.result(), "27 单必须 100% 确定性一致");
            int cars = r1.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
            var sg = r1.sequenceGroupSummary();
            assertNotNull(sg);
            assertEquals(80, cars);
            assertEquals(0, r1.totalOverproduced());
            assertTrue(sg.oddCarGroups() <= 2);
            assertTrue(sg.oneCarGroups() <= 1);
            assertTrue(sg.totalSequenceGroups() <= 16);
        }
    }

    @Test
    void defaultMaxDistinctWidths6WorksForBothHighsAndOrTools() {
        SlittingProblem p27Default = build27Problem("QUALITY", null, 60);
        assertNull(p27Default.maxDistinctWidths());

        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (highs.isAvailable()) {
                var h1 = highs.solveWithDiagnostics(p27Default);
                var h2 = highs.solveWithDiagnostics(p27Default);
                SlittingResult r1 = h1.result();
                SlittingValidation.validateResult(p27Default, r1);
                assertEquals(r1, h2.result(), "HiGHS 默认配置(6工位) 27 单必须 100% 确定性一致");
                int cars = r1.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
                var sg = r1.sequenceGroupSummary();
                assertNotNull(sg);
                assertEquals(80, cars);
                assertEquals(0, r1.totalOverproduced());
                assertTrue(sg.oddCarGroups() <= 2);
                assertTrue(sg.oneCarGroups() <= 1);
                assertTrue(sg.totalSequenceGroups() <= 15, "HiGHS 默认 6 工位 27 单应达到 <=15 组，实际=" + sg.totalSequenceGroups());
            }
        }

        try (LinearSlittingSolverEngine ortools = new LinearSlittingSolverEngine()) {
            if (ortools.isAvailable()) {
                var o1 = ortools.solveWithDiagnostics(p27Default);
                var o2 = ortools.solveWithDiagnostics(p27Default);
                SlittingResult r1 = o1.result();
                SlittingValidation.validateResult(p27Default, r1);
                assertEquals(r1, o2.result(), "OR-Tools 默认配置(6工位) 27 单必须 100% 确定性一致");
                assertEquals("HS_SPR_V4", o1.diagnostics().channel());
                int cars = r1.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
                var sg = r1.sequenceGroupSummary();
                assertNotNull(sg);
                assertEquals(80, cars);
                assertEquals(0, r1.totalOverproduced());
                assertTrue(sg.oddCarGroups() <= 2);
                assertTrue(sg.oneCarGroups() <= 1);
                assertTrue(sg.totalSequenceGroups() <= 17, "OR-Tools 默认 6 工位 27 单应达到 <=17 组，实际=" + sg.totalSequenceGroups());
            }
        }
    }

    @Test
    void deadlineIncumbentProtectionInOptimizer() {
        List<SlittingProblem.Order> subOrders = t61Est150Orders27().stream()
                .filter(o -> o.lengthMm() == 2_000_000L)
                .toList();
        SlittingProblem subProblem = new SlittingProblem(
                "1", "mm", 3580, 100, 100, 3300, 3380, 10, 30, "QUALITY",
                subOrders, 30, null, null, null, 4, null, null, null, null, null, null);

        int[] sortedWidths = subOrders.stream().mapToInt(SlittingProblem.Order::widthMm).distinct().sorted().toArray();
        int[] widthDemands = new int[sortedWidths.length];
        for (SlittingProblem.Order o : subOrders) {
            int wi = java.util.Arrays.binarySearch(sortedWidths, o.widthMm());
            widthDemands[wi] += o.quantity();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        HighsPatternEnumerator.EnumeratedPatterns ep = HighsPatternEnumerator.enumerate(
                sortedWidths, widthDemands, 3300, 3380, 10, 4, 0, false,
                HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, deadline);

        OrToolsHsSprSubSolver realSolver = new OrToolsHsSprSubSolver();
        AtomicBoolean initFinished = new AtomicBoolean(false);
        AtomicInteger postInitMipCalls = new AtomicInteger(0);
        HsSprSubSolver timeoutOnLnsSolver = new HsSprSubSolver() {
            @Override
            public double roundScale() {
                return realSolver.roundScale();
            }

            @Override
            public LpResult solveLp(LpModel model, long deadlineNanos) {
                return realSolver.solveLp(model, deadlineNanos);
            }

            @Override
            public MipResult solveMip(MipModel model, long deadlineNanos) {
                if (initFinished.get() && postInitMipCalls.incrementAndGet() >= 2) {
                    throw new ComputationTimeout();
                }
                return realSolver.solveMip(model, deadlineNanos);
            }
        };

        HsSprSequenceOptimizer.GroupOutcome[] holder = new HsSprSequenceOptimizer.GroupOutcome[1];
        assertDoesNotThrow(() -> HsSprSequenceOptimizer.withStageProfiler(
                (stage, ms, detail) -> {
                    if ("3.初筛候选总计".equals(stage)) {
                        initFinished.set(true);
                    }
                },
                () -> holder[0] = HsSprSequenceOptimizer.optimizeGroup(
                        subProblem, 2_000_000L, "不电晕/不涂布", subOrders, ep, timeoutOnLnsSolver, deadline)
        ), "拥有合法 incumbent 时，LNS 子阶段超时不得抛异常丢失可行解");

        HsSprSequenceOptimizer.GroupOutcome outcome = holder[0];
        assertNotNull(outcome);
        assertTrue(outcome.feasible(), "拥有 incumbent 时超时应提前收敛并返回可行解: " + outcome.fallbackReason());
        assertEquals(outcome.rollsLowerBound(), outcome.totalRolls(), "应保持零超产最优车数下界");
        for (SlittingProblem.Order o : subOrders) {
            assertEquals(o.quantity(), outcome.producedByOrderId().getOrDefault(o.id(), 0),
                    "订单交付数量必须严格闭合零超产: " + o.id());
        }
    }

    @Test
    void highsTightDeadlinePreservesFeasibleZeroOverResult() {
        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (!highs.isAvailable()) {
                return;
            }
            SlittingProblem tight27 = build27Problem("QUALITY", 4, 6);
            long start = System.nanoTime();
            var out = highs.solveWithDiagnostics(tight27);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            SlittingResult res = out.result();
            SlittingValidation.validateResult(tight27, res);
            int cars = res.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
            assertEquals(80, cars, "极紧时间预算下仍应守住 80 车零超产");
            assertEquals(0, res.totalOverproduced());
            assertTrue(elapsedMs <= 12_000L, "tight 6s 预算应在合理守时边界内收敛, 实际=" + elapsedMs + "ms");
        }
    }

    private static void runCase(
            String label,
            SlittingProblem problem,
            HighsSlittingSolverEngine highs,
            boolean printBlocks,
            boolean checkDet
    ) {
        System.out.println("\n==================== PROFILING: " + label + " ====================");
        long[] t1 = new long[1];
        HighsSlittingSolverEngine.SolveOutcome[] out1 = new HighsSlittingSolverEngine.SolveOutcome[1];
        HsSprSequenceOptimizer.withStageProfiler(
                (stage, ms, detail) -> System.out.printf(Locale.ROOT, "  [%-20s] %6dms | %s%n", stage, ms, detail),
                () -> {
                    long s = System.nanoTime();
                    out1[0] = highs.solveWithDiagnostics(problem);
                    t1[0] = (System.nanoTime() - s) / 1_000_000L;
                }
        );
        SlittingResult r1 = out1[0].result();
        SlittingValidation.validateResult(problem, r1);

        long t2 = -1L;
        String detStr = "SKIP";
        if (checkDet) {
            List<String> events2 = new java.util.ArrayList<>();
            long[] t2Arr = new long[1];
            HighsSlittingSolverEngine.SolveOutcome[] out2 = new HighsSlittingSolverEngine.SolveOutcome[1];
            HsSprSequenceOptimizer.withStageProfiler(
                    (stage, ms, detail) -> events2.add(String.format(Locale.ROOT, "  [%-20s] %6dms | %s", stage, ms, detail)),
                    () -> {
                        long s2 = System.nanoTime();
                        out2[0] = highs.solveWithDiagnostics(problem);
                        t2Arr[0] = (System.nanoTime() - s2) / 1_000_000L;
                    }
            );
            t2 = t2Arr[0];
            SlittingValidation.validateResult(problem, out2[0].result());
            boolean det = r1.equals(out2[0].result());
            detStr = det ? "MATCH" : "DRIFT";
            if (!det) {
                System.out.println("--- RUN2 PROFILING (DRIFT) ---");
                events2.forEach(System.out::println);
            }
            assertTrue(det, label + " 连续两次必须 100% 确定性一致");
        }

        int cars = r1.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
        double util = 100.0 * r1.pieceAreaMm2() / r1.motherAreaMm2();
        var sg = r1.sequenceGroupSummary();
        assertNotNull(sg);
        System.out.printf(Locale.ROOT,
                "SUMMARY %-16s | run1=%6dms | run2=%6dms | cars=%d | util=%.2f%% | over=%d | phys=%d | seqGrp=%d | odd=%d | 1car=%d | <4car=%d | ch=%s | det=%s%n",
                label, t1[0], t2, cars, util, r1.totalOverproduced(), r1.patterns().size(),
                sg.totalSequenceGroups(), sg.oddCarGroups(), sg.oneCarGroups(), sg.smallCarGroups(),
                out1[0].diagnostics().channel(), detStr);

        if (printBlocks) {
            for (SlittingResult.Pattern p : r1.patterns()) {
                System.out.printf(Locale.ROOT, "  %s len=%d rw=%d pw=%d reps=%d stations=%s%n",
                        p.id(), p.lengthMm() / 1000, p.rollWidthMm(), p.patternWidthMm(), p.repetitions(), p.stations());
                if (p.sequenceBlocks() != null) {
                    for (SlittingResult.SequenceBlock b : p.sequenceBlocks()) {
                        System.out.println("    block reps=" + b.repetitions() + " -> " + b.perRollAllocations());
                    }
                }
            }
        }
    }
}
