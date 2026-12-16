#!/usr/bin/env bash
# Fetches the pinned llama.cpp revision into third_party/llama.cpp (MIT license, see third_party/llama.cpp/LICENSE).
set -euo pipefail
cd "$(dirname "$0")/.."
REV=08c00f2becc85024ef5cb4d705e402bf9a65b0a0
if [ -f third_party/llama.cpp/CMakeLists.txt ]; then echo "third_party/llama.cpp already present"; exit 0; fi
mkdir -p third_party/llama.cpp
git init -q third_party/llama.cpp
git -C third_party/llama.cpp fetch -q --depth 1 https://github.com/ggml-org/llama.cpp.git "$REV"
git -C third_party/llama.cpp checkout -q FETCH_HEAD
rm -rf third_party/llama.cpp/.git
echo "llama.cpp $REV ready"
