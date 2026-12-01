#!/usr/bin/env bash
set -euo pipefail

# CurDemoTwo 跨设备求解器环境一键初始化与一致性校验脚本（Linux / macOS）
# 幂等创建/校准项目根目录下的隔离虚拟环境 .venv-solver/，按 scripts/solver-python-requirements.txt
# 精确锁定 numpy 与 scipy 版本，执行 HiGHS LP/MIP 冒烟，并打印完整跨机环境指纹报告。

CHECK_ONLY=0
FORCE_RECREATE=0
EXPLICIT_PYTHON=""
PIP_INDEX_URL_ARG=""

usage() {
    cat <<'EOF'
Usage: ./scripts/init-solver-env.sh [options]

Options:
  --check-only            纯体检模式：不创建或修改 .venv-solver/，校验版本与 HiGHS 冒烟
  --force, --force-recreate
                          删除并重建 .venv-solver/（与 --check-only 互斥）
  --python <path>         显式指定用于创建虚拟环境的宿主机 Python（要求 >= 3.11）
  --pip-index-url <url>   自定义 PyPI 镜像地址
  -h, --help              显示此帮助信息
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --check-only)
            CHECK_ONLY=1
            shift
            ;;
        --force|--force-recreate)
            FORCE_RECREATE=1
            shift
            ;;
        --python)
            [[ $# -ge 2 ]] || { echo "Missing value for --python" >&2; exit 2; }
            EXPLICIT_PYTHON="$2"
            shift 2
            ;;
        --pip-index-url)
            [[ $# -ge 2 ]] || { echo "Missing value for --pip-index-url" >&2; exit 2; }
            PIP_INDEX_URL_ARG="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [[ "$CHECK_ONLY" -eq 1 && "$FORCE_RECREATE" -eq 1 ]]; then
    echo "[FAIL] 参数冲突：--check-only 与 --force 不能同时指定。" >&2
    exit 2
fi

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENV_DIR="$REPO_ROOT/.venv-solver"
VENV_PYTHON="$VENV_DIR/bin/python"
REQ_FILE="$REPO_ROOT/scripts/solver-python-requirements.txt"
DATA_SOLVER_DIR="$REPO_ROOT/data/solver"

if [[ ! -f "$REQ_FILE" ]]; then
    echo "[FAIL] 缺少依赖锁定清单：$REQ_FILE" >&2
    exit 1
fi

EXPECTED_NUMPY="$(sed -nE 's/^[[:space:]]*[Nn][Uu][Mm][Pp][Yy][[:space:]]*==[[:space:]]*([^[:space:]#;]+).*/\1/p' "$REQ_FILE" | head -n 1)"
EXPECTED_SCIPY="$(sed -nE 's/^[[:space:]]*[Ss][Cc][Ii][Pp][Yy][[:space:]]*==[[:space:]]*([^[:space:]#;]+).*/\1/p' "$REQ_FILE" | head -n 1)"

if [[ -z "$EXPECTED_NUMPY" || -z "$EXPECTED_SCIPY" ]]; then
    echo "[FAIL] scripts/solver-python-requirements.txt 必须精确锁定 numpy==... 与 scipy==..." >&2
    exit 1
fi

check_python_ge_311() {
    local py="$1"
    [[ -n "$py" ]] || return 1
    command -v "$py" >/dev/null 2>&1 || [[ -x "$py" ]] || return 1
    "$py" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 11) else 1)' >/dev/null 2>&1
}

find_base_python() {
    local candidates=()
    if [[ -n "$EXPLICIT_PYTHON" ]]; then
        candidates+=("$EXPLICIT_PYTHON")
    else
        [[ -n "${HIGHS_PYTHON_PATH:-}" ]] && candidates+=("$HIGHS_PYTHON_PATH")
        candidates+=(python3.14 python3.13 python3.12 python3.11 python3 python)
    fi
    local cand
    for cand in "${candidates[@]}"; do
        if check_python_ge_311 "$cand"; then
            "$cand" -c 'import sys; print(sys.executable)' 2>/dev/null
            return 0
        fi
    done
    return 1
}

get_venv_field() {
    local py="$1"
    local field="$2"
    "$py" - "$field" <<'PY' 2>/dev/null || echo "N/A"
import sys
field = sys.argv[1]
if field == "python":
    print(sys.version.split()[0])
elif field in ("numpy", "scipy"):
    try:
        m = __import__(field)
        print(getattr(m, "__version__", "N/A"))
    except Exception:
        print("N/A")
PY
}

run_highs_smoke() {
    local py="$1"
    "$py" - <<'PY' 2>&1
import sys, numpy as np
from scipy.optimize import linprog, milp, LinearConstraint, Bounds
lp = linprog([1.0], A_ub=[[-1.0]], b_ub=[-1.0], method="highs", options={"disp": True})
if not lp.success or abs(float(lp.x[0]) - 1.0) > 1e-6:
    print("SMOKE_ERROR: LP_FAILED", file=sys.stderr)
    sys.exit(2)
mip = milp(
    c=np.array([1.0]),
    integrality=np.array([1]),
    bounds=Bounds(0.0, np.inf),
    constraints=LinearConstraint(np.array([[1.0]]), np.array([1.5]), np.array([np.inf])),
    options={"disp": False, "mip_rel_gap": 0.0},
)
if not mip.success or abs(float(mip.x[0]) - 2.0) > 1e-6:
    print("SMOKE_ERROR: MIP_FAILED", file=sys.stderr)
    sys.exit(3)
print("HIGHS_SMOKE_OK")
PY
}

ISSUES=()
WARNINGS=()
ACTION_TAKEN="up-to-date"
[[ "$CHECK_ONLY" -eq 1 ]] && ACTION_TAKEN="check-only"

echo "=== CurDemoTwo 求解器环境初始化与校验 ($(uname -s)) ==="
echo "仓库根目录 : $REPO_ROOT"
echo "锁定清单   : numpy==$EXPECTED_NUMPY, scipy==$EXPECTED_SCIPY"

if [[ "$CHECK_ONLY" -eq 0 ]]; then
    if [[ "$FORCE_RECREATE" -eq 1 && -d "$VENV_DIR" ]]; then
        echo "[1/3] 强制重建：移除旧 .venv-solver/ ..."
        rm -rf "$VENV_DIR"
        ACTION_TAKEN="recreated"
    fi

    if [[ ! -x "$VENV_PYTHON" ]]; then
        if BASE_PY="$(find_base_python)"; then
            echo "[1/3] 使用 $BASE_PY 创建 .venv-solver/ ..."
            if ! "$BASE_PY" -m venv "$VENV_DIR"; then
                ISSUES+=("创建 .venv-solver 失败（请确认已安装 python3-venv）")
            elif [[ "$ACTION_TAKEN" != "recreated" ]]; then
                ACTION_TAKEN="created"
            fi
        else
            ISSUES+=("未找到 Python >= 3.11，请安装 Python 3.11~3.14 或通过 --python 指定路径")
        fi
    fi

    if [[ ${#ISSUES[@]} -eq 0 && -x "$VENV_PYTHON" ]]; then
        CUR_NUMPY="$(get_venv_field "$VENV_PYTHON" numpy)"
        CUR_SCIPY="$(get_venv_field "$VENV_PYTHON" scipy)"
        if [[ "$CUR_NUMPY" != "$EXPECTED_NUMPY" || "$CUR_SCIPY" != "$EXPECTED_SCIPY" ]]; then
            echo "[2/3] 校准 .venv-solver 依赖至 numpy==$EXPECTED_NUMPY, scipy==$EXPECTED_SCIPY ..."
            PIP_CMD=("$VENV_PYTHON" -m pip install --disable-pip-version-check --no-input)
            if [[ -n "$PIP_INDEX_URL_ARG" ]]; then
                PIP_CMD+=(-i "$PIP_INDEX_URL_ARG")
            fi
            PIP_CMD+=(-r "$REQ_FILE")
            if ! "${PIP_CMD[@]}"; then
                ISSUES+=("pip 安装锁定依赖失败")
            elif [[ "$ACTION_TAKEN" == "up-to-date" ]]; then
                ACTION_TAKEN="calibrated"
            fi
        else
            echo "[2/3] .venv-solver 依赖已精确匹配锁定版本，跳过安装。"
        fi
    fi
fi

# === 采集并校验完整环境指纹 ===
VENV_PY_VER="N/A"
ACTUAL_NUMPY="N/A"
ACTUAL_SCIPY="N/A"
HIGHS_VER="N/A"
SMOKE_STATUS="FAIL"

if [[ ! -x "$VENV_PYTHON" ]]; then
    ISSUES+=("未找到校准环境：$VENV_PYTHON（请运行 ./scripts/init-solver-env.sh 初始化）")
else
    VENV_PY_VER="$(get_venv_field "$VENV_PYTHON" python)"
    ACTUAL_NUMPY="$(get_venv_field "$VENV_PYTHON" numpy)"
    ACTUAL_SCIPY="$(get_venv_field "$VENV_PYTHON" scipy)"
    [[ "$ACTUAL_NUMPY" != "$EXPECTED_NUMPY" ]] && ISSUES+=("numpy 版本不一致：期望 $EXPECTED_NUMPY，实际 $ACTUAL_NUMPY")
    [[ "$ACTUAL_SCIPY" != "$EXPECTED_SCIPY" ]] && ISSUES+=("scipy 版本不一致：期望 $EXPECTED_SCIPY，实际 $ACTUAL_SCIPY")

    if SMOKE_OUT="$(run_highs_smoke "$VENV_PYTHON")" && grep -q "HIGHS_SMOKE_OK" <<<"$SMOKE_OUT"; then
        SMOKE_STATUS="PASS"
        HIGHS_VER="$(printf '%s\n' "$SMOKE_OUT" | sed -nE 's/.*Running HiGHS[[:space:]]+([0-9]+\.[0-9]+\.[0-9]+([[:space:]]*\(git hash:[^)]+\))?).*/\1/p' | head -n 1)"
        [[ -z "$HIGHS_VER" ]] && HIGHS_VER="unknown"
    else
        ISSUES+=("HiGHS LP/MIP 冒烟验证失败：${SMOKE_OUT:-no output}")
    fi
fi

# JDK 探测
JDK_TEXT="NOT FOUND"
JDK_MAJOR="0"
if command -v java >/dev/null 2>&1; then
    JDK_TEXT="$(java -version 2>&1 | head -n 1)"
    JDK_MAJOR="$(printf '%s' "$JDK_TEXT" | sed -nE 's/.*"([0-9]+).*/\1/p')"
    [[ -z "$JDK_MAJOR" ]] && JDK_MAJOR="0"
fi
if [[ "$JDK_MAJOR" != "17" ]]; then
    WARNINGS+=("推荐 JDK 17（pom.xml 目标版本），当前检测：$JDK_TEXT")
fi

# Maven Wrapper 探测
MVNW_SUMMARY="MISSING"
if [[ -f "$REPO_ROOT/mvnw" ]]; then
    MVNW_SUMMARY="present (./mvnw)"
    if [[ -f "$REPO_ROOT/.mvn/wrapper/maven-wrapper.properties" ]]; then
        MVN_VER="$(sed -nE 's/^distributionUrl=.*apache-maven-([0-9.]+).*/\1/p' "$REPO_ROOT/.mvn/wrapper/maven-wrapper.properties" | head -n 1)"
        [[ -n "$MVN_VER" ]] && MVNW_SUMMARY="$MVNW_SUMMARY [Maven $MVN_VER]"
    fi
fi

# Node 探测
NODE_TEXT="NOT FOUND"
if command -v node >/dev/null 2>&1; then
    NODE_TEXT="$(node -v 2>/dev/null || echo 'NOT FOUND')"
fi

# 本地与系统原生 HiGHS 状态探测
LOCAL_HIGHS_STATUS="absent"
for cand in "$DATA_SOLVER_DIR/highs" "$DATA_SOLVER_DIR/highs.exe"; do
    if [[ -x "$cand" ]]; then
        HV="$("$cand" --version 2>&1 | sed -nE 's/.*HiGHS version[[:space:]]+([0-9]+\.[0-9]+\.[0-9]+).*/\1/p' | head -n 1 || true)"
        LOCAL_HIGHS_STATUS="present ($(basename "$cand"), HiGHS ${HV:-unknown}, 仅兜底/显式 native 时启用)"
        break
    fi
done
OPT_HIGHS_STATUS="absent"
if [[ -x "/opt/solver/highs" ]]; then
    OPT_HIGHS_STATUS="present (/opt/solver/highs, 生产优先)"
fi

# 预测 HighsProcessBridge 默认命中后端
BACKEND_NORM="$(printf '%s' "${HIGHS_BACKEND:-auto}" | tr '[:upper:]' '[:lower:]')"
PREDICTED_BACKEND="unavailable"
if [[ "$BACKEND_NORM" == "scipy" || "$BACKEND_NORM" == "highs-scipy" ]]; then
    if [[ "$SMOKE_STATUS" == "PASS" ]]; then
        PREDICTED_BACKEND="highs-scipy (.venv-solver)"
    else
        PREDICTED_BACKEND="highs-scipy (system python fallback)"
    fi
elif [[ "$BACKEND_NORM" == "native" || "$BACKEND_NORM" == "highs-native" ]]; then
    if [[ -n "${HIGHS_PATH:-}" ]]; then
        PREDICTED_BACKEND="highs-native (HIGHS_PATH=$HIGHS_PATH)"
    elif [[ -x "/opt/solver/highs" ]]; then
        PREDICTED_BACKEND="highs-native (/opt/solver/highs)"
    elif [[ "$LOCAL_HIGHS_STATUS" != "absent" ]]; then
        PREDICTED_BACKEND="highs-native (data/solver)"
    else
        PREDICTED_BACKEND="unavailable (native forced but binary missing)"
    fi
else
    if [[ -n "${HIGHS_PATH:-}" && -x "${HIGHS_PATH:-}" ]]; then
        PREDICTED_BACKEND="highs-native (HIGHS_PATH=$HIGHS_PATH)"
        WARNINGS+=("环境变量 HIGHS_PATH 已设置，将覆盖默认的 .venv-solver highs-scipy 通道。")
    elif [[ -x "/opt/solver/highs" ]]; then
        PREDICTED_BACKEND="highs-native (/opt/solver/highs)"
    elif [[ "$SMOKE_STATUS" == "PASS" ]]; then
        if [[ -n "${HIGHS_PYTHON_PATH:-}" ]]; then
            PREDICTED_BACKEND="highs-scipy (HIGHS_PYTHON_PATH=$HIGHS_PYTHON_PATH)"
            WARNINGS+=("环境变量 HIGHS_PYTHON_PATH 已设置，优先级高于 .venv-solver。")
        else
            PREDICTED_BACKEND="highs-scipy (.venv-solver)"
        fi
    elif [[ "$LOCAL_HIGHS_STATUS" != "absent" ]]; then
        PREDICTED_BACKEND="highs-native (data/solver fallback)"
    fi
fi

echo ""
echo "================ 跨机求解器环境指纹报告 ================"
echo "OS / Arch          : $(uname -s) ($(uname -m))"
echo "Action             : $ACTION_TAKEN"
echo "JDK                : $JDK_TEXT (major=$JDK_MAJOR, target=17)"
echo "Maven Wrapper      : $MVNW_SUMMARY"
echo "Node.js            : $NODE_TEXT"
echo "Venv Python        : $VENV_PYTHON (Python $VENV_PY_VER)"
echo "NumPy              : $ACTUAL_NUMPY (locked=$EXPECTED_NUMPY)"
echo "SciPy              : $ACTUAL_SCIPY (locked=$EXPECTED_SCIPY)"
echo "SciPy HiGHS        : $HIGHS_VER (smoke=$SMOKE_STATUS)"
echo "data/solver/highs  : $LOCAL_HIGHS_STATUS"
echo "/opt/solver/highs  : $OPT_HIGHS_STATUS"
echo "Env Overrides      : HIGHS_BACKEND=${HIGHS_BACKEND:-auto (default)} | HIGHS_PATH=${HIGHS_PATH:-<unset>} | HIGHS_PYTHON_PATH=${HIGHS_PYTHON_PATH:-<unset>}"
echo "Default Backend    : $PREDICTED_BACKEND"
echo "========================================================"

for w in "${WARNINGS[@]:-}"; do
    [[ -n "$w" ]] && echo "[WARN] $w"
done

if [[ ${#ISSUES[@]} -gt 0 ]]; then
    for e in "${ISSUES[@]}"; do
        echo "[FAIL] $e" >&2
    done
    exit 1
fi

echo "[PASS] 求解器跨机一致性环境已就绪（默认命中 $PREDICTED_BACKEND）。"
exit 0
