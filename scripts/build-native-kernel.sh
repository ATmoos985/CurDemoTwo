#!/usr/bin/env bash
set -euo pipefail

# 一键在 Linux / macOS 上配置、编译、测试并安装 CutDemoTwo 自主可控 C++20 二维内核
# (cutkernel_guillotine 与 cutkernel_irregular)。

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
SOURCE_DIR="${REPO_ROOT}/native-kernel"
BUILD_DIR="${REPO_ROOT}/data/solver-build/native-kernel-unix"
INSTALL_DIR="${REPO_ROOT}/data/solver"
LICENSE_DIR="${INSTALL_DIR}/licenses"

SKIP_TESTS=0
CLEAN=0
JOBS=0
BUILD_TYPE="Release"

usage() {
  cat <<'EOF'
用法: bash scripts/build-native-kernel.sh [选项]

选项:
  --skip-tests          跳过 C++ 单元测试运行（不建议正式构建时开启）
  --clean               构建前清理旧构建目录重新配置
  --jobs <N>            并行编译线程数（默认自动探测 CPU 核数）
  --build-type <Type>   CMake 构建类型（默认 Release）
  -h, --help            显示帮助信息
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-tests)
      SKIP_TESTS=1
      shift
      ;;
    --clean)
      CLEAN=1
      shift
      ;;
    --jobs)
      [[ $# -ge 2 ]] || { echo "[cutkernel-build] --jobs 需要参数" >&2; exit 2; }
      JOBS="$2"
      shift 2
      ;;
    --build-type)
      [[ $# -ge 2 ]] || { echo "[cutkernel-build] --build-type 需要参数" >&2; exit 2; }
      BUILD_TYPE="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "[cutkernel-build] 未知参数: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

log_step() {
  printf '[cutkernel-build] %s\n' "$1"
}

if [[ ! -f "${SOURCE_DIR}/CMakeLists.txt" ]]; then
  echo "[cutkernel-build] 未找到 native-kernel/CMakeLists.txt: ${SOURCE_DIR}" >&2
  exit 1
fi

if ! command -v cmake >/dev/null 2>&1; then
  echo "[cutkernel-build] 未检测到 cmake (>= 3.20)，请先安装 CMake。" >&2
  exit 1
fi

if [[ "${JOBS}" -le 0 ]]; then
  if command -v nproc >/dev/null 2>&1; then
    JOBS="$(nproc)"
  elif command -v sysctl >/dev/null 2>&1; then
    JOBS="$(sysctl -n hw.ncpu 2>/dev/null || echo 2)"
  else
    JOBS=2
  fi
  if [[ "${JOBS}" -lt 2 ]]; then
    JOBS=2
  fi
fi

if [[ "${CLEAN}" -eq 1 && -d "${BUILD_DIR}" ]]; then
  log_step "清理旧构建目录: ${BUILD_DIR}"
  rm -rf "${BUILD_DIR}"
fi

mkdir -p "${BUILD_DIR}"

CMAKE_ARGS=(
  -S "${SOURCE_DIR}"
  -B "${BUILD_DIR}"
  "-DCMAKE_BUILD_TYPE=${BUILD_TYPE}"
)

if command -v ninja >/dev/null 2>&1; then
  if [[ -f "${BUILD_DIR}/CMakeCache.txt" ]] && ! grep -q "CMAKE_GENERATOR:INTERNAL=Ninja" "${BUILD_DIR}/CMakeCache.txt"; then
    log_step "检测到生成器变更，清理旧缓存以切换至 Ninja: ${BUILD_DIR}"
    rm -rf "${BUILD_DIR}"
    mkdir -p "${BUILD_DIR}"
  fi
  CMAKE_ARGS+=(-G Ninja)
  log_step "使用 Ninja 构建器"
else
  log_step "未探测到 Ninja，将使用 CMake 默认生成器"
fi

log_step "配置 CMake (${BUILD_TYPE}) -> ${BUILD_DIR}"
cmake "${CMAKE_ARGS[@]}"

TARGETS=(cutkernel_guillotine cutkernel_guillotine_tests cutkernel_irregular cutkernel_irregular_tests)
log_step "编译 ${TARGETS[*]} (并行度=${JOBS})"
cmake --build "${BUILD_DIR}" --target "${TARGETS[@]}" --parallel "${JOBS}"

if [[ "${SKIP_TESTS}" -eq 1 ]]; then
  log_step "已开启 --skip-tests，跳过运行 C++ 单元测试"
else
  if command -v ctest >/dev/null 2>&1; then
    log_step "运行 CTest 单元测试"
    ctest --test-dir "${BUILD_DIR}" --output-on-failure
  else
    log_step "运行 cutkernel_guillotine_tests"
    "${BUILD_DIR}/cutkernel_guillotine_tests"
    log_step "运行 cutkernel_irregular_tests"
    "${BUILD_DIR}/cutkernel_irregular_tests"
  fi
fi

mkdir -p "${INSTALL_DIR}" "${LICENSE_DIR}"

for bin in cutkernel_guillotine cutkernel_irregular; do
  src="${BUILD_DIR}/${bin}"
  dst="${INSTALL_DIR}/${bin}"
  if [[ ! -f "${src}" ]]; then
    echo "[cutkernel-build] 未找到编译产物: ${src}" >&2
    exit 1
  fi
  cp -f "${src}" "${dst}"
  chmod +x "${dst}"
  log_step "已安装内核可执行文件: ${dst}"
done

cp -f "${SOURCE_DIR}/third_party/nlohmann/LICENSE.MIT" "${LICENSE_DIR}/LICENSE-nlohmann-json.MIT"
cp -f "${SOURCE_DIR}/third_party/clipper2/LICENSE" "${LICENSE_DIR}/LICENSE-clipper2.txt"
log_step "已安装第三方许可证至 ${LICENSE_DIR}"

log_step "构建与安装完成！"
